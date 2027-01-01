package app.hearth.domain

import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.measureTime
import org.junit.Test

/** The passages of a reference file: how they are cut, the page each begins on, and what is kept of the file. */
class DocumentPassageTests {
    /** The cutting as it was first written, a line at a time with what is left copied each time: slow, and right. */
    private fun reference(text: String, passageLength: Int): List<String> {
        val passages = mutableListOf<String>()
        var current = ""
        val breaks = Regex("(?<!\r)\n").findAll(text).map { it.range.first }.toList()
        val lines = (listOf(0) + breaks).zip(breaks + listOf(text.length)).map { (start, end) -> text.substring(start, end) }
        for (line in lines) {
            var rest = line
            while (rest.isNotEmpty()) {
                val room = passageLength - current.length
                if (rest.length <= room) {
                    current += rest
                    rest = ""
                } else if (current.isNotEmpty()) {
                    passages += current
                    current = ""
                } else {
                    val cut = rest.clipped(passageLength).ifEmpty { rest.take(2) }
                    passages += cut
                    rest = rest.substring(cut.length)
                }
            }
        }
        if (current.isNotEmpty()) passages += current
        return passages
    }

    @Test
    fun `the cutting gives what it always gave, whatever the text`() {
        val random = Random(7)
        val pieces = listOf("a", "word ", "\n", "\r\n", "\r", "🙂", "é", "\u000C", "long".repeat(9), "\n\n")
        repeat(300) {
            val text = (0 until random.nextInt(60)).joinToString("") { pieces[random.nextInt(pieces.size)] }
            val length = random.nextInt(1, 24)
            assertEquals(reference(text, length), PassageFinder(passageLength = length).passages(text), "length $length")
        }
    }

    @Test
    fun `one line of a million characters is cut without going over it again for each passage`() {
        val line = "0123456789".repeat(100_000)
        lateinit var passages: List<String>
        val taken = measureTime { passages = PassageFinder().passages(line) }
        assertEquals(834, passages.size)
        assertEquals(line, passages.joinToString(""))
        assertTrue(taken.inWholeMilliseconds < 2_000, "took $taken")
    }

    @Test
    fun `a passage is on the page its first word is on, and none is past the last page`() {
        val passages = listOf("One\u000C\nTwo", " more of two\u000C", "\n\u000C\nFour\u000C", "\n")
        assertEquals(listOf(1, 2, 4, 4), DocumentPages.pages(passages))
        assertEquals(listOf(null, null), DocumentPages.pages(listOf("No", " pages")))
    }

    @Test
    fun `the passages of a file are numbered from one and know their pages`() {
        val text = DocumentPages.text(listOf("a".repeat(1500), "b".repeat(100)))
        val passages = DocumentPassage.all(AttachedDocument(name = "book.pdf", text = text))
        assertEquals(listOf(1, 2), passages.map { it.ordinal })
        assertEquals(listOf(1, 1), passages.map { it.page })
        assertEquals(text, passages.joinToString("") { it.text })
        assertTrue(passages.all { it.name == "book.pdf" })
    }

    @Test
    fun `what is kept of a file is its length, its words, its pages and what its text comes to`() {
        val file = AttachedDocument(name = "notes.txt", text = "Four raised\n beds.")
        val record = ProjectDocument.describing(file)
        assertEquals(ProjectDocument(file.id, "notes.txt", 18, 3, null, MeaningIndex.fingerprint(file.text)), record)
        assertEquals(2, ProjectDocument.describing(file.copy(text = "One\u000C\nTwo\u000C")).pageCount)
        // FNV-1a of the text's UTF-8, in 64 bits: the published value for "a".
        assertEquals(0xaf63dc4c8601ec8cUL.toLong(), MeaningIndex.fingerprint("a"))
    }

    @Test
    fun `a cited passage is found again in its file, and not in one that has changed`() {
        val text = "First line.\n" + "x".repeat(1180) + "\nThe  second\tpassage begins here."
        val second = DocumentPassage.all(AttachedDocument(name = "notes.txt", text = text))[1]
        val source = DocumentSource.citing(4, second)
        assertEquals("The second passage begins here.", source.excerpt)
        assertEquals("The  second\tpassage begins here.", source.passage(text))
        assertNull(source.passage("Another file altogether."))
        assertNull(source.passage(text.replace("second", "third")))
        assertEquals(200, DocumentSource.citing(1, second.copy(text = "🙂".repeat(300))).excerpt.codePointCount(0, 400))
    }
}
