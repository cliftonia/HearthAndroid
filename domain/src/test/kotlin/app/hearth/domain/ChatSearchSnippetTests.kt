package app.hearth.domain

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/** The line of a message shown beneath a chat that a search found, and the places marked in it. */
class ChatSearchSnippetTests {
    private val filler = "lorem ipsum dolor sit amet ".repeat(20)

    /** The parts of a line that stand out. */
    private fun emphasised(snippet: ChatSearchSnippet): List<String> = snippet.emphasis.map { snippet.text.substring(it) }

    @Test
    fun `a message is shown from its start when the match is near it, with a word at its very start or end marked`() {
        val start = ChatSearchSnippet.matching("Tomatoes need\n\n  sun.", listOf("tomato"))
        val end = ChatSearchSnippet.matching("They need sun", listOf("sun"))

        assertEquals("Tomatoes need sun.", start.text)
        assertEquals(listOf(0 until 8), start.emphasis)
        assertEquals("They need sun", end.text)
        assertEquals(listOf(10 until 13), end.emphasis)
    }

    @Test
    fun `even a short message is shown from just before the match, without Markdown's marks`() {
        val reply = "**Whispers of the Brew** Warm tea is a soothing habit for the evening."
        val snippet = ChatSearchSnippet.matching(reply, listOf("soothing", "habit"))
        val listed = ChatSearchSnippet.matching("## Plan\n- **Water** the `tomato_bed` [daily](https://x.example/a) | ok", listOf("daily"))

        assertEquals("…tea is a soothing habit for the evening.", snippet.text)
        assertEquals(listOf("soothing", "habit"), emphasised(snippet))
        assertEquals("…tomato_bed daily ok", listed.text)
        assertEquals(listOf("daily"), emphasised(listed))
    }

    @Test
    fun `Markdown's marks are taken out and the words kept`() {
        val markdown = "# Title\n\n- one *two* __three__ ~~four~~\n> `snake_case` [link](https://x.example)\n\n| a | b |\n|---|:-:|\n```swift\nlet x = 1\n```"

        assertEquals("Title one two three four snake_case link a b let x = 1", MarkdownPlainText.plain(markdown).collapsingWhitespace)
        assertEquals("a b c", " a\u00A0\n b\t\u2028c ".collapsingWhitespace)
    }

    @Test
    fun `a long message is shown from just before the first matching word, between whole words`() {
        val snippet = ChatSearchSnippet.matching(filler + "the quince tree and another quince " + filler, listOf("quince"))

        assertTrue(snippet.text.startsWith("…amet the quince tree and another quince lorem ipsum"))
        assertTrue(listOf(" ipsum…", " dolor…", " sit…", " amet…", " lorem…").any { snippet.text.endsWith(it) })
        assertTrue(snippet.text.length <= ChatSearchSnippet.LENGTH + 2)
        assertEquals(listOf("quince", "quince"), emphasised(snippet))
    }

    @Test
    fun `a match at the very end or the very start of a long message is shown`() {
        val end = ChatSearchSnippet.matching(filler + "quince", listOf("quince"))
        val start = ChatSearchSnippet.matching("Quince $filler", listOf("quince"))

        assertEquals("…sit amet quince", end.text)
        assertEquals(listOf("quince"), emphasised(end))
        assertTrue(start.text.startsWith("Quince lorem") && start.text.endsWith(ChatSearchSnippet.ELLIPSIS))
        assertEquals(listOf(0 until 6), start.emphasis)
    }

    @Test
    fun `a word longer than the line is cut rather than left out, and a message without the words shows its beginning`() {
        val endless = "a".repeat(300)
        val cut = ChatSearchSnippet.matching("See $endless there", listOf("aaa"))
        val plain = ChatSearchSnippet.matching("lorem ipsum ".repeat(30), listOf("quince"))

        assertEquals("See " + "a".repeat(ChatSearchSnippet.LENGTH - 4) + ChatSearchSnippet.ELLIPSIS, cut.text)
        assertEquals(listOf(4 until ChatSearchSnippet.LENGTH), cut.emphasis)
        assertTrue(plain.text.startsWith("lorem ipsum") && plain.text.endsWith("…") && plain.emphasis.isEmpty())
    }

    @Test
    fun `the marks stay on the words where comparing changes how long a word is, or the message begins with nothing to see`() {
        val terms = ChatSearchWords.terms("straße İSTANBUL", 8)
        val folded = ChatSearchSnippet.matching("Die Straße nach İstanbul", terms)
        val unseen = ChatSearchSnippet.matching("\u200BTomatoes need sun ", listOf("tomato"))

        assertEquals(listOf("Straße", "İstanbul"), emphasised(folded))
        assertEquals(listOf("nach İ"), emphasised(ChatSearchSnippet.containing("Die Straße nach İstanbul", "nach i")))
        assertEquals(listOf("ß"), emphasised(ChatSearchSnippet.containing("Die Straße nach İstanbul", "SS")))
        assertEquals("\u200BTomatoes need sun", unseen.text)
        assertEquals(listOf("Tomatoes"), emphasised(unseen))
    }

    @Test
    fun `what was typed as it stands is marked wherever the line holds it, an accent written apart with its letter`() {
        val twice = ChatSearchSnippet.containing("Automatic tomatoes, automatically.", "omat")
        val apart = ChatSearchSnippet.containing("Un cafe\u0301 noir", "CAFE")
        val late = ChatSearchSnippet.containing(filler + "a tomato " + filler + "tomato", "omat")

        assertEquals(listOf(3 until 7, 11 until 15, 23 until 27), twice.emphasis)
        // The line is written with each letter and its accent as one, and the whole of the letter is marked.
        assertEquals("Un café noir", apart.text)
        assertEquals(listOf("café"), emphasised(apart))
        // Only the places in the part shown are marked.
        assertEquals(listOf("omat"), emphasised(late))
        assertTrue(ChatSearchSnippet.containing("Tomatoes.", "zebra").emphasis.isEmpty())
    }

    @Test
    fun `places count UTF-16 units, and no character that takes two of them is cut in half`() {
        // U+1D4B3 is a letter beyond the basic plane, and the tomato an emoji there: each takes two units.
        val letters = ChatSearchSnippet.matching("🍅🍅 \uD835\uDCB3\uD835\uDCB3 ripe tomatoes", listOf("ripe", "\uD835\uDCB3\uD835\uDCB3"))
        val long = ChatSearchSnippet.matching("🍅".repeat(200) + " quince", listOf("pear"))
        val led = ChatSearchSnippet.matching("x ".repeat(30) + "🍅".repeat(12) + " quince", listOf("quince"))

        assertEquals(listOf(5 until 9, 10 until 14), letters.emphasis)
        assertEquals(listOf("\uD835\uDCB3\uD835\uDCB3", "ripe"), emphasised(letters))
        // A hundred and twenty characters as a reader counts them, each of two units.
        assertEquals("🍅".repeat(ChatSearchSnippet.LENGTH) + ChatSearchSnippet.ELLIPSIS, long.text)
        // Twelve characters back from the match fall among the tomatoes, so the line begins at the match's own word.
        assertEquals("…quince", led.text)
        assertEquals(listOf(1 until 7), led.emphasis)
    }

    @Test
    fun `the line never ends between a letter and the accent written on it`() {
        val accented = "e\u0323\u0301".repeat(200)

        val snippet = ChatSearchSnippet.containing("$accented quince", "zebra")

        // Composed, each letter is two units: the letter with its dot, and the accent that has nowhere to go.
        assertEquals("\u1EB9\u0301".repeat(ChatSearchSnippet.LENGTH) + ChatSearchSnippet.ELLIPSIS, snippet.text)
    }

    @Test(timeout = 5_000)
    fun `a table's rule and a rule across the page are taken out, whatever their length, and other dashes are kept`() {
        val ruled = listOf("---", "  |---|:--:|", "| --- | --- |", "- ---", ":-- | ---", "-".repeat(19_000))
        ruled.forEach { assertEquals("a\n\nb", MarkdownPlainText.plain("a\n$it\nb"), it) }
        val kept = listOf("--", "a ---", "--- a", "| -- | -- |", "-- -- --")
        kept.forEach { assertEquals(it.replace("|", " "), MarkdownPlainText.plain(it), it) }
        // A long line of dashes that ends in a word is no rule, and is read as quickly as any other line.
        val dashes = "-".repeat(19_000) + " x"
        assertEquals(dashes, MarkdownPlainText.plain(dashes))
    }

    @Test
    fun `a letter that is compared as two is marked once, not once for each`() {
        val snippet = ChatSearchSnippet.containing("Die Straße ist naß.", "s")

        assertEquals(listOf("S", "ß", "s", "ß"), emphasised(snippet))
        assertEquals(listOf("ß", "ß"), emphasised(ChatSearchSnippet.containing("Die Straße ist naß.", "ss")))
    }

    @Test(timeout = 2_000)
    fun `the line of a message made to be slow is found as quickly as any other`() {
        for (piece in listOf("\n", "\n ", "![", "[x](", "[](", "[", "_", "a_")) {
            val message = piece.repeat(200_000)

            val matching = ChatSearchSnippet.matching(message, listOf("quince"))
            val containing = ChatSearchSnippet.containing(message, piece.collapsingWhitespace.ifEmpty { "quince" })

            assertTrue(matching.text.length <= ChatSearchSnippet.LENGTH + 2, piece)
            assertTrue(containing.text.length <= ChatSearchSnippet.LENGTH + 2, piece)
        }
    }
}
