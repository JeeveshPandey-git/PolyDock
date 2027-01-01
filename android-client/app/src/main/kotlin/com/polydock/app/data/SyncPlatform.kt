package com.polydock.app.data

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.polydock.sync.IncomingFile
import com.polydock.sync.IncomingStore
import com.polydock.sync.OutgoingFile
import com.polydock.sync.PhoneClipboard
import java.io.IOException
import java.io.OutputStream

/** The phone's clipboard. Reading works only while one of the app's windows has focus. */
class AndroidClipboard(private val context: Context) : PhoneClipboard {
    private val manager = context.getSystemService(ClipboardManager::class.java)
    private var seen = 0L

    override fun write(text: String) = manager.setPrimaryClip(ClipData.newPlainText("PolyDock", text))

    /** [onChange] runs on the main thread. */
    fun watch(onChange: () -> Unit) = manager.addPrimaryClipChangedListener { onChange() }

    /**
     * The text, only if the clipboard changed since the last call and is not marked
     * sensitive. The description is checked first, which shows no "pasted" notice.
     */
    fun readNew(): String? {
        val description = manager.primaryClipDescription ?: return null
        if (description.timestamp == seen) return null
        seen = description.timestamp
        if (description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return null
        return read()
    }

    fun read(): String? = manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
}

/** Saves into Downloads/PolyDock through MediaStore, which needs no permission. */
class DownloadsStore(private val context: Context) : IncomingStore {
    override fun create(name: String, mimeType: String): IncomingFile {
        val resolver = context.contentResolver
        val guessed = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, guessed ?: mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/PolyDock")
            // Hidden from other apps until the hash has been checked.
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("The file could not be created.")
        val stream: OutputStream = try {
            resolver.openOutputStream(uri) ?: throw IOException("The file could not be opened.")
        } catch (failure: Exception) {
            resolver.delete(uri, null, null)
            throw failure
        }

        return object : IncomingFile {
            override val output = stream

            override fun commit() {
                output.close()
                val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                if (resolver.update(uri, done, null, null) != 1) throw IOException("The file could not be saved.")
            }

            override fun discard() {
                runCatching { output.close() }
                resolver.delete(uri, null, null)
            }
        }
    }
}

/** A file picked through the Storage Access Framework. */
fun outgoingFile(context: Context, uri: Uri): OutgoingFile {
    val resolver = context.contentResolver
    val name = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()
    return OutgoingFile(name ?: "file", resolver.getType(uri) ?: "application/octet-stream") {
        resolver.openInputStream(uri) ?: throw IOException("The file could not be opened.")
    }
}
