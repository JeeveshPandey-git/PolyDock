package com.polydock.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TunnelFramingTest {
    private val v = Vectors.datagram

    private fun read(input: InputStream, buffer: ByteArray = ByteArray(DatagramHeader.MAX_DATAGRAM_SIZE)) =
        TunnelFraming.read(input, buffer)

    private fun hex(text: String) = ByteArrayInputStream(text.chunked(2).map { it.toInt(16).toByte() }.toByteArray())

    @Test
    fun writeMatchesGoldenFrame() {
        val output = ByteArrayOutputStream()
        val datagram = v.bytes("pointer.datagram")

        TunnelFraming.write(output, datagram, datagram.size, ByteArray(TunnelFraming.SCRATCH_SIZE))

        assertArrayEquals(v.bytes("pointer.tunnelFrame"), output.toByteArray())
    }

    @Test
    fun readSplitsBackToBackFramesDeliveredOneByteAtATime() {
        val bytes = v.bytes("pointer.tunnelFrame") + v.bytes("keepalive.tunnelFrame")
        val trickle = object : FilterInputStream(ByteArrayInputStream(bytes)) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 1))
        }
        val buffer = ByteArray(DatagramHeader.MAX_DATAGRAM_SIZE)

        val first = read(trickle, buffer)
        assertArrayEquals(v.bytes("pointer.datagram"), buffer.copyOf(first))

        val second = read(trickle, buffer)
        assertArrayEquals(v.bytes("keepalive.datagram"), buffer.copyOf(second))

        assertEquals(-1, read(trickle, buffer))
    }

    @Test
    fun readReportsATruncatedFrame() {
        for (text in listOf("00", "002c50")) {
            assertThrows(text, EOFException::class.java) { read(hex(text)) }
        }
    }

    @Test
    fun readRejectsAnImpossibleLength() {
        // 0, 43 and 1201
        for (text in listOf("0000", "002b", "04b1")) {
            val error = assertThrows(text, IOException::class.java) { read(hex(text)) }
            assertEquals(IOException::class.java, error.javaClass)
        }
    }

    @Test
    fun writeRefusesAnImpossibleLength() {
        for (length in listOf(43, 1201)) {
            assertThrows(IllegalArgumentException::class.java) {
                TunnelFraming.write(
                    ByteArrayOutputStream(), ByteArray(1201), length, ByteArray(TunnelFraming.SCRATCH_SIZE),
                )
            }
        }
    }
}
