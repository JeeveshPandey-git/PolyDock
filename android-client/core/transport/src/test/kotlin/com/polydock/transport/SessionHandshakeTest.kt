package com.polydock.transport

import com.polydock.protocol.v1.ConnectionRole
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.VersionMismatch
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** HMAC session authentication (PROTOCOL.md section 4). */
class SessionHandshakeTest {
    private fun authenticate(
        pc: ScriptedPc,
        role: ConnectionRole = ConnectionRole.CONNECTION_ROLE_CONTROL,
        sessionId: Long = 0,
    ) = SessionHandshake.authenticate(pc.channel, PHONE, role, KEY, FINGERPRINT, sessionId)

    @Test
    fun aControlSessionGetsAnIdAndAUdpSecret() {
        ScriptedPc { it.acceptSession(sessionId = -2) }.use { pc ->
            val result = authenticate(pc)

            assertEquals(0xFFFF_FFFEL, result.sessionId)
            assertArrayEquals(ByteArray(32) { 9 }, result.udpSecret)
            assertEquals("0.1.0-alpha", result.pcVersionName)
            pc.await()
        }
    }

    @Test
    fun aPcWithoutThePairingKeyIsRejected() {
        ScriptedPc { it.acceptSession(key = ByteArray(32)) }.use { pc ->
            assertThrows(AuthRejectedException::class.java) { authenticate(pc) }
        }
    }

    @Test
    fun aConnectionClosedAfterAuthMeansThePcNoLongerKnowsThisPhone() {
        ScriptedPc { pc ->
            pc.hello()
            pc.send(
                Envelope.newBuilder().setChallenge(
                    com.polydock.protocol.v1.Challenge.newBuilder()
                        .setServerNonce(bytes(ByteArray(32))).setProtocolVersion(1),
                ).build(),
            )
            pc.next()
        }.use { pc ->
            assertThrows(AuthRejectedException::class.java) { authenticate(pc) }
        }
    }

    @Test
    fun aVersionMismatchSaysWhichSideToUpdate() {
        ScriptedPc { pc ->
            pc.hello()
            pc.send(
                Envelope.newBuilder().setVersionMismatch(
                    VersionMismatch.newBuilder()
                        .setServerProtocolVersion(2).setServerVersionName("0.3.0")
                        .setClientProtocolVersion(1).setClientVersionName("0.1.0-alpha"),
                ).build(),
            )
        }.use { pc ->
            val failure = assertThrows(VersionMismatchException::class.java) { authenticate(pc) }

            assertTrue(failure.updatePhone)
            assertEquals(1, failure.phoneProtocol)
            assertEquals(2, failure.pcProtocol)
            assertEquals("0.3.0", failure.pcVersionName)
        }
    }

    @Test
    fun aChallengeForAnotherProtocolIsRefusedWithoutAuthenticating() {
        var sentAuth = true
        ScriptedPc { pc ->
            pc.hello()
            pc.send(
                Envelope.newBuilder().setChallenge(
                    com.polydock.protocol.v1.Challenge.newBuilder()
                        .setServerNonce(bytes(ByteArray(32))).setProtocolVersion(0),
                ).build(),
            )
            sentAuth = pc.receive(1024) != null
        }.use { pc ->
            val failure = assertThrows(VersionMismatchException::class.java) { authenticate(pc) }

            assertFalse(failure.updatePhone)
            pc.channel.close()
            pc.await()
            assertFalse(sentAuth)
        }
    }

    @Test
    fun aTunnelNamesTheSessionItBelongsTo() {
        var seen = 0L
        ScriptedPc { pc ->
            seen = Integer.toUnsignedLong(pc.acceptSession(sessionId = -2, udpSecret = null).sessionId)
        }.use { pc ->
            val result = authenticate(pc, ConnectionRole.CONNECTION_ROLE_TUNNEL_REALTIME, 0xFFFF_FFFEL)

            assertEquals(null, result.udpSecret)
            pc.await()
            assertEquals(0xFFFF_FFFEL, seen)
        }
    }

    @Test
    fun aTunnelAttachedToTheWrongSessionIsRefused() {
        ScriptedPc { it.acceptSession(sessionId = 8, udpSecret = null) }.use { pc ->
            assertThrows(ProtocolViolationException::class.java) {
                authenticate(pc, ConnectionRole.CONNECTION_ROLE_BULK, 7)
            }
        }
    }
}
