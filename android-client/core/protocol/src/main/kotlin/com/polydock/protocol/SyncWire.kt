package com.polydock.protocol

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * File framing on a BULK connection (PROTOCOL.md section 10): a 16-byte header from the
 * phone, then chunks of u32 length plus bytes, ended by a zero length.
 */
object BulkFraming {
    const val HEADER_SIZE = 16
    const val MAX_CHUNK = 64 * 1024
    const val UPLOAD = 1
    const val DOWNLOAD = 2
    private const val MAGIC = 0x50444246 // "PDBF"

    fun header(direction: Int, transferId: Long): ByteArray =
        ByteBuffer.allocate(HEADER_SIZE).putInt(MAGIC).put(direction.toByte()).put(ByteArray(3))
            .putLong(transferId).array()

    /** Sends exactly [size] bytes of [source], then the end marker. */
    fun send(output: OutputStream, source: InputStream, size: Long, progress: (Long) -> Unit) {
        val buffer = ByteArray(4 + MAX_CHUNK)
        val length = ByteBuffer.wrap(buffer)
        var sent = 0L
        while (sent < size) {
            val read = source.read(buffer, 4, minOf(MAX_CHUNK.toLong(), size - sent).toInt())
            if (read < 0) throw IOException("The file became shorter.")
            if (read == 0) continue
            length.putInt(0, read)
            output.write(buffer, 0, 4 + read)
            sent += read
            progress(sent)
        }
        length.putInt(0, 0)
        output.write(buffer, 0, 4)
        output.flush()
    }

    /** Writes the chunks to [target] and returns their SHA-256. */
    fun receive(input: InputStream, target: OutputStream, size: Long, progress: (Long) -> Unit): ByteArray {
        val data = DataInputStream(input)
        val buffer = ByteArray(MAX_CHUNK)
        val digest = MessageDigest.getInstance("SHA-256")
        var received = 0L
        while (true) {
            val length = data.readInt()
            if (length == 0) break
            if (length < 0 || length > MAX_CHUNK || received + length > size) throw IOException("Bad chunk length.")
            data.readFully(buffer, 0, length)
            digest.update(buffer, 0, length)
            target.write(buffer, 0, length)
            received += length
            progress(received)
        }
        if (received != size) throw IOException("The file is incomplete.")
        return digest.digest()
    }
}

/** Turns a name from the other side into a safe file name (PROTOCOL.md section 10). */
object FileNames {
    const val MAX_LENGTH = 150

    private val RESERVED = setOf("CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$") +
        listOf("COM", "LPT").flatMap { port -> "0123456789¹²³".map { "$port$it" } }

    fun sanitize(name: String): String {
        val text = name.substring(maxOf(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1)
        val clean = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            var point = text.codePointAt(index)
            index += Character.charCount(point)
            val type = Character.getType(point)
            if (type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()) continue
            if (type == Character.SURROGATE.toInt()) point = 0xFFFD
            if (point < 128 && point.toChar() in "<>:\"|?*") clean.append('_') else clean.appendCodePoint(point)
        }

        var result = clean.toString().trimStart(' ').trimEnd('.', ' ')
        if (result.isEmpty()) return "file"
        if (result.substringBefore('.').trimEnd(' ').uppercase() in RESERVED) result = "_$result"
        if (result.length <= MAX_LENGTH) return result

        val dot = result.lastIndexOf('.')
        val extension = if (dot > 0 && result.length - dot <= 20) result.substring(dot) else ""
        var keep = MAX_LENGTH - extension.length
        if (result[keep - 1].isHighSurrogate()) keep--
        var head = result.substring(0, keep)
        if (extension.isEmpty()) head = head.trimEnd('.', ' ')
        return head + extension
    }
}

/**
 * Stops one clipboard item bouncing between the two devices: it remembers what was last
 * synced in either direction. Line endings do not count as a difference. Thread safe.
 */
class ClipboardGuard {
    private var last = ByteArray(0)

    /** True, once, when the text differs from the last item seen. */
    @Synchronized
    fun changed(text: String): Boolean {
        val hash = hash(text.replace("\r\n", "\n"))
        if (hash.contentEquals(last)) return false
        last = hash
        return true
    }

    companion object {
        const val MAX_BYTES = 256 * 1024

        fun hash(text: String): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
    }
}
