package com.polydock.protocol

import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts outgoing datagrams for one direction of one session. It owns the sequence
 * numbers, so create exactly one per key and keep it for the whole session: a second
 * instance would restart at zero and reuse GCM nonces. Thread safe.
 */
class DatagramSealer internal constructor(
    key: ByteArray,
    private val protocolVersion: Int,
    private val sessionId: Long,
    private val firstSequence: Long,
) {
    constructor(key: ByteArray, protocolVersion: Int, sessionId: Long) : this(key, protocolVersion, sessionId, 0L)

    private val keySpec = SecretKeySpec(key, "AES")
    private val cipher = Cipher.getInstance(DatagramCrypto.TRANSFORMATION)
    private val header = DatagramHeader()
    private val next = HashMap<Int, LongArray>()

    /** Writes one datagram into [destination] and returns its length. */
    @Synchronized
    fun seal(
        streamType: StreamType,
        streamId: Int,
        flags: Int,
        timestampMicros: Long,
        payload: ByteArray,
        payloadOffset: Int,
        payloadLength: Int,
        destination: ByteArray,
        fragmentIndex: Int = 0,
        fragmentCount: Int = 1,
    ): Int {
        require(payloadLength in 0..DatagramHeader.MAX_PAYLOAD_SIZE) { "Payload too large: $payloadLength" }
        require(payloadOffset >= 0 && payloadOffset <= payload.size - payloadLength) { "Payload range" }
        require(destination.size >= DatagramHeader.SIZE + payloadLength + DatagramHeader.TAG_SIZE) {
            "Destination is too small."
        }
        require(streamId in 0..255) { "Stream id: $streamId" }
        require(flags and DatagramFlags.KNOWN.inv() == 0) { "Unknown flags: $flags" }
        require(fragmentCount in 1..0xFFFF && fragmentIndex in 0 until fragmentCount) { "Fragment numbers" }

        // Held in a LongArray so that counting up boxes nothing.
        val counter = next.getOrPut((streamType.id shl 8) or streamId) { longArrayOf(firstSequence) }
        val sequence = counter[0]
        check(sequence < SEQUENCE_LIMIT) { "Sequence numbers are used up. Open a new session." }
        counter[0] = sequence + 1

        header.protocolVersion = protocolVersion
        header.streamType = streamType
        header.flags = flags
        header.streamId = streamId
        header.payloadLength = payloadLength
        header.sessionId = sessionId
        header.sequence = sequence
        header.timestampMicros = timestampMicros
        header.fragmentIndex = fragmentIndex
        header.fragmentCount = fragmentCount
        return DatagramCrypto.seal(cipher, keySpec, header, payload, payloadOffset, destination)
    }

    companion object {
        /** PROTOCOL.md: open a new session before any sequence reaches this. */
        const val SEQUENCE_LIMIT = 0xFFFF0000L
    }
}
