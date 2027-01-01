package app.hearth.integrations

import android.app.Application
import androidx.core.content.FileProvider
import app.hearth.R
import app.hearth.chat.fileSourceWording
import app.hearth.domain.ChatFileProvider
import app.hearth.domain.ConversationHtmlExporter
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The phone's own making of a chat's file: the app's words for the page, a web view that prints ([WebPagePdf]), and
 * a folder in the app's cache that the app's file provider can lend from.
 *
 * The folder is kept by [ChatFileFolder]: only the latest file is there, alone in a folder with a made-up name.
 *
 * @param folder Where shared files wait. It must lie inside what the file provider may lend.
 */
fun ChatFileProvider.Companion.live(application: Application, folder: File): ChatFileProvider {
    val resources = application.resources
    val files = ChatFileFolder(folder)
    return ChatFileProvider(
        wording = ConversationHtmlExporter.Wording(
            userLabel = resources.getString(R.string.export_user),
            assistantLabel = resources.getString(R.string.brand),
            untitled = resources.getString(R.string.chat_new),
            sources = resources.getString(R.string.research_sources),
            picture = resources.getString(R.string.picture_title),
            pictureLeftOut = resources.getString(R.string.export_picture_left_out),
            date = ::exportDate,
            footer = { resources.getString(R.string.export_footer, it) },
            files = fileSourceWording(resources),
        ),
        fallbackName = resources.getString(R.string.export_file_name),
        renderPdf = { html, into ->
            WebPagePdf.write(application, html, PaperKind.of(Locale.getDefault().country), File(folder, PRINT_FOLDER), into)
        },
        write = { name, content ->
            withContext(Dispatchers.IO) {
                val file = files.newFile(name)
                try {
                    file.outputStream().use { content(it) }
                } catch (failure: Throwable) {
                    // Half a file is no file, whether the writing failed, ran out of room or was given up.
                    files.remove(file)
                    throw failure
                }
                FileProvider.getUriForFile(application, "${application.packageName}.files", file).toString()
            }
        },
        remove = { address -> withContext(Dispatchers.IO) { files.remove(address) } },
        pdfPictureBudgetBytes = pdfPictureBudget(Runtime.getRuntime().maxMemory()),
    )
}

/**
 * The most bytes of pictures a page printed as a PDF holds on a phone that gives the app this much memory.
 *
 * The web view is handed the page as one text. A byte of picture is four thirds of a character in it, a character
 * takes two bytes once the page holds any letter beyond plain Latin, and as the text is finished it is held twice:
 * five and a third bytes for each byte of picture. A sixteenth of the app's memory keeps that under a third of it.
 */
internal fun pdfPictureBudget(maximumMemory: Long): Long = minOf(ConversationHtmlExporter.PICTURE_BUDGET_BYTES, maximumMemory / MEMORY_PARTS)

private const val MEMORY_PARTS = 16

/** A moment as the user's region writes one: the date in full and the time in short. */
private fun exportDate(milliseconds: Long): String = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.LONG, FormatStyle.SHORT)
    .withLocale(Locale.getDefault())
    .format(Instant.ofEpochMilli(milliseconds).atZone(ZoneId.systemDefault()))

/** Where the sheets of a PDF are written while it is printed. It is inside the shared folder, so it is emptied with it. */
private const val PRINT_FOLDER = "printing"

