package com.polydock.transport

import com.google.protobuf.ByteString
import com.polydock.protocol.DatagramKeys
import com.polydock.protocol.SessionAuth
import com.polydock.protocol.v1.Auth
import com.polydock.protocol.v1.ConnectionRole
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.Hello
import java.io.EOFException
import java.security.MessageDigest
import java.security.SecureRandom

class AuthResult(
    val sessionId: Long,
    /** Only on CONTROL connections. */
    val udpSecret: ByteArray?,
    val pcVersionName: String,
    val pcCodename: String,
)

/** The phone's half of session authentication (PROTOCOL.md section 4). */
object SessionHandshake {
    fun authenticate(
        channel: ControlChannel,
        phone: PhoneInfo,
        role: ConnectionRole,
        pairingKey: ByteArray,
        fingerprint: ByteArray,
        sessionId: Long = 0,
        random: SecureRandom = SecureRandom(),
    ): AuthResult {
        val clientNonce = ByteArray(SessionAuth.NONCE_SIZE).also(random::nextBytes)
        channel.sendHello(phone.hello(role, clientNonce).setSessionId(sessionId.toInt()))

        // A clean close here is an ordinary lost connection, so it may be retried.
        val first = channel.expect(phone) ?: throw PolyDockException("The PC closed the connection.")
        if (!first.hasChallenge()) throw ProtocolViolationException("The PC sent no challenge.")
        val challenge = first.challenge
        val pcVersion = cleanLabel(challenge.versionName, UNKNOWN_VERSION)
        if (challenge.protocolVersion != phone.protocolVersion) {
            throw VersionMismatchException(phone.versionName, phone.protocolVersion, pcVersion, challenge.protocolVersion)
        }
        val serverNonce = challenge.serverNonce.toByteArray()
        if (serverNonce.size != SessionAuth.NONCE_SIZE) throw ProtocolViolationException("Bad server nonce.")

        val transcript = SessionAuth.transcript(
            role, phone.deviceId, clientNonce, serverNonce,
            phone.protocolVersion, challenge.protocolVersion, fingerprint,
        )
        val mac = ByteString.copyFrom(SessionAuth.clientMac(pairingKey, transcript))
        channel.send(Envelope.newBuilder().setAuth(Auth.newBuilder().setMac(mac)).build())

        // The PC does not answer a wrong Auth: it just closes.
        val reply = try {
            channel.expect(phone)
        } catch (_: EOFException) {
            null
        } ?: throw AuthRejectedException()
        if (!reply.hasAuthOk()) throw ProtocolViolationException("The PC did not confirm the session.")
        val ok = reply.authOk
        if (!MessageDigest.isEqual(ok.mac.toByteArray(), SessionAuth.serverMac(pairingKey, transcript))) {
            throw AuthRejectedException()
        }

        val id = Integer.toUnsignedLong(ok.sessionId)
        val isControl = role == ConnectionRole.CONNECTION_ROLE_CONTROL
        val secret = if (isControl) ok.udpSecret.toByteArray() else null
        if (isControl && (id == 0L || secret?.size != DatagramKeys.SECRET_SIZE)) {
            throw ProtocolViolationException("The PC sent no usable session keys.")
        }
        if (!isControl && id != sessionId) throw ProtocolViolationException("Attached to the wrong session.")

        return AuthResult(id, secret, pcVersion, cleanLabel(challenge.codename, ""))
    }
}

internal const val UNKNOWN_VERSION = "an unknown version"

internal fun PhoneInfo.hello(role: ConnectionRole, clientNonce: ByteArray): Hello.Builder = Hello.newBuilder()
    .setRole(role)
    .setDeviceId(deviceId)
    .setClientNonce(ByteString.copyFrom(clientNonce))
    .setProtocolVersion(protocolVersion)
    .setVersionName(versionName)
    .setCodename(codename)

internal fun ControlChannel.sendHello(hello: Hello.Builder) =
    send(Envelope.newBuilder().setRequestId(1).setHello(hello).build())

/** The next message, with the refusals any unauthenticated step can get turned into exceptions. */
internal fun ControlChannel.expect(phone: PhoneInfo): Envelope? {
    val message = receive(ControlChannel.MAX_UNAUTHENTICATED) ?: return null
    if (message.hasVersionMismatch()) {
        val mismatch = message.versionMismatch
        throw VersionMismatchException(
            phone.versionName,
            phone.protocolVersion,
            cleanLabel(mismatch.serverVersionName, UNKNOWN_VERSION),
            mismatch.serverProtocolVersion,
        )
    }
    if (message.hasError()) throw refusal(message.error.code)
    return message
}
