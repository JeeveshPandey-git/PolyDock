package com.polydock.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DatagramHeaderTest {
    private val vectors = Vectors.datagram

    @Test
    fun writeMatchesGoldenHeader() {
        for (name in Vectors.names) {
            val bytes = ByteArray(DatagramHeader.SIZE)

            vectors.header(name).write(bytes)

            assertArrayEquals(name, vectors.bytes("$name.header"), bytes)
        }
    }

    @Test
    fun readParsesGoldenHeader() {
        for (name in Vectors.names) {
            val datagram = vectors.bytes("$name.datagram")
            val header = DatagramHeader()

            assertTrue(name, header.read(datagram, datagram.size))
            assertEquals(name, vectors.header(name).fields(), header.fields())
        }
    }

    // Offsets refer to PROTOCOL.md section 6.
    @Test
    fun readRejectsACorruptField() {
        val corruptions = listOf(
            0 to 0x00,  // magic
            3 to 0x55,  // unknown stream type
            4 to 0x08,  // unknown flag bit
            7 to 0x09,  // payload length disagrees with datagram length
            27 to 0x00, // fragment count 0
            25 to 0x01, // fragment index not below count
        )
        for ((offset, value) in corruptions) {
            val datagram = vectors.bytes("pointer.datagram")
            datagram[offset] = value.toByte()

            assertFalse("offset $offset", DatagramHeader().read(datagram, datagram.size))
        }
    }

    @Test
    fun readRejectsABadDatagramLength() {
        for (length in listOf(0, 43, 1201)) {
            val datagram = ByteArray(1201)
            vectors.bytes("keepalive.datagram").copyInto(datagram, endIndex = 28)

            assertFalse("length $length", DatagramHeader().read(datagram, length))
        }
    }
}
