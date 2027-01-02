package com.polydock.protocol

import java.io.File
import java.util.Properties

/** Reads the golden vectors in protocol/testvectors, shared with the Windows tests. */
internal class Vectors private constructor(fileName: String) {
    private val values = Properties().apply {
        val directory = checkNotNull(System.getProperty("polydock.testvectors")) { "polydock.testvectors is not set" }
        File(directory, fileName).inputStream().use { load(it) }
    }

    fun text(key: String): String = checkNotNull(values.getProperty(key)) { "Missing vector $key" }

    fun bytes(key: String): ByteArray =
        text(key).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    fun number(key: String): Long = text(key).toLong()

    fun header(name: String) = DatagramHeader().also {
        it.protocolVersion = number("protocolVersion").toInt()
        it.streamType = checkNotNull(StreamType.fromId(number("$name.streamType").toInt()))
        it.flags = number("$name.flags").toInt()
        it.streamId = number("$name.streamId").toInt()
        it.payloadLength = bytes("$name.payload").size
        it.sessionId = number("sessionId")
        it.sequence = number("$name.sequence")
        it.timestampMicros = number("$name.timestampUs")
        it.fragmentIndex = number("$name.fragmentIndex").toInt()
        it.fragmentCount = number("$name.fragmentCount").toInt()
    }

    companion object {
        val datagram by lazy { Vectors("datagram-v1.properties") }
        val control by lazy { Vectors("control-v1.properties") }
        val auth by lazy { Vectors("auth-v1.properties") }
        val input by lazy { Vectors("input-v1.properties") }
        val sync by lazy { Vectors("sync-v1.properties") }
        val gamepad by lazy { Vectors("gamepad-v1.properties") }
        val names = listOf("pointer", "video", "keepalive")
    }
}

internal fun DatagramHeader.fields(): List<Any> = listOf(
    protocolVersion, streamType, flags, streamId, payloadLength,
    sessionId, sequence, timestampMicros, fragmentIndex, fragmentCount,
)
