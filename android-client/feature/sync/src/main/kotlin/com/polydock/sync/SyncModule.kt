package com.polydock.sync

import com.google.protobuf.ByteString
import com.polydock.module.BulkConnection
import com.polydock.module.FeatureAvailability
import com.polydock.module.IFeatureModule
import com.polydock.module.ModuleContext
import com.polydock.module.ModuleSession
import com.polydock.protocol.BulkFraming
import com.polydock.protocol.ClipboardGuard
import com.polydock.protocol.DatagramHeader
import com.polydock.protocol.FileNames
import com.polydock.protocol.StreamType
import com.polydock.protocol.v1.ClipboardText
import com.polydock.protocol.v1.Envelope
import com.polydock.protocol.v1.FileAnswer
import com.polydock.protocol.v1.FileCancel
import com.polydock.protocol.v1.FileComplete
import com.polydock.protocol.v1.FileOffer
import com.polydock.protocol.v1.FileProgress
import com.polydock.protocol.v1.SyncMessage
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Writing only: Android lets just the focused app read, so the app passes text in. */
fun interface PhoneClipboard {
    fun write(text: String)
}

/** A file being received. Nothing is visible to other apps until [commit]. */
interface IncomingFile {
    val output: OutputStream

    fun commit()

    /** Closes and deletes. */
    fun discard()
}

fun interface IncomingStore {
    fun create(name: String, mimeType: String): IncomingFile
}

/** A file to send. [open] is called twice: once to hash it and once to send it. */
class OutgoingFile(val name: String, val mimeType: String, val open: () -> InputStream)

enum class TransferState { OFFERED, TRANSFERRING, COMPLETED, FAILED, CANCELLED }

data class Transfer(
    val id: Long,
    val incoming: Boolean,
    val name: String,
    val size: Long,
    val done: Long,
    val state: TransferState,
    val reason: String?,
) {
    val isActive get() = state == TransferState.OFFERED || state == TransferState.TRANSFERRING
}

data class SyncState(
    val attached: Boolean = false,
    val clipboardEnabled: Boolean = false,
    val filesEnabled: Boolean = false,
    val lastText: String? = null,
    val lastFromPc: Boolean = false,
    val lastPcText: String? = null,
    val transfers: List<Transfer> = emptyList(),
    val notice: String? = null,
)

/**
 * Shared clipboard and file transfer (PROTOCOL.md section 10). Every public action returns
 * at once and does its network and file work on [executor]. Thread safe.
 */
class SyncModule(
    private val clipboard: PhoneClipboard,
    private val store: IncomingStore,
    private val executor: Executor = Executors.newCachedThreadPool { task ->
        Thread(task, "polydock-sync").apply { isDaemon = true }
    },
    private val completeTimeoutMillis: Long = 30_000,
) : IFeatureModule {
    override val id = ID
    override val controlMessages = setOf(Envelope.BodyCase.SYNC)
    override val streams = emptySet<StreamType>()

    private class Record(
        val session: ModuleSession,
        val id: Long,
        val incoming: Boolean,
        val name: String,
        val size: Long,
        val hash: ByteArray,
    ) {
        var done = 0L
        var state = TransferState.OFFERED
        var reason: String? = null
        var mimeType = "application/octet-stream"
        var source: OutgoingFile? = null
        var bulk: BulkConnection? = null
        var reported = 0L
        val finished = CountDownLatch(1)
        val isActive get() = state == TransferState.OFFERED || state == TransferState.TRANSFERRING

        fun snapshot() = Transfer(id, incoming, name, size, done, state, reason)
    }

    private val lock = Any()
    private val notifyLock = Any()
    private val guard = ClipboardGuard()
    private val records = ArrayList<Record>()
    private var session: ModuleSession? = null
    private var ui = SyncState()
    private var sequence = 0L
    private var lastPcSequence = 0L

    // The phone's IDs are odd, the PC's even.
    private var nextId = (SecureRandom().nextInt(Int.MAX_VALUE).toLong() shl 1) or 1

    /** Send copies made while the app is open, and apply the PC's. */
    @Volatile var autoSync = true

    @Volatile private var listener: ((SyncState) -> Unit)? = null

    val state: SyncState get() = synchronized(lock) { ui.copy(transfers = records.map { it.snapshot() }) }

    fun observe(onChange: (SyncState) -> Unit) {
        listener = onChange
        publish()
    }

    override fun init(context: ModuleContext) = FeatureAvailability.READY

    override fun start(session: ModuleSession) {
        synchronized(lock) {
            this.session = session
            lastPcSequence = 0
            ui = ui.copy(attached = true, notice = null)
        }
        publish()
    }

    override fun stop(session: ModuleSession) {
        val active = synchronized(lock) {
            if (this.session !== session) return
            this.session = null
            ui = ui.copy(attached = false, clipboardEnabled = false, filesEnabled = false)
            records.filter { it.isActive }
        }
        active.forEach { finish(it, TransferState.FAILED, "Disconnected.") }
        publish()
    }

    override fun onDatagram(session: ModuleSession, header: DatagramHeader, payload: ByteArray) {}

    override fun onControl(session: ModuleSession, message: Envelope) {
        val sync = message.sync
        when (sync.eventCase) {
            SyncMessage.EventCase.STATE -> {
                synchronized(lock) {
                    ui = ui.copy(
                        clipboardEnabled = sync.state.clipboardEnabled,
                        filesEnabled = sync.state.filesEnabled,
                    )
                }
                publish()
            }
            SyncMessage.EventCase.CLIPBOARD -> onPcClipboard(sync.clipboard)
            SyncMessage.EventCase.OFFER -> onOffer(session, sync.offer)
            SyncMessage.EventCase.ANSWER -> onAnswer(sync.answer)
            SyncMessage.EventCase.PROGRESS ->
                find(sync.progress.transferId, incoming = false)?.let {
                    progress(it, sync.progress.bytesReceived.coerceIn(0, it.size))
                }
            SyncMessage.EventCase.COMPLETE ->
                find(sync.complete.transferId, incoming = false)?.let {
                    if (sync.complete.ok) {
                        finish(it, TransferState.COMPLETED, null)
                    } else {
                        val reason = sync.complete.reason.take(120).ifEmpty { "The PC could not save the file." }
                        finish(it, TransferState.FAILED, reason)
                    }
                }
            SyncMessage.EventCase.CANCEL -> {
                val id = sync.cancel.transferId
                find(id, incoming = id and 1 == 0L)?.let {
                    finish(it, TransferState.CANCELLED, "Cancelled on the PC.")
                }
            }
            else -> {}
        }
    }

    // ---- Clipboard ----

    /** Call with what the focused app read. [manual] sends even if already synced. */
    fun onLocalClipboard(text: String, manual: Boolean = false) {
        if (text.isEmpty() || (!manual && !autoSync)) return
        executor.execute {
            val tooLarge = text.toByteArray(Charsets.UTF_8).size > ClipboardGuard.MAX_BYTES
            val target = synchronized(lock) { session.takeIf { ui.clipboardEnabled } }
            if (target == null || tooLarge) {
                if (manual) {
                    notice(if (tooLarge) "That text is over 256 KB." else "Clipboard sync is not available.")
                }
                return@execute
            }
            if (!guard.changed(text) && !manual) return@execute
            val message = synchronized(lock) {
                ui = ui.copy(lastText = text, lastFromPc = false, notice = if (manual) "Sent to the PC." else null)
                ClipboardText.newBuilder()
                    .setText(text)
                    .setSequence(++sequence)
                    .setSha256(ByteString.copyFrom(ClipboardGuard.hash(text)))
                    .build()
            }
            target.send(envelope { setClipboard(message) })
            publish()
        }
    }

    fun copyLastFromPc() {
        val text = synchronized(lock) { ui.lastPcText } ?: return
        guard.changed(text)
        clipboard.write(text)
        notice("Copied.")
    }

    private fun onPcClipboard(message: ClipboardText) {
        val text = message.text
        if (text.isEmpty() || text.toByteArray(Charsets.UTF_8).size > ClipboardGuard.MAX_BYTES) return
        if (!message.sha256.toByteArray().contentEquals(ClipboardGuard.hash(text))) return
        synchronized(lock) {
            if (message.sequence <= lastPcSequence) return
            lastPcSequence = message.sequence
            ui = ui.copy(lastText = text, lastFromPc = true, lastPcText = text, notice = null)
        }
        if (autoSync && guard.changed(text)) executor.execute { clipboard.write(text) }
        publish()
    }

    // ---- Files: phone to PC ----

    fun sendFiles(files: List<OutgoingFile>) {
        files.forEach { file -> executor.execute { offer(file) } }
    }

    private fun offer(file: OutgoingFile) {
        val target = synchronized(lock) { session.takeIf { ui.filesEnabled } }
            ?: return notice("File transfer is not available.")
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            file.open().use { input ->
                val buffer = ByteArray(BulkFraming.MAX_CHUNK)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    size += read
                }
            }
        } catch (_: Exception) {
            return notice("That file could not be read.")
        }
        if (size > MAX_FILE_SIZE) return notice("Files over 4 GB cannot be sent.")

        val record = synchronized(lock) {
            if (session !== target) return
            nextId += 2
            Record(target, nextId, false, FileNames.sanitize(file.name), size, digest.digest())
                .also { it.source = file; add(it) }
        }
        publish()
        target.send(
            envelope {
                setOffer(
                    FileOffer.newBuilder()
                        .setTransferId(record.id)
                        .setName(record.name)
                        .setSize(size)
                        .setMimeType(file.mimeType)
                        .setSha256(ByteString.copyFrom(record.hash)),
                )
            },
        )
    }

    private fun onAnswer(answer: FileAnswer) {
        val record = find(answer.transferId, incoming = false) ?: return
        if (!answer.accept) {
            finish(record, TransferState.CANCELLED, answer.reason.take(120).ifEmpty { "Declined by the PC." })
            return
        }
        synchronized(lock) {
            if (record.state != TransferState.OFFERED) return
            record.state = TransferState.TRANSFERRING
        }
        publish()
        executor.execute { upload(record) }
    }

    private fun upload(record: Record) {
        try {
            attach(record) { bulk ->
                bulk.output.write(BulkFraming.header(BulkFraming.UPLOAD, record.id))
                checkNotNull(record.source).open().use { input ->
                    BulkFraming.send(bulk.output, input, record.size) { progress(record, it) }
                }
                // The PC closes when it has everything; closing first could cut off the tail.
                bulk.input.read()
            }
            if (!record.finished.await(completeTimeoutMillis, TimeUnit.MILLISECONDS)) {
                fail(record, "The PC did not confirm the file.")
            }
        } catch (_: Exception) {
            // The PC's FileComplete may already have arrived; fail then does nothing.
            fail(record, "The transfer stopped.")
        }
    }

    // ---- Files: PC to phone ----

    private fun onOffer(source: ModuleSession, offer: FileOffer) {
        val id = offer.transferId
        val record = synchronized(lock) {
            if (session !== source || id and 1 != 0L || offer.sha256.size() != 32) return
            if (offer.size < 0 || offer.size > MAX_FILE_SIZE) return@synchronized null
            if (records.any { it.id == id } || records.count { it.isActive } >= MAX_ACTIVE) {
                return@synchronized null
            }
            Record(source, id, true, FileNames.sanitize(offer.name), offer.size, offer.sha256.toByteArray())
                .also { it.mimeType = offer.mimeType.ifEmpty { it.mimeType }; add(it) }
        }
        if (record == null) {
            executor.execute { answer(source, id, false) }
        } else {
            publish()
        }
    }

    fun accept(id: Long) {
        executor.execute {
            val record = find(id, incoming = true) ?: return@execute
            synchronized(lock) {
                if (record.state != TransferState.OFFERED) return@execute
                record.state = TransferState.TRANSFERRING
            }
            publish()
            answer(record.session, id, true)
            download(record)
        }
    }

    fun reject(id: Long) {
        executor.execute {
            val record = find(id, incoming = true) ?: return@execute
            if (finish(record, TransferState.CANCELLED, "Declined.")) answer(record.session, id, false)
        }
    }

    private fun download(record: Record) {
        var file: IncomingFile? = null
        var saved = false
        try {
            val target = store.create(record.name, record.mimeType).also { file = it }
            attach(record) { bulk ->
                bulk.output.write(BulkFraming.header(BulkFraming.DOWNLOAD, record.id))
                bulk.output.flush()
                val hash = BulkFraming.receive(bulk.input, target.output, record.size) { progress(record, it) }
                check(MessageDigest.isEqual(hash, record.hash)) { "The file arrived damaged." }
                synchronized(lock) { check(record.isActive) { "Cancelled." } }
                target.commit()
                saved = true
            }
            if (finish(record, TransferState.COMPLETED, null)) complete(record, true, "")
        } catch (failure: Exception) {
            val reason = if (failure is IllegalStateException) {
                failure.message ?: "The file could not be saved."
            } else {
                "The transfer stopped."
            }
            if (finish(record, TransferState.FAILED, reason)) complete(record, false, reason)
        } finally {
            if (!saved) runCatching { file?.discard() }
        }
    }

    // ---- Shared ----

    fun cancel(id: Long) {
        executor.execute {
            val record = synchronized(lock) { records.find { it.id == id } } ?: return@execute
            if (!finish(record, TransferState.CANCELLED, "Cancelled.")) return@execute
            record.session.send(
                envelope { setCancel(FileCancel.newBuilder().setTransferId(id).setReason("Cancelled on the phone.")) },
            )
        }
    }

    override fun dispose() {
        synchronized(lock) { records.filter { it.isActive } }
            .forEach { finish(it, TransferState.FAILED, "PolyDock is closing.") }
    }

    /** Opens a BULK connection that cancelling or disconnecting can close. */
    private fun attach(record: Record, use: (BulkConnection) -> Unit) {
        record.session.openBulk().use { bulk ->
            synchronized(lock) {
                check(record.isActive) { "Cancelled." }
                record.bulk = bulk
            }
            use(bulk)
        }
    }

    private fun answer(target: ModuleSession, id: Long, accept: Boolean) =
        target.send(envelope { setAnswer(FileAnswer.newBuilder().setTransferId(id).setAccept(accept)) })

    private fun complete(record: Record, ok: Boolean, reason: String) =
        record.session.send(
            envelope {
                setComplete(FileComplete.newBuilder().setTransferId(record.id).setOk(ok).setReason(reason))
            },
        )

    private fun find(id: Long, incoming: Boolean): Record? =
        synchronized(lock) { records.find { it.id == id && it.incoming == incoming && it.session === session } }

    // Called with the lock held.
    private fun add(record: Record) {
        records.add(0, record)
        var index = records.lastIndex
        while (records.size > MAX_HISTORY && index >= 0) {
            if (!records[index].isActive) records.removeAt(index)
            index--
        }
    }

    private fun progress(record: Record, done: Long) {
        var report = false
        synchronized(lock) {
            if (done <= record.done) return
            record.done = done
            val now = System.nanoTime()
            if (now - record.reported < REPORT_NANOS && done < record.size) return
            record.reported = now
            report = record.incoming && record.isActive
        }
        if (report) {
            record.session.send(
                envelope { setProgress(FileProgress.newBuilder().setTransferId(record.id).setBytesReceived(done)) },
            )
        }
        publish()
    }

    private fun fail(record: Record, reason: String) {
        if (!finish(record, TransferState.FAILED, reason)) return
        record.session.send(envelope { setCancel(FileCancel.newBuilder().setTransferId(record.id).setReason(reason)) })
    }

    /** False if it had already ended. */
    private fun finish(record: Record, state: TransferState, reason: String?): Boolean {
        val bulk = synchronized(lock) {
            if (!record.isActive) return false
            record.state = state
            record.reason = reason
            if (state == TransferState.COMPLETED) record.done = record.size
            record.bulk.takeIf { state != TransferState.COMPLETED }
        }
        record.finished.countDown()
        // Closing unblocks the transfer thread. Never on the caller's thread, which may be the UI's.
        if (bulk != null) executor.execute { runCatching { bulk.close() } }
        publish()
        return true
    }

    private fun notice(text: String) {
        synchronized(lock) { ui = ui.copy(notice = text) }
        publish()
    }

    private fun publish() {
        synchronized(notifyLock) { listener?.invoke(state) }
    }

    private inline fun envelope(build: SyncMessage.Builder.() -> Unit): Envelope =
        Envelope.newBuilder().setSync(SyncMessage.newBuilder().apply(build)).build()

    companion object {
        const val ID = "sync"
        const val MAX_FILE_SIZE = 4L * 1024 * 1024 * 1024
        private const val MAX_ACTIVE = 16
        private const val MAX_HISTORY = 30
        private const val REPORT_NANOS = 250_000_000L
    }
}
