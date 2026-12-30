package com.polydock.transport

import com.google.protobuf.ByteString
import com.polydock.protocol.PairingCrypto
import com.polydock.protocol.SessionAuth
import com.polydock.protocol.v1.ConnectionRole
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.PairingMessage
import com.polydock.protocol.v1.QrProof
import java.security.SecureRandom

class PairingResult(val serverId: String, val pairingKey: ByteArray)

/** The phone's half of first-time pairing (PROTOCOL.md section 3). */
object PairingHandshake {
    /** [channel] must already be pinned to the fingerprint from the QR code. */
    fun withQr(
        channel: ControlChannel,
        phone: PhoneInfo,
        qrSecret: ByteArray,
        expectedServerId: String,
        fingerprint: ByteArray,
    ): PairingResult {
        val nonces = start(channel, phone)
        val mac = PairingCrypto.qrProof(qrSecret, phone.deviceId, nonces.client, nonces.server, fingerprint)
        channel.sendPairing(
            PairingMessage.newBuilder().setQrProof(QrProof.newBuilder().setMac(ByteString.copyFrom(mac))),
        )
        return complete(channel, phone, expectedServerId)
    }

    /**
     * [fingerprint] is whatever certificate this connection showed. It is trusted only
     * once the PC's confirmation, which covers it, has been verified.
     */
    fun withPin(channel: ControlChannel, phone: PhoneInfo, pin: String, fingerprint: ByteArray): PairingResult {
        require(pin.length == 6 && pin.all { it in '0'..'9' }) { "The PIN is six digits." }
        val nonces = start(channel, phone)
        val exchange = JPakeExchange.phone(phone.deviceId, pin)

        val round1 = exchange.createRound1()
        channel.sendPairing(PairingMessage.newBuilder().setJpakeRound1(round1))
        val pcRound1 = channel.pairing(phone)
        if (!pcRound1.hasJpakeRound1()) throw ProtocolViolationException("Expected J-PAKE round 1.")
        exchange.receiveRound1(pcRound1.jpakeRound1)

        channel.sendPairing(PairingMessage.newBuilder().setJpakeRound2(exchange.createRound2()))
        val pcRound2 = channel.pairing(phone)
        if (!pcRound2.hasJpakeRound2()) throw ProtocolViolationException("Expected J-PAKE round 2.")
        exchange.receiveRound2(pcRound2.jpakeRound2)

        // The phone proves itself first, so a wrong guess learns nothing about the PIN.
        val confirm = exchange.createConfirm(nonces.client, nonces.server, fingerprint)
        channel.sendPairing(PairingMessage.newBuilder().setJpakeConfirm(confirm))
        val pcConfirm = channel.pairing(phone)
        if (!pcConfirm.hasJpakeConfirm()) throw ProtocolViolationException("The PC did not prove the PIN.")
        if (!exchange.verifyConfirm(pcConfirm.jpakeConfirm, nonces.client, nonces.server, fingerprint)) {
            throw PairingRefusedException(PairingRefusedException.Reason.WRONG_CODE)
        }
        return complete(channel, phone, exchange.serverId)
    }

    private class Nonces(val client: ByteArray, val server: ByteArray)

    private fun start(channel: ControlChannel, phone: PhoneInfo): Nonces {
        val clientNonce = ByteArray(SessionAuth.NONCE_SIZE).also(SecureRandom()::nextBytes)
        val hello = phone.hello(ConnectionRole.CONNECTION_ROLE_PAIRING, clientNonce).setDeviceName(phone.deviceName)
        channel.sendHello(hello)
        val message = channel.pairing(phone)
        val serverNonce = message.challenge.serverNonce.toByteArray()
        if (!message.hasChallenge() || serverNonce.size != SessionAuth.NONCE_SIZE) {
            throw ProtocolViolationException("The PC sent no pairing challenge.")
        }
        return Nonces(clientNonce, serverNonce)
    }

    private fun complete(channel: ControlChannel, phone: PhoneInfo, expectedServerId: String): PairingResult {
        val message = channel.pairing(phone)
        if (!message.hasComplete()) throw ProtocolViolationException("Pairing did not complete.")
        val key = message.complete.pairingKey.toByteArray()
        if (key.size != SessionAuth.KEY_SIZE) throw ProtocolViolationException("Bad pairing key.")
        if (message.complete.serverId != expectedServerId) {
            throw ProtocolViolationException("This is not the PC that was asked for.")
        }
        return PairingResult(expectedServerId, key)
    }

    private fun ControlChannel.pairing(phone: PhoneInfo): PairingMessage =
        expect(phone)?.takeIf { it.hasPairing() }?.pairing
            ?: throw ProtocolViolationException("The PC closed the pairing connection.")

    private fun ControlChannel.sendPairing(message: PairingMessage.Builder) =
        send(Envelope.newBuilder().setPairing(message).build())
}
