package com.polydock.transport

import com.google.protobuf.ByteString
import com.polydock.protocol.PairingCrypto
import com.polydock.protocol.v1.JPakeConfirm
import com.polydock.protocol.v1.JPakeRound1
import com.polydock.protocol.v1.JPakeRound2
import com.polydock.protocol.v1.SchnorrProof
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import org.bouncycastle.crypto.agreement.jpake.JPAKEParticipant
import org.bouncycastle.crypto.agreement.jpake.JPAKEPrimeOrderGroups
import org.bouncycastle.crypto.agreement.jpake.JPAKERound1Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound2Payload
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.util.BigIntegers

/**
 * One side of a PIN pairing: J-PAKE (RFC 8236, NIST 3072-bit group, SHA-256) plus key
 * confirmation bound to the TLS certificate. The phone uses [phone]; [pc] exists so
 * tests can act as the PC. Call the methods in order, once each.
 */
class JPakeExchange private constructor(private val isPhone: Boolean, private val ownId: String, pin: String) {
    private val participant = JPAKEParticipant(
        ownId, pin.toCharArray(), JPAKEPrimeOrderGroups.NIST_3072, SHA256Digest.newInstance(), SecureRandom(),
    )
    private var peerId: String? = null
    private var confirmationKey: ByteArray? = null

    private val phoneId get() = if (isPhone) ownId else checkNotNull(peerId)
    private val pcId get() = if (isPhone) checkNotNull(peerId) else ownId

    /** The PC's ID. The phone learns it from the PC's first round. */
    val serverId: String get() = pcId.removePrefix(PairingCrypto.PC_ID_PREFIX)

    fun createRound1(): JPakeRound1 {
        val payload = participant.createRound1PayloadToSend()
        return JPakeRound1.newBuilder()
            .setParticipantId(payload.participantId)
            .setGx1(encode(payload.gx1))
            .setGx2(encode(payload.gx2))
            .setProofX1(encodeProof(payload.knowledgeProofForX1))
            .setProofX2(encodeProof(payload.knowledgeProofForX2))
            .build()
    }

    fun receiveRound1(message: JPakeRound1) = guard {
        val prefix = if (isPhone) PairingCrypto.PC_ID_PREFIX else PairingCrypto.PHONE_ID_PREFIX
        val id = message.participantId
        if (!id.startsWith(prefix) || id.length !in prefix.length + 1..prefix.length + 64) {
            throw ProtocolViolationException("Unexpected J-PAKE participant.")
        }
        participant.validateRound1PayloadReceived(
            JPAKERound1Payload(
                id, decode(message.gx1), decode(message.gx2),
                decodeProof(message.proofX1), decodeProof(message.proofX2),
            ),
        )
        peerId = id
    }

    fun createRound2(): JPakeRound2 {
        val payload = participant.createRound2PayloadToSend()
        return JPakeRound2.newBuilder()
            .setParticipantId(payload.participantId)
            .setA(encode(payload.a))
            .setProof(encodeProof(payload.knowledgeProofForX2s))
            .build()
    }

    fun receiveRound2(message: JPakeRound2) = guard {
        requirePeer(message.participantId)
        participant.validateRound2PayloadReceived(
            JPAKERound2Payload(message.participantId, decode(message.a), decodeProof(message.proof)),
        )
        val keyingMaterial = participant.calculateKeyingMaterial()
        confirmationKey = PairingCrypto.confirmationKey(BigIntegers.asUnsignedByteArray(keyingMaterial))
    }

    fun createConfirm(clientNonce: ByteArray, serverNonce: ByteArray, fingerprint: ByteArray): JPakeConfirm =
        JPakeConfirm.newBuilder()
            .setParticipantId(ownId)
            .setMacTag(ByteString.copyFrom(mac(isPhone, clientNonce, serverNonce, fingerprint)))
            .build()

    /** False means a wrong PIN, or someone between the two sides. */
    fun verifyConfirm(
        message: JPakeConfirm,
        clientNonce: ByteArray,
        serverNonce: ByteArray,
        fingerprint: ByteArray,
    ): Boolean = message.participantId == peerId &&
        MessageDigest.isEqual(message.macTag.toByteArray(), mac(!isPhone, clientNonce, serverNonce, fingerprint))

    private fun mac(fromPhone: Boolean, clientNonce: ByteArray, serverNonce: ByteArray, fingerprint: ByteArray) =
        PairingCrypto.confirmationMac(
            checkNotNull(confirmationKey) { "Round 2 is not complete." },
            if (fromPhone) PairingCrypto.PHONE_ROLE else PairingCrypto.PC_ROLE,
            phoneId,
            pcId,
            clientNonce,
            serverNonce,
            fingerprint,
        )

    private fun requirePeer(participantId: String) {
        if (participantId != peerId) throw ProtocolViolationException("Unexpected J-PAKE participant.")
    }

    // BouncyCastle reports bad input with several unrelated exception types.
    private inline fun guard(action: () -> Unit) {
        try {
            action()
        } catch (failure: ProtocolViolationException) {
            throw failure
        } catch (failure: Exception) {
            throw ProtocolViolationException("Invalid J-PAKE message.", failure)
        }
    }

    // Integers travel unsigned big-endian.
    private fun encode(value: BigInteger) = ByteString.copyFrom(BigIntegers.asUnsignedByteArray(value))

    private fun decode(bytes: ByteString): BigInteger {
        if (bytes.size() !in 1..384) throw ProtocolViolationException("Impossible integer length.")
        return BigInteger(1, bytes.toByteArray())
    }

    private fun encodeProof(proof: Array<BigInteger>) =
        SchnorrProof.newBuilder().setV(encode(proof[0])).setR(encode(proof[1])).build()

    private fun decodeProof(proof: SchnorrProof) = arrayOf(decode(proof.v), decode(proof.r))

    companion object {
        fun phone(deviceId: String, pin: String) =
            JPakeExchange(true, PairingCrypto.phoneParticipantId(deviceId), pin)

        fun pc(serverId: String, pin: String) =
            JPakeExchange(false, PairingCrypto.pcParticipantId(serverId), pin)
    }
}
