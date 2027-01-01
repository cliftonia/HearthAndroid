package app.hearth.domain

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

/**
 * Makes a chat's file to share: a web page that stands on its own ([ConversationHtmlExporter]), or that page
 * printed as a PDF, under a name made from the chat's title ([ExportFileName]).
 *
 * @param background Where the page is written, since a long chat with pictures takes a moment.
 */
class ChatFileInteractor(private val files: ChatFileProvider, private val background: CoroutineContext = Dispatchers.Default) {

    /**
     * The chat as a file of the kind asked for. Given up while it is made, it leaves no file behind. It fails with
     * whatever the phone failed with, and with [ChatFileException] when the chat is more than the phone can lay out.
     *
     * @param now The moment of export in milliseconds, for the page's last line.
     */
    suspend fun make(kind: ChatFileKind, conversation: Conversation, now: Long): SharedChatFile = try {
        made(kind, conversation, now)
    } catch (failure: StackOverflowError) {
        // Text nested or repeated beyond what reading it has room for. The work is over and its room given back.
        throw ChatFileException(failure.javaClass.simpleName)
    } catch (failure: OutOfMemoryError) {
        // A page too big for this phone. What it held is let go as the work ends, and the app carries on.
        throw ChatFileException(failure.javaClass.simpleName)
    }

    private suspend fun made(kind: ChatFileKind, conversation: Conversation, now: Long): SharedChatFile {
        val name = ExportFileName.stem(conversation.title, files.fallbackName) + "." + kind.fileExtension
        // Asked between the pieces of the page, so that a long chat is given up as soon as it is no longer wanted.
        val job = currentCoroutineContext().job
        val budget = if (kind == ChatFileKind.PDF) files.pdfPictureBudgetBytes else ConversationHtmlExporter.PICTURE_BUDGET_BYTES
        val exporter = ConversationHtmlExporter(files.wording, budget) { job.ensureActive() }
        val address = files.write(name) { file ->
            when (kind) {
                // The web view is handed the page as one text, so here it is held whole.
                ChatFileKind.PDF -> files.renderPdf(withContext(background) { exporter.html(conversation, now) }, file)
                // Written piece by piece: the page is never held whole.
                ChatFileKind.WEB_PAGE -> file.bufferedWriter().let {
                    exporter.write(conversation, now, it)
                    it.flush()
                }
            }
        }
        if (!currentCoroutineContext().isActive) {
            // Given up as it was finished: the file is for a chat that is no longer open.
            withContext(NonCancellable) { files.remove(address) }
            throw CancellationException("The chat's file was given up")
        }
        return SharedChatFile(address, kind)
    }

    /** Removes a file that was made and will not be shared after all. */
    suspend fun remove(file: SharedChatFile) = files.remove(file.address)
}
