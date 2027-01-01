package app.hearth.integrations

import android.content.Context
import android.provider.OpenableColumns
import androidx.core.net.toUri
import app.hearth.domain.ChatImportFile
import java.io.FileNotFoundException

/** The files an import reads, as the phone's file picker hands them over, and how much memory the app may use. */
class ChatImportFiles(private val context: Context) {
    /** The most memory the app may use, in bytes, which sets how large a file is read and how much is taken from it. */
    fun maximumHeap(): Long = Runtime.getRuntime().maxMemory()

    /**
     * The file at an address the picker gave: its size, where the phone tells it, and how to read it.
     *
     * @throws FileNotFoundException when it is opened and is no longer there.
     */
    fun file(address: String): ChatImportFile {
        val uri = address.toUri()
        val resolver = context.contentResolver
        val byteCount = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
        return ChatImportFile(byteCount) { resolver.openInputStream(uri) ?: throw FileNotFoundException("The picked file could not be opened") }
    }

    companion object {
        /**
         * The kinds of file the picker offers. An export's `conversations.json` is JSON, but a file manager that does
         * not know the ending calls it plain text or nothing in particular, so those are offered too.
         */
        val TYPES = arrayOf("application/json", "text/plain", "application/octet-stream")
    }
}
