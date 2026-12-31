package com.polydock.protocol

/** Stream type IDs from PROTOCOL.md section 6. */
enum class StreamType(val id: Int) {
    MIC_AUDIO(0x01),
    SPEAKER_AUDIO(0x02),
    WEBCAM_VIDEO(0x03),
    DISPLAY_VIDEO(0x04),
    CONTROLLER_STATE(0x05),
    POINTER_MOTION(0x06),
    STYLUS(0x07),
    TOUCH(0x08),
    LASER_POINTER(0x09),
    /** Echo used by the internal diagnostic module. */
    DIAGNOSTIC(0x7E),
    KEEPALIVE(0x7F),
    ;

    companion object {
        // A lookup table, so parsing a packet allocates nothing.
        private val byId = arrayOfNulls<StreamType>(128).also { table -> entries.forEach { table[it.id] = it } }

        fun fromId(id: Int): StreamType? = byId.getOrNull(id)
    }
}

object DatagramFlags {
    const val KEYFRAME = 0x01
    const val CODEC_CONFIG = 0x02
    const val DISCONTINUITY = 0x04
    internal const val KNOWN = KEYFRAME or CODEC_CONFIG or DISCONTINUITY
}

/**
 * The 28-byte big-endian datagram header. It is also the AES-GCM associated data.
 * Mutable so that real-time loops can reuse one instance.
 */
class DatagramHeader {
    var protocolVersion = 0
    var streamType = StreamType.KEEPALIVE
    var flags = 0
    var streamId = 0
    var payloadLength = 0
    var sessionId = 0L
    var sequence = 0L
    var timestampMicros = 0L
    var fragmentIndex = 0
    var fragmentCount = 1

    fun write(destination: ByteArray) {
        destination.put(0, MAGIC.toLong(), 2)
        destination.put(2, protocolVersion.toLong(), 1)
        destination.put(3, streamType.id.toLong(), 1)
        destination.put(4, flags.toLong(), 1)
        destination.put(5, streamId.toLong(), 1)
        destination.put(6, payloadLength.toLong(), 2)
        destination.put(8, sessionId, 4)
        destination.put(12, sequence, 4)
        destination.put(16, timestampMicros, 8)
        destination.put(24, fragmentIndex.toLong(), 2)
        destination.put(26, fragmentCount.toLong(), 2)
    }

    /**
     * Checks the layout of a whole datagram of [length] bytes. This does not authenticate it:
     * use [DatagramOpener] for anything received from the network.
     * On false the fields are unchanged.
     */
    fun read(datagram: ByteArray, length: Int): Boolean {
        if (length !in (SIZE + TAG_SIZE)..MAX_DATAGRAM_SIZE || length > datagram.size) return false
        if (datagram.get(0, 2).toInt() != MAGIC) return false

        val type = StreamType.fromId(datagram.get(3, 1).toInt()) ?: return false
        val newFlags = datagram.get(4, 1).toInt()
        val newPayloadLength = datagram.get(6, 2).toInt()
        val index = datagram.get(24, 2).toInt()
        val count = datagram.get(26, 2).toInt()
        if (newFlags and DatagramFlags.KNOWN.inv() != 0) return false
        if (newPayloadLength != length - SIZE - TAG_SIZE) return false
        if (index >= count) return false

        protocolVersion = datagram.get(2, 1).toInt()
        streamType = type
        flags = newFlags
        streamId = datagram.get(5, 1).toInt()
        payloadLength = newPayloadLength
        sessionId = datagram.get(8, 4)
        sequence = datagram.get(12, 4)
        timestampMicros = datagram.get(16, 8)
        fragmentIndex = index
        fragmentCount = count
        return true
    }

    companion object {
        const val MAGIC = 0x5044
        const val SIZE = 28
        const val TAG_SIZE = 16
        const val MAX_DATAGRAM_SIZE = 1200
        const val MAX_PAYLOAD_SIZE = MAX_DATAGRAM_SIZE - SIZE - TAG_SIZE
    }
}

/** Writes the low [count] bytes of [value], most significant first. */
internal fun ByteArray.put(offset: Int, value: Long, count: Int) {
    for (i in 0 until count) this[offset + i] = (value ushr (8 * (count - 1 - i))).toByte()
}

/** Reads [count] bytes as an unsigned big-endian number. */
internal fun ByteArray.get(offset: Int, count: Int): Long {
    var value = 0L
    for (i in 0 until count) value = (value shl 8) or (this[offset + i].toLong() and 0xFF)
    return value
}
