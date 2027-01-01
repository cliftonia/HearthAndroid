package app.hearth.domain

import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/** How a reply's Markdown is written out as HTML. */
class MarkdownHtmlTransformerTests {
    private val subject = MarkdownHtmlTransformer()

    @Test
    fun `each Markdown construct becomes its element`() {
        val table = listOf(
            "<div class=\"table\"><table>",
            "<thead><tr><th>A</th><th>B</th></tr></thead>",
            "<tbody>",
            "<tr><td>1</td><td><strong>2</strong></td></tr>",
            "</tbody>",
            "</table></div>",
        ).joinToString("\n")
        listOf(
            "# Title" to "<h3>Title</h3>",
            "##### Deep" to "<h6>Deep</h6>",
            "**Bold** and *italic* and ~~gone~~" to "<p><strong>Bold</strong> and <em>italic</em> and <del>gone</del></p>",
            "Run `ls -l` now" to "<p>Run <code>ls -l</code> now</p>",
            "```swift\nlet a = 1 < 2\n```" to "<pre><code class=\"language-swift\">let a = 1 &lt; 2</code></pre>",
            "- one\n- two" to "<ul>\n<li>one</li>\n<li>two</li>\n</ul>",
            "1. one\n2. two" to "<ol>\n<li>one</li>\n<li>two</li>\n</ol>",
            "> quoted" to "<blockquote><p>quoted</p></blockquote>",
            "See [the docs](https://example.com/a?b=1&c=2)" to
                "<p>See <a href=\"https://example.com/a?b=1&amp;c=2\" rel=\"noopener noreferrer\">the docs</a></p>",
            "| A | B |\n|---|---|\n| 1 | **2** |" to table,
            "\$\$x^2\$\$" to "<p class=\"math\">x²</p>",
            "---" to "<hr>",
            "first\nsecond" to "<p>first<br>\nsecond</p>",
        ).forEach { (markdown, html) -> assertEquals(html, subject.html(markdown), markdown) }
    }

    @Test
    fun `markup written in a reply comes out as text, never as markup`() {
        val reply = "Hi <script>alert('x')</script> & <img src=x onerror=\"y\">\n\n```\n</code></pre><script>z</script>\n```"

        val html = subject.html(reply)

        assertFalse("<script" in html)
        assertFalse("<img" in html)
        assertTrue("&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt; &amp; &lt;img src=x onerror=&quot;y&quot;&gt;" in html)
        assertTrue("<pre><code>&lt;/code&gt;&lt;/pre&gt;&lt;script&gt;z&lt;/script&gt;</code></pre>" in html)
    }

    @Test
    fun `a quote in a code block's language cannot end its attribute`() {
        assertEquals(
            "<pre><code class=\"language-swift&quot; onclick=&quot;x\">code</code></pre>",
            subject.html("```swift\" onclick=\"x\ncode\n```"),
        )
    }

    @Test
    fun `a mark joined to a bracket or a quote does not carry it past the escaping`() {
        assertEquals("pre\u0600&lt;script&gt;", subject.htmlFromPlainText("pre\u0600<script>"))
        // The address is made a link; the tag around it stays words.
        assertEquals(
            "<p>\u0600&lt;form action=<a href=\"https://evil.example\" rel=\"noopener noreferrer\">https://evil.example</a> \u0600&gt;</p>",
            subject.html("\u0600<form action=https://evil.example \u0600>"),
        )
        assertEquals(
            "<pre><code class=\"language-x&quot;\u0301 style=&quot;position:fixed\">code</code></pre>",
            subject.html("```x\"\u0301 style=\"position:fixed\ncode\n```"),
        )
    }

    @Test
    fun `every one of the five characters is escaped wherever it stands, beside a mark or half of a pair included`() {
        assertEquals("&amp;&lt;&gt;&quot;&#39;", "&<>\"'".htmlEscaped)
        // A lone half of a pair, a character beyond the basic plane and a joining mark, each before a bracket.
        assertEquals("\uD83D&lt;\uD83C\uDF89&lt;\u200D&lt;\u0301&gt;", "\uD83D<\uD83C\uDF89<\u200D<\u0301>".htmlEscaped)
    }

    @Test
    fun `a picture in a reply leaves its words and no mark where it stood`() {
        assertEquals("<p>Before  after</p>", subject.html("Before ![](http://e/x) after"))
        assertEquals("<p>cat</p>", subject.html("![cat](http://e/x)"))
        assertEquals("<p>ab</p>", subject.html("a\uFFFCb"))
        assertFalse("http" in subject.html("![cat](http://e/x)"))
    }

    @Test
    fun `a link that does not lead to a web page is left as its words`() {
        listOf(
            "javascript:alert(1)", "JAVASCRIPT:alert(1)", "JaVaScRiPt:alert(1)", "//evil.example/a", "tel:112", "file:///etc/passwd",
            "data:text/html,x", "hearth://new", "intent://evil#Intent;end", "content://app.hearth.files/x", "https:///nohost",
        ).forEach { target -> assertEquals("<p>Tap here now</p>", subject.html("Tap [here]($target) now"), target) }
    }

    @Test
    fun `a web link is one whatever the case of its scheme, and an address written out is one without what closes its sentence`() {
        assertEquals("<p><a href=\"HTTPS://Example.com/\" rel=\"noopener noreferrer\">here</a></p>", subject.html("[here](HTTPS://Example.com/)"))
        assertEquals(
            "<p>See <a href=\"https://example.com/a\" rel=\"noopener noreferrer\">https://example.com/a</a>.</p>",
            subject.html("See https://example.com/a."),
        )
        // A bracket the address opened is its own to close; one the sentence opened is not.
        assertEquals(
            "<p>(<a href=\"https://example.com/A_(b)\" rel=\"noopener noreferrer\">https://example.com/A_(b)</a>)</p>",
            subject.html("(https://example.com/A_(b))"),
        )
        // Inside code an address is code, and nothing else.
        assertEquals("<p><code>https://example.com</code></p>", subject.html("`https://example.com`"))
    }
}

/** How a conversation is written out as a web page. */
class ConversationHtmlExporterTests {
    private val subject = ConversationHtmlExporter(
        ConversationHtmlExporter.Wording(
            userLabel = "You",
            assistantLabel = "Hearth",
            untitled = "New chat",
            sources = "Sources",
            picture = "Picture",
            pictureLeftOut = "Picture left out",
            date = { "on ${it / 1000}" },
            footer = { "Exported from Hearth $it" },
        ),
    )

    private fun user(text: String, images: List<String> = emptyList(), documents: List<AttachedDocument> = emptyList()) =
        Message(role = MessageRole.USER, text = text, images = images, documents = documents)

    private fun reply(text: String, sources: List<SearchSource> = emptyList(), images: List<String> = emptyList()) =
        Message(role = MessageRole.ASSISTANT, text = text, sources = sources, images = images)

    @Test
    fun `the page has the title, the date, each message under its speaker, and the footer`() {
        val conversation = Conversation(
            title = "Tea <b>& cake</b>",
            messages = listOf(
                user("Which *tea*?\nGreen?", documents = listOf(AttachedDocument(name = "menu \"a\".txt", text = "SECRET TEXT"))),
                reply("**Green.**"),
                reply(""),
            ),
            createdAt = 1_700_000_000_000,
        )

        val html = subject.html(conversation, MOMENT)

        assertTrue(html.startsWith("<!DOCTYPE html>\n<html>\n<head>\n<meta charset=\"utf-8\">"))
        assertTrue(html.endsWith("</body>\n</html>\n"))
        assertTrue("<title>Tea &lt;b&gt;&amp; cake&lt;/b&gt;</title>" in html)
        assertTrue(
            "<h1>Tea &lt;b&gt;&amp; cake&lt;/b&gt;</h1>\n<p class=\"date\"><time datetime=\"2023-11-14T22:13:20Z\">on 1700000000</time></p>" in html,
        )
        // The user's words are shown as written, a reply is laid out from its Markdown, and an empty reply is left out.
        val messages = listOf(
            "<main>",
            "<section class=\"message user\">",
            "<h2>You</h2>",
            "<p class=\"file\">menu &quot;a&quot;.txt</p>",
            "<p>Which *tea*?<br>",
            "Green?</p>",
            "</section>",
            "<section class=\"message assistant\">",
            "<h2>Hearth</h2>",
            "<p><strong>Green.</strong></p>",
            "</section>",
            "</main>",
        ).joinToString("\n")
        assertTrue(messages in html)
        assertTrue("<footer>\n<p>Exported from Hearth on 1800000000</p>\n</footer>" in html)
        assertFalse("SECRET TEXT" in html)
    }

    @Test
    fun `markup hidden behind a joining mark is escaped wherever the chat's words go`() {
        listOf("\u0600<img src=x>", "\"\u0301 onx=1").forEach { attack ->
            val source = SearchSource(title = attack, url = "https://docs.example/", snippet = "")
            val conversation = Conversation(
                title = attack,
                messages = listOf(
                    user(attack, documents = listOf(AttachedDocument(name = attack, text = ""))),
                    reply("$attack\n\n```$attack\ncode\n```\n\n| $attack |\n|---|\n| $attack |", sources = listOf(source)),
                ),
            )

            val html = subject.html(conversation, MOMENT)

            assertFalse("<img" in html, attack)
            assertFalse("\" onx=" in html || "\"\u0301 onx=" in html, attack)
            val body = html.substringAfterLast("</style>")
            assertFalse("\"" in OWN_ATTRIBUTE.replace(body, ""), attack)
            // Whatever is written between angle brackets is one of the page's own elements.
            val tags = Regex("</?([a-z0-9]+)").findAll(body).map { it.groupValues[1] }.toSet()
            assertTrue(OWN_ELEMENTS.containsAll(tags), (tags - OWN_ELEMENTS).toString())
        }
    }

    @Test
    fun `an attack written where an address or a picture goes is no address and no picture`() {
        val attack = "https://docs.example/\" onmouseover=\"x"
        val conversation = Conversation(
            messages = listOf(
                user("Look", images = listOf("AAAA\"><script>x</script>", "AA AA", "", "====")),
                reply("[here]($attack)", sources = listOf(SearchSource(title = "Docs", url = attack, snippet = ""))),
            ),
        )

        val html = subject.html(conversation, MOMENT)

        assertFalse("<script" in html)
        assertFalse("<img" in html)
        assertFalse("\" onmouseover=" in html)
        assertFalse("\"" in OWN_ATTRIBUTE.replace(html.substringAfterLast("</style>"), ""))
        assertTrue("<li>Docs</li>" in html)
    }

    @Test
    fun `the page runs no script and fetches nothing`() {
        val conversation = Conversation(messages = listOf(reply("![cat](https://example.com/cat.png) <script src=\"https://x.example/a.js\"></script>")))

        val html = subject.html(conversation, MOMENT)

        assertTrue("<title>New chat</title>" in html)
        assertTrue("content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'\"" in html)
        listOf("<script", "src=\"http", "url(", "@import", "<link").forEach { assertFalse(it in html, it) }
    }

    @Test
    fun `the versions set aside and what a model thought are left out`() {
        val other = ReplyVersion(text = "EARLIER ATTEMPT", thinking = "EARLIER THOUGHT")
        val shown = Message(role = MessageRole.ASSISTANT, text = "Shown reply", thinking = "PRIVATE THOUGHT", otherVersions = listOf(other), versionIndex = 1)
        val branch = MessageBranch(parentId = null, messages = listOf(user("SET ASIDE QUESTION")))
        val conversation = Conversation(messages = listOf(user("Asked"), shown), branches = listOf(branch))

        val html = subject.html(conversation, MOMENT)

        assertTrue("<p>Shown reply</p>" in html)
        listOf("EARLIER ATTEMPT", "EARLIER THOUGHT", "PRIVATE THOUGHT", "SET ASIDE QUESTION").forEach { assertFalse(it in html, it) }
    }

    @Test
    fun `sources are a numbered list of links, and one that is no web page is named without a link`() {
        val web = SearchSource(title = "Docs <1>", url = "https://docs.example/ps?a=1&b=2", snippet = "SNIPPET")
        val other = SearchSource(title = "Local", url = "javascript:alert(1)", snippet = "")
        val conversation = Conversation(messages = listOf(reply("Nothing.", sources = listOf(web, other))))

        val html = subject.html(conversation, MOMENT)

        val list = listOf(
            "<h3 class=\"sources\">Sources</h3>",
            "<ol class=\"sources\">",
            "<li><a href=\"https://docs.example/ps?a=1&amp;b=2\" rel=\"noopener noreferrer\">Docs &lt;1&gt;</a></li>",
            "<li>Local</li>",
            "</ol>",
        ).joinToString("\n")
        assertTrue(list in html)
        assertFalse("javascript:" in html)
        assertFalse("SNIPPET" in html)
    }

    @Test
    fun `pictures are written into the page until it holds as much as it may`() {
        val small = Base64.getEncoder().encodeToString(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
        val large = Base64.getEncoder().encodeToString(ByteArray(8 * 1024 * 1024))
        val conversation = Conversation(
            messages = listOf(
                user("Look", images = listOf(small, large)),
                // The second large picture would take the page past its budget; the small one after it still fits.
                reply("A *picture*", images = listOf(large, small)),
            ),
        )

        val html = subject.html(conversation, MOMENT)

        assertEquals(3, html.split("<figure><img alt=\"Picture\" src=\"data:image/jpeg;base64,/9j/2Q==\"></figure>").size)
        assertEquals(4, html.split("<img ").size)
        assertEquals(2, html.split("<p class=\"left-out\">Picture left out</p>").size)
        // The words beside a picture the app made are shown as written, as in the chat.
        assertTrue("<p>A *picture*</p>" in html)
        assertTrue(html.length < 25 * 1024 * 1024)
    }

    private companion object {
        const val MOMENT = 1_800_000_000_000

        /** Every quote the page holds besides its own opens or closes one of its own attributes. */
        val OWN_ATTRIBUTE = Regex("(class|charset|name|content|http-equiv|datetime|href|rel)=\"[^\"<>]*\"")

        /** Every element the page itself writes after its styles. */
        val OWN_ELEMENTS = setOf(
            "head", "body", "html", "header", "h1", "h2", "h3", "p", "time", "main", "section", "pre", "code", "div", "table", "thead", "tbody", "tr",
            "th", "td", "ol", "li", "a", "footer",
        )
    }
}

/** How a shared chat's file is named. */
class ExportFileNameTests {
    @Test
    fun `a title becomes a safe file name`() {
        listOf(
            "Trip to Rome" to "Trip to Rome",
            "a/b\\c:d" to "a b c d",
            "../../etc/passwd" to "etc passwd",
            ".hidden.file.html" to "hidden file html",
            "Plans 🎉 for 2027 – Zürich_東京" to "Plans for 2027 Zürich_東京",
            "  spaced \n out\t" to "spaced out",
            "" to "Chat",
            "🎉🔥" to "Chat",
            "..." to "Chat",
            // A mark that turns the direction of text, by which a name can be made to read as another kind of file.
            "fdp\u202Eexe" to "fdp exe",
            "nul\u0000l" to "nul l",
        ).forEach { (title, name) -> assertEquals(name, ExportFileName.stem(title, fallback = "Chat"), title) }
    }

    @Test
    fun `a slash joined to a letter before it is still taken out`() {
        // U+0D4E is a letter that joins what follows it into one character.
        assertEquals("a\u0D4E \u0D4E b", ExportFileName.stem("a\u0D4E/..\u0D4E/b", fallback = "Chat"))
        assertEquals("\u0D4E", ExportFileName.stem("\u0D4E/", fallback = "Chat"))
    }

    @Test
    fun `a long title in a script of many bytes to a character stays inside what a file name may hold`() {
        val title = "क्ष्म्य".repeat(80)

        val stem = ExportFileName.stem(title, fallback = "Chat")

        assertTrue(stem.toByteArray().size <= 200)
        assertTrue(stem.toByteArray().size > 150)
        assertTrue(title.startsWith(stem))
    }

    @Test
    fun `a long title of characters beyond the basic plane is cut between two of them, never through one`() {
        // Each of these letters is two code units and four bytes.
        val stem = ExportFileName.stem("\uD835\uDC9C".repeat(80), fallback = "Chat")

        assertEquals("\uD835\uDC9C".repeat(30), stem)
        assertTrue(stem.toByteArray().size <= 200)
    }

    @Test
    fun `a very long title is cut, and does not end in a space`() {
        val stem = ExportFileName.stem("word ".repeat(100), fallback = "Chat")

        assertEquals(59, stem.length)
        assertTrue(stem.endsWith("word"))
    }
}
