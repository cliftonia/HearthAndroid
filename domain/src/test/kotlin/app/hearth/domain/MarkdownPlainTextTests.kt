package app.hearth.domain

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

/** A message's words without Markdown's marks: what is kept, how much is read, and how long it takes. */
class MarkdownPlainTextTests {
    /** What makes a pattern that gives back what it took try every place against every other. */
    private val hostile = listOf("\n", "\n ", "![", "[x](", "[](", "[", "_", "a_", "# ", "- ", "> ", "| ", "`", "[a](b")

    @Test
    fun `ordinary Markdown shows the words it always did`() {
        val shown = mapOf(
            "# Title\n## Sub  title\n###### Six" to "Title\nSub  title\nSix",
            "- one\n* two\n+ three\n  - nested\n\t> quoted" to "one\ntwo\nthree\nnested\nquoted",
            "#\n-\n>" to "\n\n",
            "#hashtag -5 *starred* >b" to "#hashtag -5 starred >b",
            "a\n\n\n- b\n\n# c\r\n- d" to "a\n\n\nb\n\nc\r\nd",
            "[link](https://x.example/a) and ![a picture](https://x.example/p.png \"title\")" to "link and a picture",
            "[](https://x.example) [words] (apart) [open](never closed" to " [words] (apart) [open](never closed",
            "```kotlin\nval x = 1\n```" to " \nval x = 1\n ",
            "snake_case _stressed_ __strong__ ~~struck~~ `code`" to "snake_case stressed strong struck code",
        )

        shown.forEach { (markdown, plain) -> assertEquals(plain, MarkdownPlainText.plain(markdown), markdown) }
    }

    @Test
    fun `a link keeps its words whatever stands before it, and an address too long to be one is left as written`() {
        val address = "a".repeat(2_000)

        assertEquals("[[[[words", MarkdownPlainText.plain("[[[[[words](https://x.example)"))
        assertEquals("words", MarkdownPlainText.plain("[words]($address)"))
        assertEquals("[words](a$address)", MarkdownPlainText.plain("[words](a$address)"))
    }

    @Test(timeout = 2_000)
    fun `text made to be slow is read as quickly as any other, however often it is repeated`() {
        for (piece in hostile) {
            val plain = MarkdownPlainText.plain(piece.repeat(200_000))

            assertTrue(plain.length <= MarkdownPlainText.MAXIMUM_LENGTH, piece)
        }
    }

    @Test(timeout = 2_000)
    fun `only the beginning of a very long text is read, and never half a character of it`() {
        val limit = MarkdownPlainText.MAXIMUM_LENGTH

        assertEquals("x".repeat(limit), MarkdownPlainText.plain("x".repeat(limit) + " **tail**"))
        assertEquals("x".repeat(limit - 1), MarkdownPlainText.plain("x".repeat(limit - 1) + "*tail"))
        // Each face is one character of two UTF-16 units: all of the last one read is there.
        assertEquals("😀".repeat(limit), MarkdownPlainText.plain("😀".repeat(limit + 1)))
        // Runs that Android's regex engine goes a level deeper into for every character are never met whole.
        for (run in listOf("_", " ", "\n", "-", "#")) assertTrue(MarkdownPlainText.plain(run.repeat(2_000_000)).length <= limit, run)
    }
}
