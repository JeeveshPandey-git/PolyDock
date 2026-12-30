package com.polydock.protocol

import com.polydock.protocol.v1.Envelope
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ControlFramingTest {
    private val golden = Vectors.control.bytes("hello")
    private val envelope = Envelope.parseFrom(golden)

    private fun frame() = ByteArrayOutputStream().also { ControlFraming.write(it, envelope) }.toByteArray()

    @Test
    fun aFrameIsABigEndianLengthThenTheEnvelope() {
        val expected = byteArrayOf(0, 0, 0, golden.size.toByte()) + golden

        assertArrayEquals(expected, frame())
    }

    @Test
    fun framesSurviveBeingDeliveredOneByteAtATime() {
        val trickle = object : FilterInputStream(ByteArrayInputStream(frame() + frame())) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 1))
        }

        assertEquals(envelope, ControlFraming.read(trickle, 1024))
        assertEquals(envelope, ControlFraming.read(trickle, 1024))
        assertNull(ControlFraming.read(trickle, 1024))
    }

    @Test
    fun aTruncatedFrameIsReported() {
        for (length in listOf(2, 6)) {
            assertThrows(EOFException::class.java) {
                ControlFraming.read(ByteArrayInputStream(frame().copyOf(length)), 1024)
            }
        }
    }

    @Test
    fun impossibleLengthsAreRefusedBeforeAllocating() {
        val huge = byteArrayOf(-1, -1, -1, -1)
        val empty = byteArrayOf(0, 0, 0, 0)

        for (bytes in listOf(huge, empty, frame())) {
            assertThrows(IOException::class.java) {
                ControlFraming.read(ByteArrayInputStream(bytes), 8)
            }
        }
    }
}
