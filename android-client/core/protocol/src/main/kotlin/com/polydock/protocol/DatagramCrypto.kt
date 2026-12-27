package com.polydock.protocol

import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The raw AEAD layout. Internal because the caller picks the sequence number:
 * production code goes through [DatagramSealer], which never reuses one.
 */
internal object DatagramCrypto {
    const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val NONCE_SIZE = 12

    /** stream type (1) || stream id (1) || 0 x 6 || sequence (4). */
    fun nonce(header: DatagramHeader): GCMParameterSpec {
        val nonce = ByteArray(NONCE_SIZE)
        nonce[0] = header.streamType.id.toByte()
        nonce[1] = header.streamId.toByte()
        nonce.put(8, header.sequence, 4)
        return GCMParameterSpec(DatagramHeader.TAG_SIZE * 8, nonce)
    }

    fun seal(
        cipher: Cipher,
        key: SecretKeySpec,
        header: DatagramHeader,
        payload: ByteArray,
        payloadOffset: Int,
        destination: ByteArray,
    ): Int {
        header.write(destination)
        cipher.init(Cipher.ENCRYPT_MODE, key, nonce(header))
        cipher.updateAAD(destination, 0, DatagramHeader.SIZE)
        val written = cipher.doFinal(payload, payloadOffset, header.payloadLength, destination, DatagramHeader.SIZE)
        return DatagramHeader.SIZE + written
    }
}
