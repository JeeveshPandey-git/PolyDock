package com.polydock.protocol

import com.google.protobuf.ByteString
import com.polydock.protocol.v1.ConnectionRole
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.Hello
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ControlEnvelopeTest {
    private val golden = Vectors.control.bytes("hello")

    private fun hello(): Envelope = Envelope.newBuilder()
        .setRequestId(1)
        .setHello(
            Hello.newBuilder()
                .setRole(ConnectionRole.CONNECTION_ROLE_CONTROL)
                .setDeviceId("test-device")
                .setClientNonce(ByteString.copyFrom(ByteArray(32) { it.toByte() }))
                .setProtocolVersion(1)
                .setVersionName("9.9.9-test")
                .setCodename("Vector"),
        )
        .build()

    @Test
    fun helloSerialisesToTheGoldenBytes() {
        assertArrayEquals(golden, hello().toByteArray())
    }

    @Test
    fun goldenBytesParseBackToTheSameMessage() {
        val parsed = Envelope.parseFrom(golden)

        assertEquals(hello(), parsed)
        assertEquals(Envelope.BodyCase.HELLO, parsed.bodyCase)
    }
}
