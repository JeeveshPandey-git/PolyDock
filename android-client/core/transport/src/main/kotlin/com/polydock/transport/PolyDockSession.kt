package com.polydock.transport

import com.polydock.module.BulkConnection
import com.polydock.module.ModuleHost
import com.polydock.module.ModuleSession
import com.polydock.protocol.DatagramHeader
import com.polydock.protocol.DatagramKeyPair
import com.polydock.protocol.DatagramOpener
import com.polydock.protocol.DatagramSealer
import com.polydock.protocol.StreamType
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.Ping
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Called on background threads. */
interface SessionListener {
    /** After each answered ping. [datagramsAlive] means the PC's datagrams are arriving. */
    fun onStatus(roundTripMillis: Long?, datagramsAlive: Boolean)

    /** Exactly once. [cause] is null when this side closed the session. */
    fun onClosed(cause: Throwable?)
}

/**
 * Everything that lives exactly as long as one CONTROL connection, including the
 * datagram keys and sequence numbers. Never call it from the Android main thread.
 */
class PolyDockSession(
    private val control: ControlChannel,
    private val link: DatagramLink,
    keys: DatagramKeyPair,
    override val sessionId: Long,
    protocolVersion: Int,
    private val listener: SessionListener,
    private val pingIntervalMillis: Long = 2_000,
    private val keepaliveIntervalMillis: Long = 1_000,
    private val modules: ModuleHost? = null,
    private val bulk: (() -> BulkConnection)? = null,
) : Closeable, ModuleSession {
    private val sealer = DatagramSealer(keys.clientToServer, protocolVersion, sessionId)
    private val opener = DatagramOpener(keys.serverToClient, protocolVersion, sessionId)
    private val closed = AtomicBoolean()
    private val sendLock = Any()
    private val outgoing = ByteArray(DatagramHeader.MAX_DATAGRAM_SIZE)
    private val timers = Executors.newScheduledThreadPool(2) { task ->
        Thread(task, "polydock-timer").apply { isDaemon = true }
    }

    @Volatile private var heardDatagram = false
    @Volatile private var lastDatagramNanos = 0L

    override val isOpen: Boolean get() = !closed.get()

    fun start() {
        // Modules are running before the first message from the PC is read.
        modules?.openSession(this)
        if (closed.get()) return
        thread(isDaemon = true, name = "polydock-control") { readControl() }
        thread(isDaemon = true, name = "polydock-datagram") { readDatagrams() }
        schedule(keepaliveIntervalMillis) { sendDatagram(StreamType.KEEPALIVE, 0, 0, EMPTY, 0, 0) }
        schedule(pingIntervalMillis) {
            send(Envelope.newBuilder().setPing(Ping.newBuilder().setSentAtUs(micros())).build())
        }
    }

    /** A failed send ends the session. */
    override fun send(message: Envelope) {
        if (closed.get()) return
        try {
            control.send(message)
        } catch (failure: IOException) {
            end(failure)
        }
    }

    /** Seals and sends one datagram. Lost datagrams are not an error. */
    override fun sendDatagram(
        streamType: StreamType,
        streamId: Int,
        flags: Int,
        payload: ByteArray,
        offset: Int,
        length: Int,
    ) {
        if (closed.get()) return
        synchronized(sendLock) {
            val size = sealer.seal(streamType, streamId, flags, micros(), payload, offset, length, outgoing)
            try {
                link.send(outgoing, size)
            } catch (_: IOException) {
                // A dead link is noticed by the read loops.
            }
        }
    }

    override fun openBulk(): BulkConnection {
        if (closed.get()) throw IOException("The session has ended.")
        return bulk?.invoke() ?: super.openBulk()
    }

    override fun close() = end(null)

    private fun readControl() {
        try {
            while (true) {
                val message = control.receive(ControlChannel.MAX_AUTHENTICATED) ?: break
                if (message.hasPong()) {
                    val roundTrip = (micros() - message.pong.pingSentAtUs).coerceAtLeast(0) / 1_000
                    listener.onStatus(roundTrip, datagramsAlive())
                } else {
                    // A message no module takes is ignored. The phone never answers with an Error.
                    modules?.dispatchControl(this, message)
                }
            }
            end(PolyDockException("The PC ended the session."))
        } catch (failure: Exception) {
            end(failure)
        }
    }

    private fun readDatagrams() {
        val buffer = ByteArray(RECEIVE_BUFFER)
        val plaintext = ByteArray(DatagramHeader.MAX_DATAGRAM_SIZE)
        val header = DatagramHeader()
        try {
            while (!closed.get()) {
                val length = link.receive(buffer)
                if (length < 0) return end(PolyDockException("The data channel closed."))
                // Anything that does not authenticate is dropped silently.
                if (length > 0 && opener.open(buffer, length, plaintext, header)) {
                    lastDatagramNanos = System.nanoTime()
                    heardDatagram = true
                    if (header.streamType != StreamType.KEEPALIVE) {
                        modules?.dispatchDatagram(this, header, plaintext)
                    }
                }
            }
        } catch (failure: Exception) {
            end(failure)
        }
    }

    private fun datagramsAlive() = heardDatagram && System.nanoTime() - lastDatagramNanos < SILENCE_NANOS

    private fun schedule(intervalMillis: Long, task: () -> Unit) {
        timers.scheduleWithFixedDelay(
            { runCatching(task).onFailure { end(it) } },
            0,
            intervalMillis,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun end(cause: Throwable?) {
        if (!closed.compareAndSet(false, true)) return
        timers.shutdownNow()
        runCatching { link.close() }
        runCatching { control.close() }
        // The sockets go first, so a module blocked in a send is released before it is stopped.
        modules?.closeSession(this)
        listener.onClosed(cause)
    }

    private fun micros() = System.nanoTime() / 1_000

    private companion object {
        val EMPTY = ByteArray(0)

        // Larger than a legal datagram, so an oversized one is seen and discarded.
        const val RECEIVE_BUFFER = 2048
        const val SILENCE_NANOS = 3_000_000_000L
    }
}
