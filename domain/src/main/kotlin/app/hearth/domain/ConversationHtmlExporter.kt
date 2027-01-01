package app.hearth.domain

import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Writes a conversation out as one web page that stands on its own, ready to share or to be printed as a PDF.
 *
 * The page holds its own styles and its pictures, and asks for nothing from anywhere else: no scripts, no fonts and
 * no addresses to fetch. Every word of the chat is escaped, replies are laid out by [MarkdownHtmlTransformer], and
 * only the thread on screen is written: neither the versions set aside nor what a model thought before it replied.
 */
class ConversationHtmlExporter(
    private val wording: Wording,
    /** The most bytes of pictures the page holds, counted before they are written as text. */
    private val pictureBudgetBytes: Long = PICTURE_BUDGET_BYTES,
    /** Called before each message, and each piece of a reply, is written. It may throw to give the page up. */
    private val pause: () -> Unit = {},
) {
    /** The words the page needs besides the chat's own. */
    class Wording(
        /** The name over each of the user's messages, and over each reply. */
        val userLabel: String,
        val assistantLabel: String,
        /** The title used when the conversation has none. */
        val untitled: String,
        /** The heading over a reply's sources. */
        val sources: String,
        /** What a picture is called for someone who cannot see it. */
        val picture: String,
        /** What stands in place of a picture that was left out to keep the file small. */
        val pictureLeftOut: String,
        /** A moment, in milliseconds, written out as the reader's region writes one. */
        val date: (Long) -> String,
        /** The page's last line, given the moment of export already written out. */
        val footer: (String) -> String,
        /** The words a reply's cited passages of reference files are listed with. */
        val files: DocumentSourceWording = DocumentSourceWording.plain,
    )

    /** How many bytes of pictures the page may still take. */
    private class PictureBudget(var bytes: Long)

    private val markdown = MarkdownHtmlTransformer(pause)

    /** The page as one text. A page that is only to be kept is better written straight to where it is kept ([write]). */
    fun html(conversation: Conversation, now: Long): String {
        val pictures = conversation.messages.sumOf { message -> message.images.sumOf { it.length.toLong() } }
        val page = StringBuilder(minOf(pictures + PAGE_ROOM, Int.MAX_VALUE.toLong()).toInt())
        write(conversation, now, page)
        return page.toString()
    }

    /**
     * Writes the page onto the end of what is given: the chat's title and when it began, each message of the shown
     * thread under who wrote it, and a last line that says where the page came from and when. Each piece is written
     * as it is made, so the page is never held whole besides.
     *
     * @param now The moment of export in milliseconds, for the last line.
     */
    fun write(conversation: Conversation, now: Long, into: Appendable) {
        val title = conversation.title.ifEmpty { wording.untitled }.htmlEscaped
        val began = Instant.ofEpochMilli(conversation.createdAt).truncatedTo(ChronoUnit.SECONDS).toString().htmlEscaped
        into.line("<!DOCTYPE html>").line("<html>").line("<head>")
            .line("<meta charset=\"utf-8\">")
            .line("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            .line("<meta http-equiv=\"Content-Security-Policy\" content=\"$CONTENT_SECURITY_POLICY\">")
            .line("<title>$title</title>")
            .line("<style>").line(conversationHtmlStyles).line("</style>")
            .line("</head>").line("<body>").line("<header>")
            .line("<h1>$title</h1>")
            .line("<p class=\"date\"><time datetime=\"$began\">${wording.date(conversation.createdAt).htmlEscaped}</time></p>")
            .line("</header>").line("<main>")
        val budget = PictureBudget(pictureBudgetBytes)
        var isFirst = true
        for (message in conversation.messages) {
            if (message.isEmpty) continue
            pause()
            if (!isFirst) into.append('\n')
            isFirst = false
            section(message, budget, into)
        }
        // A page with no message keeps the line the messages would have stood on.
        into.line("").line("</main>").line("<footer>")
            .line("<p>${wording.footer(wording.date(now)).htmlEscaped}</p>")
            .line("</footer>").line("</body>").line("</html>")
    }

    private fun Appendable.line(text: String): Appendable = append(text).append('\n')

    // Messages

    /** One message: who wrote it, the names of its files, its pictures, its words and its sources. */
    private fun section(message: Message, budget: PictureBudget, into: Appendable) {
        val isUser = message.role == MessageRole.USER
        into.append("<section class=\"message ${if (isUser) "user" else "assistant"}\">\n")
        into.append("<h2>${(if (isUser) wording.userLabel else wording.assistantLabel).htmlEscaped}</h2>")
        message.documents.forEach { into.append("\n<p class=\"file\">${it.name.htmlEscaped}</p>") }
        message.images.forEach { picture(it, budget, into) }
        if (message.text.isNotEmpty()) {
            into.append('\n')
            // As in the chat: a reply is laid out from its Markdown, and the user's words, like the words beside a
            // picture the app made, are shown as they were written.
            if (!isUser && message.images.isEmpty()) {
                markdown.write(message.text, into)
            } else {
                into.append("<p>").append(markdown.htmlFromPlainText(message.text)).append("</p>")
            }
        }
        if (message.sources.isNotEmpty()) sources(message.sources, isNumbered = message.documentSources.isEmpty(), into)
        if (message.documentSources.isNotEmpty()) fileSources(message.documentSources, into)
        into.append("\n</section>")
    }

    /**
     * A picture written into the page itself, or a line in its place once the page holds as much as it may. What is
     * kept as a picture and is not Base64 is no picture, and could end the attribute it is written into: the same
     * line stands in its place, and nothing of it is written.
     */
    private fun picture(jpegBase64: String, budget: PictureBudget, into: Appendable) {
        val size = base64Size(jpegBase64)
        if (size == null || size > budget.bytes) {
            into.append("\n<p class=\"left-out\">${wording.pictureLeftOut.htmlEscaped}</p>")
            return
        }
        budget.bytes -= size
        // The picture's own text goes in as it is, never copied into a longer one first.
        into.append("\n<figure><img alt=\"${wording.picture.htmlEscaped}\" src=\"data:image/jpeg;base64,").append(jpegBase64).append("\"></figure>")
    }

    /** How many bytes the text stands for as Base64; `null` if it holds anything Base64 does not, or nothing at all. */
    private fun base64Size(text: String): Long? {
        val body = text.indexOfLast { it != '=' } + 1
        if (body == 0 || text.length - body > 2 || (0 until body).any { text[it] !in BASE64_ALPHABET }) return null
        return body.toLong() * 3 / 4
    }

    /**
     * A reply's sources as a list, numbered unless the reply also cited passages of files, whose numbers these could
     * be taken for. One that does not lead to a web page is named without a link.
     */
    private fun sources(sources: List<SearchSource>, isNumbered: Boolean, into: Appendable) {
        val list = if (isNumbered) "ol" else "ul"
        into.append("\n<h3 class=\"sources\">${wording.sources.htmlEscaped}</h3>\n<$list class=\"sources\">")
        for (source in sources) {
            val title = source.title.htmlEscaped
            val item = if (SearchSource.isWebLink(source.url)) "<a href=\"${source.url.htmlEscaped}\" rel=\"noopener noreferrer\">$title</a>" else title
            into.append("\n<li>$item</li>")
        }
        into.append("\n</$list>")
    }

    /** The passages of reference files a reply cited, each under its number. Every word of them is escaped. */
    private fun fileSources(sources: List<DocumentSource>, into: Appendable) {
        into.append("\n<h3 class=\"sources\">${wording.files.heading.htmlEscaped}</h3>\n<ul class=\"sources\">")
        sources.forEach { into.append("\n<li>${wording.files.line(it).htmlEscaped}</li>") }
        into.append("\n</ul>")
    }

    companion object {
        /**
         * The most bytes of pictures one page holds, counted before they are written as text. Written as Base64 they
         * take a third more, which keeps a page under the 25 MB that mail services commonly accept as an attachment.
         */
        const val PICTURE_BUDGET_BYTES = 15L * 1024 * 1024

        /** The room a page is given for everything but its pictures before it has to grow, in characters. */
        private const val PAGE_ROOM = 64 * 1024

        /** What the page may load: its own styles and the pictures written into it, and nothing from anywhere. */
        const val CONTENT_SECURITY_POLICY = "default-src 'none'; img-src data:; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'"

        private val BASE64_ALPHABET = (('A'..'Z') + ('a'..'z') + ('0'..'9') + '+' + '/').toSet()
    }
}
