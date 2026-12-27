package com.polydock.protocol

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class DatagramKeyPair(val clientToServer: ByteArray, val serverToClient: ByteArray)

object DatagramKeys {
    const val SECRET_SIZE = 32
    const val KEY_SIZE = 32

    /** One AES-256 key per direction: HKDF-SHA256(udp_secret, salt = session_id). */
    fun derive(udpSecret: ByteArray, sessionId: Long): DatagramKeyPair {
        require(udpSecret.size == SECRET_SIZE) { "The UDP secret must be $SECRET_SIZE bytes." }
        val salt = ByteArray(4).also { it.put(0, sessionId, 4) }
        // HKDF extract (RFC 5869).
        val pseudoRandomKey = hmac(salt, udpSecret)
        return DatagramKeyPair(
            expand(pseudoRandomKey, "polydock udp c2s"),
            expand(pseudoRandomKey, "polydock udp s2c"),
        )
    }

    // HKDF expand; one block is exactly KEY_SIZE bytes.
    private fun expand(pseudoRandomKey: ByteArray, info: String) =
        hmac(pseudoRandomKey, info.toByteArray(Charsets.US_ASCII) + 1.toByte())

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }
}
