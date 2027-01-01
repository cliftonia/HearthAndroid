package app.hearth.domain

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.system.measureTimeMillis
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test

private val wording = ConversationHtmlExporter.Wording(
    userLabel = "You",
    assistantLabel = "Hearth",
    untitled = "New chat",
    sources = "Sources",
    picture = "Picture",
    pictureLeftOut = "Picture left out",
    date = { "on $it" },
    footer = { "Exported from Hearth $it" },
)

/** How long a reply written to waste time may take to be read. Far more than it does take, so a slow machine passes. */
private const val TIME_ALLOWED_MILLISECONDS = 10_000L

/** A reply written to break the page, or to keep the phone busy, is read in little time and little room. */
class MarkdownHtmlLimitsTests {
    private val subject = MarkdownHtmlTransformer()

    @Test
    fun `an address of fifty thousand characters is read, as a link's and as a picture's`() {
        val long = "a".repeat(50_000)
        val reader = InlineMarkdownTransformer(isForPage = true)

        val link = reader.spans("[here](https://docs.example/$long)")
        val picture = reader.spans("![a cat](data:image/png;base64,$long)")

        assertEquals(listOf(InlineSpan("here", link = "https://docs.example/$long")), link)
        assertEquals(listOf(InlineSpan("a cat")), picture)
        // On a page a line that long is not read for styling at all, and is written as it stands.
        assertEquals("<p>[here](https://docs.example/$long)</p>", subject.html("[here](https://docs.example/$long)"))
    }

    @Test
    fun `an address as long as a line may be is a link on the page, and a picture's is left out`() {
        val long = "a".repeat(19_000)

        assertEquals("<p><a href=\"https://docs.example/$long\" rel=\"noopener noreferrer\">here</a></p>", subject.html("[here](https://docs.example/$long)"))
        assertEquals("<p>a cat</p>", subject.html("![a cat](data:image/png;base64,$long)"))
    }

    @Test
    fun `an address holds brackets of its own up to a fixed count, and beyond it is no link's address`() {
        val within = subject.html("[t](https://docs.example/${"(a)".repeat(32)})")
        val beyond = subject.html("[t](https://docs.example/${"(a)".repeat(33)})")

        assertTrue(">t</a></p>" in within, within)
        assertTrue(beyond.startsWith("<p>[t]("), beyond)
        assertEquals("<p>here)</p>", subject.html("[here](javascript:alert(1)))"))
    }

    @Test
    fun `a line too long to be read for styling is written as it stands, escaped, and the lines beside it are still read`() {
        val long = "**a** <b> [x](https://docs.example) " + "x".repeat(20_000)

        val html = subject.html("**kept**\n$long\n*also*")

        assertTrue("<strong>kept</strong><br>\n**a** &lt;b&gt; [x](https://docs.example) xxx" in html)
        assertTrue(html.endsWith("x<br>\n<em>also</em></p>"))
        assertFalse("<b>" in html)
        assertEquals(1, html.split("<strong>").size - 1)
        assertFalse("<a " in html)
    }

    @Test
    fun `lines written to take the square of their length to read are read in little time`() {
        val replies = listOf(
            "**a ".repeat(40_000),
            "[".repeat(200_000),
            "https://docs.example/a" + ")".repeat(200_000),
            "~~a ".repeat(40_000),
            // As long as a line may be and still be read for its styling.
            "**a ".repeat(4_999),
            "https://docs.example/a" + ")".repeat(19_000),
        )

        replies.forEach { reply ->
            val taken = measureTimeMillis { subject.html(reply) }
            assertTrue(taken < TIME_ALLOWED_MILLISECONDS, "${reply.take(12)}: $taken ms")
        }
    }

    @Test
    fun `an address keeps the brackets it opened and loses those that only follow it`() {
        assertTrue("href=\"https://docs.example/a_(b)\"" in subject.html("See (https://docs.example/a_(b))."))
        assertTrue("href=\"https://docs.example/a\"" in subject.html("https://docs.example/a" + ")".repeat(19_000)))
        assertTrue("href=\"https://docs.example/a(b\"" in subject.html("https://docs.example/a(b("))
    }

    @Test
    fun `reading a reply is given up between its pieces`() {
        var count = 0
        val stopping = MarkdownHtmlTransformer { if (++count > 2) throw CancellationException("left") }

        assertFailsWith<CancellationException> { stopping.html("one\n\ntwo\n\nthree\n\nfour") }
    }
}

/** What is kept as a picture and is none, and a page written piece by piece. */
class ConversationHtmlLimitsTests {
    private val subject = ConversationHtmlExporter(wording)

    private fun chat(vararg images: String) =
        Conversation(title = "Tea", messages = listOf(Message(role = MessageRole.USER, text = "Look", images = images.toList())))

    @Test
    fun `what is kept as a picture and is not Base64 leaves the line for a picture left out, and nothing of itself`() {
        val html = subject.html(chat("AAAA\"><script>x</script>", "/9j/2Q==", "AA AA"), now = 0)

        assertEquals(2, html.split("<p class=\"left-out\">Picture left out</p>").size - 1)
        assertEquals(1, html.split("<figure>").size - 1)
        assertFalse("<script" in html)
    }

    @Test
    fun `padding counts as Base64 only at the end, and only one or two of it`() {
        val pictures = listOf("AAA=" to true, "AA==" to true, "AAAA" to true, "A===" to false, "=AAA" to false, "AA=A" to false, "====" to false, "" to false)

        pictures.forEach { (picture, isWritten) ->
            val html = subject.html(chat(picture), now = 0)
            assertEquals(isWritten, "<figure><img alt=\"Picture\" src=\"data:image/jpeg;base64,$picture\"></figure>" in html, picture)
            assertEquals(!isWritten, "<p class=\"left-out\">" in html, picture)
        }
    }

    @Test
    fun `a page written piece by piece is the same page`() {
        val conversation = Conversation(
            title = "Tea",
            messages = listOf(
                Message(role = MessageRole.USER, text = "Which?", images = listOf("AAAA")),
                Message(role = MessageRole.ASSISTANT, text = ""),
                Message(
                    role = MessageRole.ASSISTANT,
                    text = "# One\n\n- a\n- b",
                    sources = listOf(SearchSource(title = "Docs", url = "https://docs.example", snippet = "")),
                ),
            ),
        )
        val written = StringBuilder()

        subject.write(conversation, now = 5, into = written)

        assertEquals(subject.html(conversation, now = 5), written.toString())
        assertTrue("</section>\n<section class=\"message assistant\">\n<h2>Hearth</h2>\n<h3>One</h3>\n<ul>" in written)
        assertTrue("</ol>\n</section>\n</main>\n<footer>" in written)
        assertEquals("<main>\n\n</main>", subject.html(Conversation(), now = 0).substringAfter("</header>\n").substringBefore("\n<footer>"))
    }

    @Test
    fun `a smaller budget leaves pictures out sooner, and a page is given up between its messages`() {
        val small = ConversationHtmlExporter(wording, pictureBudgetBytes = 4)
        var count = 0
        val stopping = ConversationHtmlExporter(wording) { if (++count > 1) throw CancellationException("left") }
        val written = StringBuilder()

        val html = small.html(chat("AAAA", "AAAA"), now = 0)

        assertEquals(1, html.split("<figure>").size - 1)
        assertEquals(1, html.split("<p class=\"left-out\">").size - 1)
        val three = Conversation(messages = List(3) { Message(role = MessageRole.USER, text = "m$it") })
        assertFailsWith<CancellationException> { stopping.write(three, 0, written) }
        assertTrue("m0" in written)
        assertFalse("m1" in written)
    }
}

class ExportFileNameLimitsTests {
    @Test
    fun `a name is never only marks, never a device's name, and never begins with a hyphen`() {
        listOf(
            "---" to "Chat",
            "_" to "Chat",
            "- _ -" to "Chat",
            "\u0301\u0301" to "Chat",
            "-rf notes" to "rf notes",
            "- -a-b" to "a-b",
            "con" to "_con",
            "NUL" to "_NUL",
            "Com1" to "_Com1",
            "LPT9" to "_LPT9",
            "aux." to "_aux",
            "COM0" to "COM0",
            "console" to "console",
            "nul.txt" to "nul txt",
            "7" to "7",
        ).forEach { (title, name) -> assertEquals(name, ExportFileName.stem(title, fallback = "Chat"), title) }
    }
}

/** Making the file: what is written, what a chat too big for the phone fails with, and giving it up part way. */
class ChatFileInteractorTests {
    private val written = mutableMapOf<String, ByteArray>()
    private val printed = mutableListOf<String>()
    private var failure: Throwable? = null

    private fun provider(date: (Long) -> String = wording.date) = ChatFileProvider(
        wording = ConversationHtmlExporter.Wording("You", "Hearth", "New chat", "Sources", "Picture", "Picture left out", date, wording.footer),
        fallbackName = "Chat",
        renderPdf = { html: String, into: OutputStream ->
            failure?.let { throw it }
            printed += html
            into.write(1)
        },
        write = { name, content ->
            written[name] = ByteArrayOutputStream().also { content(it) }.toByteArray()
            "content://files/$name"
        },
        remove = { written.clear() },
        pdfPictureBudgetBytes = 3,
    )

    private val tea = Conversation(
        title = "Tea",
        messages = listOf(Message(role = MessageRole.USER, text = "Which \u8336?", images = listOf("AAAA", "AAAA"))),
    )

    @Test
    fun `a web page is written straight to its file, and a page to print holds fewer pictures on a phone with little memory`() = runTest {
        val subject = ChatFileInteractor(provider(), background = EmptyCoroutineContext)

        val page = subject.make(ChatFileKind.WEB_PAGE, tea, now = 0)
        subject.make(ChatFileKind.PDF, tea, now = 0)

        assertEquals(SharedChatFile("content://files/Tea.html", ChatFileKind.WEB_PAGE), page)
        val html = written.getValue("Tea.html").decodeToString()
        assertTrue("<p>Which \u8336?</p>" in html)
        assertEquals(2, html.split("<figure>").size - 1)
        assertEquals(1, printed.single().split("<figure>").size - 1)
        assertEquals(1, written.getValue("Tea.pdf").size)
    }

    @Test
    fun `a chat that is more than the phone can lay out fails as any other, and does not end the app`() = runTest {
        val subject = ChatFileInteractor(provider(), background = EmptyCoroutineContext)

        listOf(StackOverflowError(), OutOfMemoryError()).forEach {
            failure = it
            val thrown = assertFailsWith<ChatFileException> { subject.make(ChatFileKind.PDF, tea, now = 0) }
            assertFalse("Tea" in thrown.message.orEmpty())
        }
        assertTrue(written.isEmpty())
    }

    @Test
    fun `a file given up while its page is written is given up between two messages, and nothing is kept`() = runTest {
        var making: Job? = null
        // The chat is left as the page's first words are written.
        val subject = ChatFileInteractor(provider(date = { making?.cancel(); "then" }), background = EmptyCoroutineContext)

        making = launch { subject.make(ChatFileKind.WEB_PAGE, tea, now = 0) }
        making.join()

        assertTrue(making.isCancelled)
        assertTrue(written.isEmpty())
    }
}
