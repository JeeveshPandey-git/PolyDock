package com.polydock.protocol

import com.polydock.protocol.v1.ConnectionRole
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Session authentication (PROTOCOL.md section 4). */
object SessionAuth {
    const val NONCE_SIZE = 32
    const val KEY_SIZE = 32
    const val FINGERPRINT_SIZE = 32

    fun transcript(
        role: ConnectionRole,
        deviceId: String,
        clientNonce: ByteArray,
        serverNonce: ByteArray,
        clientProtocolVersion: Int,
        serverProtocolVersion: Int,
        certificateFingerprint: ByteArray,
    ): ByteArray = LengthPrefixed.sha256(
        LengthPrefixed.uint32(role.number),
        deviceId.toByteArray(Charsets.UTF_8),
        clientNonce,
        serverNonce,
        LengthPrefixed.uint32(clientProtocolVersion),
        LengthPrefixed.uint32(serverProtocolVersion),
        certificateFingerprint,
    )

    fun clientMac(pairingKey: ByteArray, transcript: ByteArray): ByteArray = mac(pairingKey, "client", transcript)

    fun serverMac(pairingKey: ByteArray, transcript: ByteArray): ByteArray = mac(pairingKey, "server", transcript)

    private fun mac(key: ByteArray, label: String, transcript: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            update(label.toByteArray(Charsets.US_ASCII))
            doFinal(transcript)
        }
}
