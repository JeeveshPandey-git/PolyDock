package com.polydock.protocol

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * USB tunnel framing (PROTOCOL.md section 7): u16 big-endian length, then the datagram,
 * still encrypted. Callers serialise writes and authenticate the connection first.
 */
object TunnelFraming {
    private const val PREFIX_SIZE = 2
    private const val MIN_DATAGRAM_SIZE = DatagramHeader.SIZE + DatagramHeader.TAG_SIZE

    /** Size of the reusable buffer that [write] needs. */
    const val SCRATCH_SIZE = PREFIX_SIZE + DatagramHeader.MAX_DATAGRAM_SIZE

    fun write(output: OutputStream, datagram: ByteArray, length: Int, scratch: ByteArray) {
        require(isValidLength(length) && length <= datagram.size) { "Not a datagram: $length bytes." }
        // One write per frame, so TCP_NODELAY does not send the prefix on its own.
        scratch.put(0, length.toLong(), PREFIX_SIZE)
        datagram.copyInto(scratch, PREFIX_SIZE, 0, length)
        output.write(scratch, 0, PREFIX_SIZE + length)
    }

    /**
     * Reads one datagram into [buffer] and returns its length,
     * or -1 when the peer closed cleanly between frames.
     *
     * @throws EOFException the stream ended inside a frame.
     * @throws IOException impossible length. Close the connection.
     */
    fun read(input: InputStream, buffer: ByteArray): Int {
        require(buffer.size >= DatagramHeader.MAX_DATAGRAM_SIZE) { "Buffer must hold a maximum-size datagram." }
        val first = input.read()
        if (first < 0) return -1
        val second = input.read()
        if (second < 0) throw EOFException("Stream ended inside a length prefix.")

        val length = (first shl 8) or second
        if (!isValidLength(length)) throw IOException("Impossible frame length $length.")

        var filled = 0
        while (filled < length) {
            val count = input.read(buffer, filled, length - filled)
            if (count < 0) throw EOFException("Stream ended inside a datagram.")
            filled += count
        }
        return length
    }

    private fun isValidLength(length: Int) = length in MIN_DATAGRAM_SIZE..DatagramHeader.MAX_DATAGRAM_SIZE
}
