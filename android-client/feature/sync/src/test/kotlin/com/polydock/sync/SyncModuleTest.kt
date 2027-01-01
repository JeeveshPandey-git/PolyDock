package com.polydock.sync

import com.google.protobuf.ByteString
import com.polydock.module.BulkConnection
import com.polydock.module.ModuleSession
import com.polydock.protocol.BulkFraming
import com.polydock.protocol.ClipboardGuard
import com.polydock.protocol.StreamType
import com.polydock.protocol.v1.ClipboardText
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.FileCancel
import com.polydock.protocol.v1.FileOffer
import com.polydock.protocol.v1.SyncMessage
import com.polydock.protocol.v1.SyncState as PcState
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SyncModuleTest {
    private class FakeSession : ModuleSession {
        val sent = CopyOnWriteArrayList<SyncMessage>()
        var bulk: () -> BulkConnection = { error("no bulk") }
        override val sessionId = 1L
        override val isOpen = true

        override fun send(message: Envelope) {
            sent.add(message.sync)
        }

        override fun sendDatagram(
            streamType: StreamType, streamId: Int, flags: Int, payload: ByteArray, offset: Int, length: Int,
        ) = Unit

        override fun openBulk() = bulk()
    }

    private class FakeFile : IncomingFile {
        override val output = ByteArrayOutputStream()

        @Volatile var committed = false

        @Volatile var discarded = false

        override fun commit() {
            committed = true
        }

        override fun discard() {
            discarded = true
        }
    }

    private val session = FakeSession()
    private val writes = CopyOnWriteArrayList<String>()
    private val file = FakeFile()
    private val module = SyncModule({ writes.add(it) }, { _, _ -> file })

    @Before
    fun start() {
        module.start(session)
        receive {
            setState(PcState.newBuilder().setClipboardEnabled(true).setFilesEnabled(true))
        }
    }

    private fun receive(build: SyncMessage.Builder.() -> Unit) = module.onControl(
        session,
        Envelope.newBuilder().setSync(SyncMessage.newBuilder().apply(build)).build(),
    )

    private fun pcCopies(text: String, sequence: Long) = receive {
        setClipboard(
            ClipboardText.newBuilder().setText(text).setSequence(sequence)
                .setSha256(ByteString.copyFrom(ClipboardGuard.hash(text))),
        )
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out." }
            Thread.sleep(10)
        }
    }

    private fun sent(case: SyncMessage.EventCase) = session.sent.filter { it.eventCase == case }

    @Test
    fun textFromThePcIsWrittenOnceAndNeverSentBack() {
        pcCopies("from pc", 1)
        pcCopies("from pc", 1)
        await { writes.isNotEmpty() }

        // The phone's own clipboard listener now reports the text that was just written.
        module.onLocalClipboard("from pc")
        module.onLocalClipboard("new on phone")
        await { sent(SyncMessage.EventCase.CLIPBOARD).isNotEmpty() }

        assertEquals(listOf("from pc"), writes)
        assertEquals(listOf("new on phone"), sent(SyncMessage.EventCase.CLIPBOARD).map { it.clipboard.text })
    }

    private fun offer(data: ByteArray, hash: ByteArray = MessageDigest.getInstance("SHA-256").digest(data)) = receive {
        setOffer(
            FileOffer.newBuilder().setTransferId(8).setName("../a.bin").setSize(data.size.toLong())
                .setSha256(ByteString.copyFrom(hash)),
        )
    }

    private fun serve(input: InputStream) {
        session.bulk = { BulkConnection(input, ByteArrayOutputStream()) { input.close() } }
    }

    private fun framed(data: ByteArray) = ByteArrayOutputStream().also {
        BulkFraming.send(it, ByteArrayInputStream(data), data.size.toLong()) {}
    }.toByteArray()

    @Test
    fun aDownloadIsVerifiedAndCommitted() {
        val data = ByteArray(200_000) { it.toByte() }
        serve(ByteArrayInputStream(framed(data)))
        offer(data)
        assertEquals("a.bin", module.state.transfers.single().name)

        module.accept(8)
        await { sent(SyncMessage.EventCase.COMPLETE).isNotEmpty() }

        assertTrue(file.committed)
        assertArrayEquals(data, file.output.toByteArray())
        assertTrue(sent(SyncMessage.EventCase.COMPLETE).single().complete.ok)
    }

    @Test
    fun aDamagedDownloadIsDiscarded() {
        val data = ByteArray(1_000)
        serve(ByteArrayInputStream(framed(data)))
        offer(data, ByteArray(32))

        module.accept(8)
        await { file.discarded }

        assertTrue(!file.committed)
        assertEquals(TransferState.FAILED, module.state.transfers.single().state)
    }

    /** Delivers some bytes, then blocks like a stalled socket until it is closed. */
    private class StalledStream(data: ByteArray) : InputStream() {
        private val bytes = ByteArrayInputStream(data)
        private val closed = CountDownLatch(1)

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            val read = bytes.read(target, offset, length)
            if (read >= 0) return read
            closed.await()
            throw IOException("Closed.")
        }

        override fun close() = closed.countDown()
    }

    private fun stalledDownload() {
        val data = ByteArray(100_000)
        serve(StalledStream(framed(data).copyOf(70_000)))
        offer(data)
        module.accept(8)
        await { module.state.transfers.single().done > 0 }
    }

    @Test
    fun cancellingDiscardsThePartFile() {
        stalledDownload()

        module.cancel(8)
        await { file.discarded }

        assertEquals(TransferState.CANCELLED, module.state.transfers.single().state)
        assertTrue(!file.committed)
    }

    @Test
    fun cancellingFromThePcDiscardsThePartFile() {
        stalledDownload()

        receive { setCancel(FileCancel.newBuilder().setTransferId(8)) }
        await { file.discarded }

        assertTrue(!file.committed)
    }

    @Test
    fun disconnectingDiscardsThePartFile() {
        stalledDownload()

        module.stop(session)
        await { file.discarded }

        assertEquals(TransferState.FAILED, module.state.transfers.single().state)
    }

    @Test
    fun anUploadOffersTheHashAndStreamsTheBytes() {
        val data = ByteArray(70_000) { 7 }
        val wire = ByteArrayOutputStream()
        session.bulk = { BulkConnection(ByteArrayInputStream(ByteArray(0)), wire) {} }

        module.sendFiles(listOf(OutgoingFile("b.bin", "application/octet-stream") { ByteArrayInputStream(data) }))
        await { sent(SyncMessage.EventCase.OFFER).isNotEmpty() }
        val offer = sent(SyncMessage.EventCase.OFFER).single().offer
        assertEquals(1L, offer.transferId and 1)
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(data), offer.sha256.toByteArray())

        receive {
            setAnswer(com.polydock.protocol.v1.FileAnswer.newBuilder().setTransferId(offer.transferId).setAccept(true))
        }
        await { wire.size() == BulkFraming.HEADER_SIZE + framed(data).size }
        assertArrayEquals(framed(data), wire.toByteArray().copyOfRange(BulkFraming.HEADER_SIZE, wire.size()))
    }
}
