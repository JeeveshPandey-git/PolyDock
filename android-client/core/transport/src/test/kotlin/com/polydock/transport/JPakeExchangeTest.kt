package com.polydock.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class JPakeExchangeTest {
    private val clientNonce = ByteArray(32) { 1 }
    private val serverNonce = ByteArray(32) { 2 }

    private fun exchange(phonePin: String, pcPin: String): Pair<JPakeExchange, JPakeExchange> {
        val phone = JPakeExchange.phone("test-device", phonePin)
        val pc = JPakeExchange.pc(SERVER_ID, pcPin)
        val phoneRound1 = phone.createRound1()
        val pcRound1 = pc.createRound1()
        pc.receiveRound1(phoneRound1)
        phone.receiveRound1(pcRound1)
        val phoneRound2 = phone.createRound2()
        val pcRound2 = pc.createRound2()
        pc.receiveRound2(phoneRound2)
        phone.receiveRound2(pcRound2)
        return phone to pc
    }

    private fun JPakeExchange.confirm(fingerprint: ByteArray = FINGERPRINT) =
        createConfirm(clientNonce, serverNonce, fingerprint)

    @Test
    fun theSamePinConfirmsBothWaysAndThePhoneLearnsTheServerId() {
        val (phone, pc) = exchange("493817", "493817")

        assertTrue(pc.verifyConfirm(phone.confirm(), clientNonce, serverNonce, FINGERPRINT))
        assertTrue(phone.verifyConfirm(pc.confirm(), clientNonce, serverNonce, FINGERPRINT))
        assertEquals(SERVER_ID, phone.serverId)
    }

    @Test
    fun aWrongPinFailsConfirmation() {
        val (phone, pc) = exchange("493817", "493818")

        assertFalse(pc.verifyConfirm(phone.confirm(), clientNonce, serverNonce, FINGERPRINT))
        assertFalse(phone.verifyConfirm(pc.confirm(), clientNonce, serverNonce, FINGERPRINT))
    }

    @Test
    fun aRelayWithAnotherCertificateFailsConfirmation() {
        val (phone, pc) = exchange("493817", "493817")
        val relayFingerprint = ByteArray(32) { 5 }

        assertFalse(phone.verifyConfirm(pc.confirm(), clientNonce, serverNonce, relayFingerprint))
    }

    @Test
    fun aMessageFromTheWrongKindOfPeerIsRejected() {
        val phone = JPakeExchange.phone("test-device", "493817")
        phone.createRound1()
        val impostor = JPakeExchange.phone("other-device", "493817").createRound1()

        assertThrows(ProtocolViolationException::class.java) { phone.receiveRound1(impostor) }
    }
}
