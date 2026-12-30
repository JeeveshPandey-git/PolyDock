package com.polydock.transport

import com.polydock.protocol.v1.ConnectionRole
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.ErrorCode
import com.polydock.protocol.v1.VersionMismatch
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PairingHandshakeTest {
    private fun qr(pc: ScriptedPc, secret: ByteArray = QR_SECRET) =
        PairingHandshake.withQr(pc.channel, PHONE, secret, SERVER_ID, FINGERPRINT)

    private fun pin(pc: ScriptedPc, pin: String = "493817") =
        PairingHandshake.withPin(pc.channel, PHONE, pin, FINGERPRINT)

    @Test
    fun qrPairingReturnsTheKeyAndSendsTheDeviceName() {
        var name = ""
        var role = ConnectionRole.CONNECTION_ROLE_UNSPECIFIED
        ScriptedPc { pc ->
            val hello = pc.acceptQrPairing()
            name = hello.deviceName
            role = hello.role
        }.use { pc ->
            val result = qr(pc)

            assertArrayEquals(KEY, result.pairingKey)
            assertEquals(SERVER_ID, result.serverId)
            pc.await()
            assertEquals("Test phone", name)
            assertEquals(ConnectionRole.CONNECTION_ROLE_PAIRING, role)
        }
    }

    @Test
    fun aWrongQrSecretIsReportedAsAWrongCode() {
        ScriptedPc { it.acceptQrPairing() }.use { pc ->
            val failure = assertThrows(PairingRefusedException::class.java) { qr(pc, ByteArray(16)) }

            assertEquals(PairingRefusedException.Reason.WRONG_CODE, failure.reason)
        }
    }

    @Test
    fun aPcThatIsNotTheOneInTheQrCodeIsRefused() {
        ScriptedPc { it.acceptQrPairing(serverId = "someone-else") }.use { pc ->
            assertThrows(ProtocolViolationException::class.java) { qr(pc) }
        }
    }

    @Test
    fun pinPairingReturnsTheKeyAndTheServerId() {
        ScriptedPc { it.acceptPinPairing("493817") }.use { pc ->
            val result = pin(pc)

            assertArrayEquals(KEY, result.pairingKey)
            assertEquals(SERVER_ID, result.serverId)
            pc.await()
        }
    }

    @Test
    fun aWrongPinIsReportedAsAWrongCode() {
        ScriptedPc { it.acceptPinPairing("111111") }.use { pc ->
            val failure = assertThrows(PairingRefusedException::class.java) { pin(pc) }

            assertEquals(PairingRefusedException.Reason.WRONG_CODE, failure.reason)
        }
    }

    @Test
    fun aKeyOfferedBeforeThePcProvesThePinIsNotAccepted() {
        ScriptedPc { it.acceptPinPairing("493817", sendConfirm = false) }.use { pc ->
            assertThrows(ProtocolViolationException::class.java) { pin(pc) }
        }
    }

    @Test
    fun aClosedPairingScreenIsReported() {
        ScriptedPc { pc ->
            pc.hello()
            pc.refuse(ErrorCode.ERROR_CODE_PAIRING_CLOSED)
        }.use { pc ->
            val failure = assertThrows(PairingRefusedException::class.java) { pin(pc) }

            assertEquals(PairingRefusedException.Reason.CLOSED, failure.reason)
        }
    }

    @Test
    fun aVersionMismatchStopsPairing() {
        ScriptedPc { pc ->
            pc.hello()
            pc.send(
                Envelope.newBuilder().setVersionMismatch(
                    VersionMismatch.newBuilder().setServerProtocolVersion(2).setServerVersionName("0.3.0"),
                ).build(),
            )
        }.use { pc ->
            assertThrows(VersionMismatchException::class.java) { qr(pc) }
        }
    }
}
