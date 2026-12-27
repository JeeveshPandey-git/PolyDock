package com.polydock.protocol

import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DatagramCipherTest {
    private val v = Vectors.datagram
    private val version = v.number("protocolVersion").toInt()
    private val session = v.number("sessionId")

    private fun sealer(direction: String = "c2s") = DatagramSealer(v.bytes("key.$direction"), version, session)

    private fun opener(direction: String = "c2s") = DatagramOpener(v.bytes("key.$direction"), version, session)

    private fun buffer() = ByteArray(DatagramHeader.MAX_DATAGRAM_SIZE)

    private fun DatagramOpener.accepts(datagram: ByteArray) = open(datagram, datagram.size, buffer(), DatagramHeader())

    private fun DatagramSealer.seal(type: StreamType, timestamp: Long, payload: ByteArray, into: ByteArray) =
        seal(type, 0, 0, timestamp, payload, 0, payload.size, into)

    @Test
    fun deriveMatchesGoldenKeys() {
        val keys = DatagramKeys.derive(v.bytes("udpSecret"), session)

        assertArrayEquals(v.bytes("key.c2s"), keys.clientToServer)
        assertArrayEquals(v.bytes("key.s2c"), keys.serverToClient)
    }

    @Test
    fun encryptMatchesGoldenDatagrams() {
        for (name in Vectors.names) {
            val key = SecretKeySpec(v.bytes("key.${v.text("$name.direction")}"), "AES")
            val payload = v.bytes("$name.payload")
            val destination = buffer()

            val written = DatagramCrypto.seal(
                Cipher.getInstance(DatagramCrypto.TRANSFORMATION), key,
                v.header(name), payload, 0, destination,
            )

            assertArrayEquals(name, v.bytes("$name.datagram"), destination.copyOf(written))
        }
    }

    @Test
    fun openRecoversGoldenPayloads() {
        for (name in Vectors.names) {
            val datagram = v.bytes("$name.datagram")
            val plaintext = buffer()
            val header = DatagramHeader()

            val opened = opener(v.text("$name.direction")).open(datagram, datagram.size, plaintext, header)

            assertTrue(name, opened)
            assertEquals(name, v.header(name).fields(), header.fields())
            assertArrayEquals(name, v.bytes("$name.payload"), plaintext.copyOf(header.payloadLength))
        }
    }

    @Test
    fun sealerStartsEachStreamAtSequenceZeroAndCountsUp() {
        val sealer = sealer()
        val destination = buffer()
        val payload = v.bytes("pointer.payload")

        var written = sealer.seal(StreamType.POINTER_MOTION, 1_000_000, payload, destination)
        assertArrayEquals(v.bytes("pointer.datagram"), destination.copyOf(written))

        written = sealer.seal(StreamType.POINTER_MOTION, 1_000_001, payload, destination)
        val second = DatagramHeader()
        assertTrue(second.read(destination, written))
        assertEquals(1L, second.sequence)

        written = sealer.seal(StreamType.KEEPALIVE, 2_000_000, ByteArray(0), destination)
        assertArrayEquals(v.bytes("keepalive.datagram"), destination.copyOf(written))
    }

    @Test
    fun sealerRefusesToReachTheSequenceLimit() {
        val sealer = DatagramSealer(v.bytes("key.c2s"), version, session, firstSequence = 0xFFFEFFFFL)
        val destination = buffer()

        sealer.seal(StreamType.KEEPALIVE, 0, ByteArray(0), destination)

        assertThrows(IllegalStateException::class.java) {
            sealer.seal(StreamType.KEEPALIVE, 0, ByteArray(0), destination)
        }
    }

    @Test
    fun sealerAcceptsTheLargestPayloadAndRejectsOneByteMore() {
        val sealer = sealer()
        val destination = buffer()

        assertEquals(1200, sealer.seal(StreamType.WEBCAM_VIDEO, 0, ByteArray(1156), destination))

        assertThrows(IllegalArgumentException::class.java) {
            sealer.seal(StreamType.WEBCAM_VIDEO, 0, ByteArray(1157), destination)
        }
    }

    @Test
    fun openerRejectsAModifiedDatagram() {
        // session id, timestamp, ciphertext, tag
        for (offset in listOf(10, 20, 28, 51)) {
            val datagram = v.bytes("pointer.datagram")
            datagram[offset] = (datagram[offset].toInt() xor 0x01).toByte()

            assertFalse("offset $offset", opener().accepts(datagram))
        }
    }

    @Test
    fun openerRejectsAReplayAndWipesThePlaintext() {
        val opener = opener()
        val datagram = v.bytes("pointer.datagram")
        val plaintext = buffer()

        assertTrue(opener.open(datagram, datagram.size, plaintext, DatagramHeader()))
        assertFalse(opener.open(datagram, datagram.size, plaintext, DatagramHeader()))
        assertArrayEquals(ByteArray(8), plaintext.copyOf(8))
    }

    @Test
    fun aForgedDatagramDoesNotUseUpItsSequenceNumber() {
        val opener = opener()
        val forged = v.bytes("pointer.datagram")
        forged[forged.lastIndex] = (forged.last().toInt() xor 0x01).toByte()

        assertFalse(opener.accepts(forged))
        assertTrue(opener.accepts(v.bytes("pointer.datagram")))
    }

    @Test
    fun openerRejectsTheOtherDirectionKeyVersionOrSession() {
        val datagram = v.bytes("pointer.datagram")

        assertFalse(opener("s2c").accepts(datagram))
        assertFalse(DatagramOpener(v.bytes("key.c2s"), version + 1, session).accepts(datagram))
        assertFalse(DatagramOpener(v.bytes("key.c2s"), version, session + 1).accepts(datagram))
    }
}
