package com.polydock.protocol

import com.google.protobuf.ByteString
import com.polydock.protocol.v1.ClipboardText
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.FileAnswer
import com.polydock.protocol.v1.FileCancel
import com.polydock.protocol.v1.FileComplete
import com.polydock.protocol.v1.FileOffer
import com.polydock.protocol.v1.SyncMessage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncVectorTest {
    private val sync = Vectors.sync

    private fun utf8(key: String) = String(sync.bytes(key), Charsets.UTF_8)

    private fun check(key: String, build: SyncMessage.Builder.() -> Unit) {
        val envelope = Envelope.newBuilder().setSync(SyncMessage.newBuilder().apply(build)).build()
        assertArrayEquals(key, sync.bytes(key), envelope.toByteArray())
    }

    @Test
    fun controlMessagesMatchTheGoldenBytes() {
        val text = utf8("clipboard.text")
        val id = sync.number("file.transferId")
        val data = sync.bytes("file.data")
        check("clipboard.envelope") {
            setClipboard(
                ClipboardText.newBuilder().setText(text).setSequence(sync.number("clipboard.sequence"))
                    .setSha256(ByteString.copyFrom(ClipboardGuard.hash(text))),
            )
        }
        check("offer.envelope") {
            setOffer(
                FileOffer.newBuilder().setTransferId(id).setName(sync.text("file.name")).setSize(data.size.toLong())
                    .setMimeType(sync.text("file.mimeType"))
                    .setSha256(ByteString.copyFrom(MessageDigest.getInstance("SHA-256").digest(data))),
            )
        }
        check("answer.envelope") { setAnswer(FileAnswer.newBuilder().setTransferId(id).setAccept(true)) }
        check("complete.envelope") { setComplete(FileComplete.newBuilder().setTransferId(id).setOk(true)) }
        check("cancel.envelope") { setCancel(FileCancel.newBuilder().setTransferId(id).setReason("user")) }
    }

    @Test
    fun bulkFramingMatchesTheGoldenBytes() {
        assertArrayEquals(
            sync.bytes("bulk.uploadHeader"),
            BulkFraming.header(BulkFraming.UPLOAD, sync.number("file.transferId")),
        )
        assertArrayEquals(
            sync.bytes("bulk.downloadHeader"),
            BulkFraming.header(BulkFraming.DOWNLOAD, sync.number("bulk.downloadId")),
        )
        val data = sync.bytes("file.data")
        val wire = ByteArrayOutputStream()
        BulkFraming.send(wire, ByteArrayInputStream(data), data.size.toLong()) {}
        assertArrayEquals(sync.bytes("bulk.body"), wire.toByteArray())

        val saved = ByteArrayOutputStream()
        val hash = BulkFraming.receive(ByteArrayInputStream(wire.toByteArray()), saved, data.size.toLong()) {}
        assertArrayEquals(data, saved.toByteArray())
        assertArrayEquals(sync.bytes("file.sha256"), hash)
    }

    @Test
    fun bulkRejectsASizeThatDiffersFromTheOffer() {
        for (difference in listOf(-1, 1)) {
            val size = (sync.bytes("file.data").size + difference).toLong()
            assertThrows(IOException::class.java) {
                BulkFraming.receive(ByteArrayInputStream(sync.bytes("bulk.body")), ByteArrayOutputStream(), size) {}
            }
        }
    }

    @Test
    fun fileNamesAreSanitisedLikeWindows() {
        for (i in 0 until sync.number("name.count").toInt()) {
            assertEquals(utf8("name.$i.out"), FileNames.sanitize(utf8("name.$i.in")))
        }
        assertEquals("a".repeat(145) + ".jpeg", FileNames.sanitize("a".repeat(200) + ".jpeg"))
    }

    @Test
    fun guardIgnoresLineEndings() {
        val guard = ClipboardGuard()
        assertArrayEquals(sync.bytes("clipboard.sha256"), ClipboardGuard.hash(utf8("clipboard.text")))
        assertTrue(guard.changed(utf8("clipboard.text")))
        assertFalse(guard.changed(utf8("clipboard.crlfText")))
        assertTrue(guard.changed("something else"))
    }
}
