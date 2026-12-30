package com.polydock.protocol

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The canonical encoding for everything PolyDock hashes or MACs: each field is a
 * u32 big-endian length followed by the bytes (PROTOCOL.md section 3.3).
 */
internal object LengthPrefixed {
    fun sha256(vararg fields: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (field in fields) {
            digest.update(uint32(field.size))
            digest.update(field)
        }
        return digest.digest()
    }

    fun hmacSha256(key: ByteArray, vararg fields: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        for (field in fields) {
            mac.update(uint32(field.size))
            mac.update(field)
        }
        return mac.doFinal()
    }

    fun uint32(value: Int): ByteArray = ByteArray(4).also { it.put(0, value.toLong(), 4) }
}
