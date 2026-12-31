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

    /** A live session was lost and is being restored. */
    data class Reconnecting(
        val serverId: String,
        val pcName: String,
        val usb: Boolean,
        val attempt: Int,
        val maxAttempts: Int,
        /** Zero while the attempt is running. */
        val delayMillis: Long,
        val error: Throwable,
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
 *
 * A session that drops is retried according to [policy]. A connection the user asked for
 * that never succeeded is reported instead. [resolve] is asked before each retry, so a
 * changed transport, address or forgotten PC is respected; it may block.
 */
class ConnectionManager(
    private val connector: Connector,
    private val executor: Executor,
    private val onConnected: (PairedHost, address: String) -> Unit = { _, _ -> },
    private val policy: ReconnectPolicy = ReconnectPolicy.NONE,
    private val scheduler: Scheduler = Scheduler { _, _ -> Cancellable {} },
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val resolve: (Target) -> Target? = { it },
) {
    private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    private val lock = Any()

    // Callbacks from anything older than the current generation are ignored.
    private var generation = 0
    private var session: LiveSession? = null
    private var attempts = 0
    private var connectedAt: Long? = null
    private var pending: Cancellable? = null
    private var lastTarget: Target? = null

    fun connect(host: PairedHost, addresses: List<String>, usb: Boolean) {
        val target = Target(host, addresses, usb)
        val current = replace(ConnectionState.Connecting(host.name, usb))
        executor.execute { open(current, target) }
    }

    fun disconnect() {
        replace(ConnectionState.Idle)
    }

    /** Wi-Fi or USB was switched: a waiting retry runs now. A live session is left alone. */
    fun transportChanged() = synchronized(lock) {
        if (mutableState.value !is ConnectionState.Reconnecting) return@synchronized
        pending?.cancel()
        pending = null
        val current = ++generation
        executor.execute { retry(current) }
    }

    private fun replace(next: ConnectionState): Int = synchronized(lock) {
        generation++
        pending?.cancel()
        pending = null
        attempts = 0
        connectedAt = null
        closeSession()
        mutableState.value = next
        generation
    }

    private fun closeSession() {
        session?.let { old -> executor.execute(old::close) }
        session = null
    }

    private fun retry(current: Int) {
        val previous = synchronized(lock) { if (current == generation) lastTarget else null } ?: return
        val target = runCatching { resolve(previous) }.getOrNull()
        synchronized(lock) {
            if (current != generation) return
            val waiting = mutableState.value as? ConnectionState.Reconnecting ?: return
            if (target == null) {
                mutableState.value = ConnectionState.Failed(waiting.pcName, waiting.usb, waiting.error)
                return
            }
            mutableState.value = waiting.copy(usb = target.usb, delayMillis = 0)
        }
        if (target != null) open(current, target)
    }

    private fun open(current: Int, target: Target) {
        val host = target.host
        val listener = object : SessionListener {
            override fun onStatus(roundTripMillis: Long?, datagramsAlive: Boolean) = ifCurrent(current) {
                val connected = mutableState.value as? ConnectionState.Connected ?: return@ifCurrent
                mutableState.value =
                    connected.copy(roundTripMillis = roundTripMillis, datagramsAlive = datagramsAlive)
            }

            override fun onClosed(cause: Throwable?) = ifCurrent(current) {
                session = null
                if (cause == null) {
                    mutableState.value = ConnectionState.Idle
                } else {
                    lost(target, cause)
                }
            }
        }

        try {
            val connection = connector.connect(host, target.addresses, target.usb, listener)
            val wanted = synchronized(lock) {
                if (current != generation) return@synchronized false
                session = connection.session
                lastTarget = target
                connectedAt = clockMillis()
                mutableState.value = ConnectionState.Connected(
                    host.serverId, host.name, target.usb,
                    connection.address, connection.pcVersionName, connection.pcCodename,
                )
                true
            }
            if (!wanted) return connection.session.close()
            connection.session.start()
            // Remembering the address must not be able to fail a live session.
            runCatching { onConnected(host, connection.address) }
        } catch (failure: Exception) {
            ifCurrent(current) {
                if (attempts > 0 || connectedAt != null) {
                    lost(target, failure)
                } else {
                    closeSession()
                    mutableState.value = ConnectionState.Failed(host.name, target.usb, failure)
                }
            }
        }
    }

    /** Call with [lock] held, after a session dropped or a retry failed. */
    private fun lost(target: Target, cause: Throwable) {
        val since = connectedAt
        if (since != null && clockMillis() - since >= policy.stableMillis) attempts = 0
        connectedAt = null
        val current = ++generation
        closeSession()

        val attempt = attempts + 1
        if (attempt > policy.maxAttempts || !isRetryable(cause)) {
            mutableState.value = ConnectionState.Failed(target.host.name, target.usb, cause)
            return
        }
        attempts = attempt
        lastTarget = target
        val delay = policy.delayMillis(attempt)
        mutableState.value = ConnectionState.Reconnecting(
            target.host.serverId, target.host.name, target.usb, attempt, policy.maxAttempts, delay, cause,
        )
        pending = scheduler.schedule(delay) { executor.execute { retry(current) } }
    }

    private inline fun ifCurrent(current: Int, action: () -> Unit) = synchronized(lock) {
        if (current == generation) action()
    }
}
