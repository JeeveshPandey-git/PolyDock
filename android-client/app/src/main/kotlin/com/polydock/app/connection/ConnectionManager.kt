package com.polydock.app.connection

import com.polydock.transport.PairedHost
import com.polydock.transport.SessionListener
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface ConnectionState {
    data object Idle : ConnectionState

    data class Connecting(val pcName: String, val usb: Boolean) : ConnectionState

    data class Connected(
        val serverId: String,
        val pcName: String,
        val usb: Boolean,
        val address: String,
        val pcVersionName: String,
        val pcCodename: String,
        /** Null until the first ping is answered. */
        val roundTripMillis: Long? = null,
        val datagramsAlive: Boolean = false,
    ) : ConnectionState

    data class Failed(val pcName: String, val usb: Boolean, val error: Throwable) : ConnectionState
}

interface LiveSession {
    fun start()

    fun close()
}

class Connection(
    val session: LiveSession,
    val address: String,
    val pcVersionName: String,
    val pcCodename: String,
)

/** Opens an authenticated session. Blocks. */
fun interface Connector {
    fun connect(host: PairedHost, addresses: List<String>, usb: Boolean, listener: SessionListener): Connection
}

/**
 * The one connection to a PC and its state. Network work, including closing sockets,
 * runs on [executor], so every method is safe to call from the main thread.
 */
class ConnectionManager(
    private val connector: Connector,
    private val executor: Executor,
    private val onConnected: (PairedHost, address: String) -> Unit = { _, _ -> },
) {
    private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    private val lock = Any()

    // Callbacks from anything older than the current generation are ignored.
    private var generation = 0
    private var session: LiveSession? = null

    fun connect(host: PairedHost, addresses: List<String>, usb: Boolean) {
        val current = replace(ConnectionState.Connecting(host.name, usb))
        executor.execute { open(current, host, addresses, usb) }
    }

    fun disconnect() {
        replace(ConnectionState.Idle)
    }

    private fun replace(next: ConnectionState): Int = synchronized(lock) {
        generation++
        session?.let { old -> executor.execute(old::close) }
        session = null
        mutableState.value = next
        generation
    }

    private fun open(current: Int, host: PairedHost, addresses: List<String>, usb: Boolean) {
        val listener = object : SessionListener {
            override fun onStatus(roundTripMillis: Long?, datagramsAlive: Boolean) = ifCurrent(current) {
                val connected = mutableState.value as? ConnectionState.Connected ?: return@ifCurrent
                mutableState.value =
                    connected.copy(roundTripMillis = roundTripMillis, datagramsAlive = datagramsAlive)
            }

            override fun onClosed(cause: Throwable?) = ifCurrent(current) {
                session = null
                mutableState.value = if (cause == null) {
                    ConnectionState.Idle
                } else {
                    ConnectionState.Failed(host.name, usb, cause)
                }
            }
        }

        try {
            val connection = connector.connect(host, addresses, usb, listener)
            val wanted = synchronized(lock) {
                if (current != generation) return@synchronized false
                session = connection.session
                mutableState.value = ConnectionState.Connected(
                    host.serverId, host.name, usb,
                    connection.address, connection.pcVersionName, connection.pcCodename,
                )
                true
            }
            if (!wanted) return connection.session.close()
            connection.session.start()
            // Remembering the address must not be able to fail a live session.
            runCatching { onConnected(host, connection.address) }
        } catch (failure: Exception) {
            ifCurrent(current) { mutableState.value = ConnectionState.Failed(host.name, usb, failure) }
        }
    }

    private inline fun ifCurrent(current: Int, action: () -> Unit) = synchronized(lock) {
        if (current == generation) action()
    }
}
