package com.polydock.protocol

import com.polydock.protocol.v1.ConnectionRole
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** The byte layouts the Windows server computes (protocol/testvectors/auth-v1). */
class AuthVectorTest {
    private val v = Vectors.auth

    private val transcript by lazy {
        SessionAuth.transcript(
            ConnectionRole.forNumber(v.number("role").toInt())!!,
            v.text("deviceId"),
            v.bytes("clientNonce"),
            v.bytes("serverNonce"),
            v.number("protocolVersion").toInt(),
            v.number("protocolVersion").toInt(),
            v.bytes("fingerprint"),
        )
    }

    @Test
    fun sessionTranscriptMatches() {
        assertArrayEquals(v.bytes("transcript"), transcript)
    }

    @Test
    fun sessionMacsMatch() {
        assertArrayEquals(v.bytes("clientMac"), SessionAuth.clientMac(v.bytes("pairingKey"), transcript))
        assertArrayEquals(v.bytes("serverMac"), SessionAuth.serverMac(v.bytes("pairingKey"), transcript))
    }

    @Test
    fun qrProofMatches() {
        val proof = PairingCrypto.qrProof(
            v.bytes("qrSecret"), v.text("deviceId"), v.bytes("clientNonce"),
            v.bytes("serverNonce"), v.bytes("fingerprint"),
        )

        assertArrayEquals(v.bytes("qrProof"), proof)
    }

    @Test
    fun pinConfirmationMatches() {
        val key = PairingCrypto.confirmationKey(v.bytes("keyingMaterial"))
        fun mac(role: String) = PairingCrypto.confirmationMac(
            key, role,
            PairingCrypto.phoneParticipantId(v.text("deviceId")),
            PairingCrypto.pcParticipantId(v.text("serverId")),
            v.bytes("clientNonce"), v.bytes("serverNonce"), v.bytes("fingerprint"),
        )

        assertArrayEquals(v.bytes("confirmationKey"), key)
        assertArrayEquals(v.bytes("phoneConfirm"), mac(PairingCrypto.PHONE_ROLE))
        assertArrayEquals(v.bytes("pcConfirm"), mac(PairingCrypto.PC_ROLE))
    }

    @Test
    fun qrTextFromThePcParses() {
        val uri = checkNotNull(PairingUri.parse(v.text("qrText")))

        assertEquals(v.number("protocolVersion").toInt(), uri.protocolVersion)
        assertEquals(v.text("serverId"), uri.serverId)
        assertEquals(listOf("192.168.1.20", "10.0.0.5"), uri.addresses)
        assertEquals(47810, uri.port)
        assertArrayEquals(v.bytes("fingerprint"), uri.fingerprint)
        assertArrayEquals(v.bytes("qrSecret"), uri.secret)
    }
}
