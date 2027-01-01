package app.hearth.integrations

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.net.toUri
import app.hearth.domain.AttachedDocument
import app.hearth.domain.FileBytes
import app.hearth.domain.FileRefusalKind
import app.hearth.domain.FileText
import app.hearth.domain.FileTextReader
import app.hearth.domain.ProjectDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.InputStream
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A file that was picked for a project and not taken in, and why. */
data class FileRefusal(val name: String, val kind: FileRefusalKind)

/**
 * Reads the files the user picks as a project's reference files: whole, however long, up to what a file may hold
 * ([FileTextReader]), and with a reason for each one that is not taken. Nothing leaves the phone here. What is logged
 * is the kind of failure, never a file's name or a word of it.
 */
class ProjectFileLoader(private val context: Context) {

    /**
     * The files that were read, and those that were not.
     *
     * @param records What a project keeps of each file read, in the same order. Measuring a long text is work for
     *   wherever the file was read, so the loader hands them over made.
     */
    data class Picked(
        val files: List<AttachedDocument>,
        val refusals: List<FileRefusal>,
        val records: List<ProjectDocument> = files.map(ProjectDocument::describing),
    )

    /** What a file is, as far as it can be told before it is opened. */
    private class Described(val name: String, val type: String?, val size: Long?) {
        private fun named(vararg endings: String) = endings.any { name.endsWith(it, ignoreCase = true) }

        val isPdf get() = type == "application/pdf" || named(".pdf")
        val isWebPage get() = type == "text/html" || type == "application/xhtml+xml" || named(".html", ".htm", ".xhtml")

        /** Rich text is markup round its words, which Android has nothing of its own to read. */
        val isRichText get() = type == "text/rtf" || type == "application/rtf" || named(".rtf")
    }

    /**
     * Each picked file as its text, or as the reason it has none to give, in the order they were picked, and what a
     * project keeps of each. All of it is done off the main thread, and stops between files, and between the pages
     * of a PDF, once it is no longer wanted.
     */
    suspend fun files(addresses: List<String>): Picked = withContext(Dispatchers.IO) {
        val files = mutableListOf<AttachedDocument>()
        val refusals = mutableListOf<FileRefusal>()
        for (address in addresses) {
            ensureActive()
            val uri = address.toUri()
            val described = described(uri)
            when (val read = text(uri, described, coroutineContext)) {
                is FileText.Read -> files += AttachedDocument(name = described.name, text = read.text)
                is FileText.Refused -> refusals += FileRefusal(described.name, read.kind)
            }
        }
        Picked(files, refusals, files.map(ProjectDocument::describing))
    }

    private fun described(uri: Uri): Described {
        val resolver = context.contentResolver
        val told = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use(::nameAndSize)
        } catch (failure: Exception) {
            Log.w(TAG, "A picked file could not be described: ${failure.javaClass.simpleName}")
            null
        }
        return Described(told?.first ?: uri.lastPathSegment ?: "file", resolver.getType(uri), told?.second)
    }

    /** A file's name and size as its provider tells them; `null` where it tells nothing. */
    private fun nameAndSize(cursor: Cursor): Pair<String?, Long?>? {
        if (!cursor.moveToFirst()) return null
        return cursor.getString(0) to if (cursor.isNull(1)) null else cursor.getLong(1)
    }

    /**
     * One file's text. Whatever goes wrong in opening or reading it is a file that could not be read, except that the
     * reading is no longer wanted, which ends it.
     *
     * @param reading The reading this is part of, asked between the pieces of a long file whether it still goes on.
     */
    private fun text(uri: Uri, file: Described, reading: CoroutineContext): FileText = try {
        when {
            // A file plainly larger than is ever read is not opened at all.
            file.isPdf && FileTextReader.isPdfTooLarge(file.size) -> FileText.Refused(FileRefusalKind.TOO_LONG)
            file.isPdf -> open(uri)?.use { stream -> pdfText(stream, reading) } ?: unreadable
            file.isRichText -> FileText.Refused(FileRefusalKind.NOT_TEXT)
            (file.size ?: 0) > FileTextReader.MAXIMUM_FILE_BYTES -> FileText.Refused(FileRefusalKind.TOO_LONG)
            else -> open(uri)?.use { stream -> plainText(stream, file) } ?: unreadable
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        Log.w(TAG, "A picked file could not be read: ${failure.javaClass.simpleName}")
        unreadable
    } catch (failure: OutOfMemoryError) {
        Log.w(TAG, "A picked file could not be read: ${failure.javaClass.simpleName}")
        unreadable
    }

    private val unreadable: FileText get() = FileText.Refused(FileRefusalKind.UNREADABLE)

    private fun open(uri: Uri): InputStream? = context.contentResolver.openInputStream(uri)

    /**
     * A file that is not a PDF: its bytes, read no further than a file may be long and straight into room of the size
     * it was said to have, and made sense of as text.
     */
    private fun plainText(stream: InputStream, file: Described): FileText {
        // Null where its size was not told beforehand, or told wrongly, and it turned out longer than is ever kept.
        val bytes = FileBytes.read(stream, FileTextReader.MAXIMUM_FILE_BYTES.toInt(), file.size) ?: return FileText.Refused(FileRefusalKind.TOO_LONG)
        return FileTextReader.text(bytes, file.isWebPage)
    }

    /**
     * A PDF's text, read with a library, since Android can draw one but not read it, a page at a time so that each
     * passage knows its page and the reading stops once there is more than a file may hold. A PDF that is locked
     * does not open, and is one that could not be read.
     *
     * The PDF is first copied into the app's cache, no further than a PDF may be large, and the library reads it from
     * there and keeps what it sets aside there too, so that a large one is never held whole in memory. The copy is
     * removed whatever becomes of the reading.
     */
    private fun pdfText(stream: InputStream, reading: CoroutineContext): FileText {
        val copy = File.createTempFile("picked", ".pdf", context.cacheDir)
        try {
            val isWhole = copy.outputStream().use { output -> FileBytes.copy(stream, output, FileTextReader.MAXIMUM_PDF_BYTES, reading::ensureActive) }
            if (!isWhole) return FileText.Refused(FileRefusalKind.TOO_LONG)
            PDFBoxResourceLoader.init(context.applicationContext)
            return PDDocument.load(copy, MemoryUsageSetting.setupTempFileOnly().setTempDir(context.cacheDir)).use { document ->
                val stripper = PDFTextStripper()
                FileTextReader.pagedText(document.numberOfPages) { place ->
                    reading.ensureActive()
                    stripper.startPage = place + 1
                    stripper.endPage = place + 1
                    stripper.getText(document)
                }
            }
        } finally {
            copy.delete()
        }
    }

    companion object {
        /**
         * The kinds of file offered for a project: every kind. Phones give most source code no kind of its own, or a
         * wrong one (Kotlin, Swift, Go, Rust and TOML are "any bytes", TypeScript is a video), so a list of kinds
         * greys out files that are plainly text. What is picked is told apart by what is in it: [FileTextReader]
         * refuses whatever is not text, and rich text is refused by its name.
         */
        val FILE_TYPES = arrayOf("*/*")

        private const val TAG = "ProjectFileLoader"
    }
}
