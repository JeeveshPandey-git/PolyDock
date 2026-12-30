package com.polydock.protocol

/**
 * The PolyDock-specific parts of pairing (PROTOCOL.md section 3). J-PAKE itself comes
 * from BouncyCastle; these bind it, and the QR proof, to the TLS certificate.
 */
object PairingCrypto {
    const val QR_SECRET_SIZE = 16
    const val PHONE_ROLE = "phone"
    const val PC_ROLE = "pc"
    const val PHONE_ID_PREFIX = "polydock-phone:"
    const val PC_ID_PREFIX = "polydock-pc:"

    fun phoneParticipantId(deviceId: String) = PHONE_ID_PREFIX + deviceId

    fun pcParticipantId(serverId: String) = PC_ID_PREFIX + serverId

    fun qrProof(
        qrSecret: ByteArray,
        deviceId: String,
        clientNonce: ByteArray,
        serverNonce: ByteArray,
        certificateFingerprint: ByteArray,
    ): ByteArray = LengthPrefixed.hmacSha256(
        qrSecret,
        utf8("polydock pair qr"),
        utf8(deviceId),
        clientNonce,
        serverNonce,
        certificateFingerprint,
    )

    /** [keyingMaterial] is the J-PAKE result as an unsigned big-endian integer. */
    fun confirmationKey(keyingMaterial: ByteArray): ByteArray =
        LengthPrefixed.sha256(utf8("polydock pair jpake key"), keyingMaterial)

    /** [certificateFingerprint] is the one this side saw: a relay makes them differ. */
    fun confirmationMac(
        confirmationKey: ByteArray,
        senderRole: String,
        phoneParticipantId: String,
        pcParticipantId: String,
        clientNonce: ByteArray,
        serverNonce: ByteArray,
        certificateFingerprint: ByteArray,
    ): ByteArray = LengthPrefixed.hmacSha256(
        confirmationKey,
        utf8(senderRole),
        utf8(phoneParticipantId),
        utf8(pcParticipantId),
        clientNonce,
        serverNonce,
        certificateFingerprint,
    )

    private fun utf8(text: String) = text.toByteArray(Charsets.UTF_8)
}
