package app.hearth.domain

import java.io.OutputStream

/** The kinds of file a chat is shared as, besides its text. */
enum class ChatFileKind(
    /** What the file's name ends in. */
    val fileExtension: String,
    /** What the file is, as one app tells another. */
    val mimeType: String,
) {
    PDF("pdf", "application/pdf"),
    WEB_PAGE("html", "text/html"),
}

/** A chat's file, kept where another app can be lent it. */
data class SharedChatFile(
    /** Where the file is, as an address another app can be given leave to read. */
    val address: String,
    val kind: ChatFileKind,
)

/** What making a chat's file fails with when the chat is more than the phone can lay out. It names nothing of the chat. */
class ChatFileException(reason: String) : Exception("The chat's file could not be made: $reason")

/**
 * What making a chat's file asks of the phone: its words for the page, printing a page as a PDF, and keeping the
 * file until it is shared. Each of the three functions fails with an exception when the phone cannot do it.
 *
 * The phone's own is `live()`, beside the web view that prints, in the app.
 */
class ChatFileProvider(
    /** The words the page needs besides the chat's own. */
    val wording: ConversationHtmlExporter.Wording,
    /** The name of the file of a chat with no title. */
    val fallbackName: String,
    /** A web page, given as its HTML, printed as a PDF on the paper of the user's region and written to what is given. */
    val renderPdf: suspend (String, OutputStream) -> Unit,
    /**
     * Makes a file of the given name in the folder shared files wait in, alone there, has its content written by
     * what is given, away from the main thread, and says where the file is. If the content fails or is given up, no
     * file is left.
     */
    val write: suspend (String, suspend (OutputStream) -> Unit) -> String,
    /** Removes the file at an address that [write] gave. */
    val remove: suspend (String) -> Unit,
    /**
     * The most bytes of pictures a page printed as a PDF holds on this phone: less than a web page may when the
     * phone has little memory, since a page to print is held whole and a web page is written piece by piece.
     */
    val pdfPictureBudgetBytes: Long = ConversationHtmlExporter.PICTURE_BUDGET_BYTES,
) {
    companion object
}
