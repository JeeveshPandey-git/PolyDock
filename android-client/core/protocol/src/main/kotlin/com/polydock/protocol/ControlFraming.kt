package com.polydock.protocol

import com.polydock.protocol.v1.Envelope
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Control framing (PROTOCOL.md section 5): u32 big-endian length, then an Envelope. */
object ControlFraming {
    private const val PREFIX_SIZE = 4
    const val MAX_MESSAGE_SIZE = 1024 * 1024

    /** Nothing exchanged before authentication is larger than a J-PAKE round. */
    const val MAX_UNAUTHENTICATED_SIZE = 16 * 1024

    /** Callers serialise writes on one stream. */
    fun write(output: OutputStream, message: Envelope) {
        val body = message.toByteArray()
        require(body.size in 1..MAX_MESSAGE_SIZE) { "Impossible message size ${body.size}." }
        // One write per frame, so TCP_NODELAY does not send the prefix on its own.
        val frame = ByteArray(PREFIX_SIZE + body.size)
        frame.put(0, body.size.toLong(), PREFIX_SIZE)
        body.copyInto(frame, PREFIX_SIZE)
        output.write(frame)
        output.flush()
    }

    /**
     * Returns null when the peer closed cleanly between messages.
     *
     * @throws EOFException the stream ended inside a message.
     * @throws IOException impossible length or not a message. Close the connection.
     */
    fun read(input: InputStream, maxSize: Int): Envelope? {
        val prefix = ByteArray(PREFIX_SIZE)
        val read = fill(input, prefix)
        if (read == 0) return null
        if (read < PREFIX_SIZE) throw EOFException("Stream ended inside a length prefix.")

        val length = prefix.get(0, PREFIX_SIZE)
        if (length < 1 || length > maxSize) throw IOException("Impossible message length $length.")

        val body = ByteArray(length.toInt())
        if (fill(input, body) < body.size) throw EOFException("Stream ended inside a message.")
        return Envelope.parseFrom(body) // Throws InvalidProtocolBufferException, an IOException.
    }

    private fun fill(input: InputStream, buffer: ByteArray): Int {
        var filled = 0
        while (filled < buffer.size) {
            val count = input.read(buffer, filled, buffer.size - filled)
            if (count < 0) break
            filled += count
        }
        return filled
    }
}
