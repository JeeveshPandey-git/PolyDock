package com.polydock.protocol

import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticates and decrypts incoming datagrams for one direction of one session.
 * Not thread safe: use it from the single receive loop.
 */
class DatagramOpener(key: ByteArray, private val protocolVersion: Int, private val sessionId: Long) {
    private val keySpec = SecretKeySpec(key, "AES")
    private val cipher = Cipher.getInstance(DatagramCrypto.TRANSFORMATION)
    private val windows = HashMap<Int, ReplayWindow>()

    /**
     * Returns false for anything that must be dropped silently: malformed, wrong session
     * or version, failed authentication, or replayed.
     * [plaintext] must hold [DatagramHeader.MAX_DATAGRAM_SIZE] bytes, because some
     * providers want room for more than the payload while decrypting.
     */
    fun open(datagram: ByteArray, length: Int, plaintext: ByteArray, header: DatagramHeader): Boolean {
        require(plaintext.size >= DatagramHeader.MAX_DATAGRAM_SIZE) { "Plaintext buffer is too small." }
        if (!header.read(datagram, length)) return false
        if (header.protocolVersion != protocolVersion || header.sessionId != sessionId) return false

        try {
            cipher.init(Cipher.DECRYPT_MODE, keySpec, DatagramCrypto.nonce(header))
            cipher.updateAAD(datagram, 0, DatagramHeader.SIZE)
            cipher.doFinal(datagram, DatagramHeader.SIZE, length - DatagramHeader.SIZE, plaintext, 0)
        } catch (_: GeneralSecurityException) {
            return false
        }

        // The window is touched only after the tag verifies, so forgeries cannot move it.
        val window = windows.getOrPut((header.streamType.id shl 8) or header.streamId) { ReplayWindow() }
        if (window.tryAccept(header.sequence)) return true

        plaintext.fill(0, 0, header.payloadLength)
        return false
    }
}
