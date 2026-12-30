package com.polydock.transport

import com.polydock.protocol.ControlFraming
import com.polydock.protocol.v1.Envelope
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/** Envelopes over one connection. Sending is thread safe; receive from one thread. */
class ControlChannel(
    private val input: InputStream,
    private val output: OutputStream,
    private val resource: Closeable,
) : Closeable {
    private val writeLock = Any()

    fun send(message: Envelope) = synchronized(writeLock) { ControlFraming.write(output, message) }

    /** Null when the peer closed cleanly between messages. */
    fun receive(maxSize: Int): Envelope? = ControlFraming.read(input, maxSize)

    override fun close() = resource.close()

    companion object {
        const val MAX_AUTHENTICATED = ControlFraming.MAX_MESSAGE_SIZE
        const val MAX_UNAUTHENTICATED = ControlFraming.MAX_UNAUTHENTICATED_SIZE
    }
}
