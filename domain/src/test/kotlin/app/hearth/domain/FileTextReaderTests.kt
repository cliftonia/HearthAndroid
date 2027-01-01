package app.hearth.domain

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** Reading the bytes of a picked file as text: which encoding they are in, what is not text, and how long a text may be. */
class FileTextReaderTests {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun read(bytes: ByteArray, isWebPage: Boolean = false): String? = (FileTextReader.text(bytes, isWebPage) as? FileText.Read)?.text

    private fun refusal(bytes: ByteArray): FileRefusalKind? = (FileTextReader.text(bytes) as? FileText.Refused)?.kind

    // Encodings

    @Test
    fun `a byte-order mark decides the encoding, and is not part of the text`() {
        assertEquals("né", read(bytes(0xEF, 0xBB, 0xBF) + "né".toByteArray()))
        assertEquals("hi", read(bytes(0xFF, 0xFE, 'h'.code, 0, 'i'.code, 0)))
        assertEquals("hi", read(bytes(0xFE, 0xFF, 0, 'h'.code, 0, 'i'.code)))
        assertEquals("hi", read(bytes(0xFF, 0xFE, 0, 0, 'h'.code, 0, 0, 0, 'i'.code, 0, 0, 0)))
        assertEquals("hi", read(bytes(0, 0, 0xFE, 0xFF, 0, 0, 0, 'h'.code, 0, 0, 0, 'i'.code)))
    }

    @Test
    fun `bytes that are not in the encoding their mark names are refused`() {
        assertEquals(FileRefusalKind.NOT_TEXT, refusal(bytes(0xEF, 0xBB, 0xBF, 'a'.code, 0xFF)))
        // Half a character of UTF-16.
        assertEquals(FileRefusalKind.NOT_TEXT, refusal(bytes(0xFF, 0xFE, 'h'.code, 0, 'i'.code)))
    }

    @Test
    fun `UTF-16 without a mark is known by its NULs, all in one place of each pair`() {
        assertEquals("hello", read("hello".toByteArray(Charsets.UTF_16LE)))
        assertEquals("hello", read("hello".toByteArray(Charsets.UTF_16BE)))
        // Fewer than four pairs in ten have a NUL: not taken for UTF-16, and a NUL is then not text.
        val sparse = "中文中文中文中a".toByteArray(Charsets.UTF_16LE)
        assertEquals(FileRefusalKind.NOT_TEXT, refusal(sparse))
        // NULs in both places, and an odd number of bytes, are neither.
        assertEquals(FileRefusalKind.NOT_TEXT, refusal(bytes('a'.code, 0, 0, 'b'.code)))
        assertEquals(FileRefusalKind.NOT_TEXT, refusal(bytes('a'.code, 0, 'b'.code)))
    }

    @Test
    fun `a NUL, or more than a tenth control characters, is not a text file`() {
        assertEquals(FileRefusalKind.NOT_TEXT, refusal("abc".toByteArray() + bytes(0) + "defgh".toByteArray()))
        assertEquals(FileRefusalKind.NOT_TEXT, refusal(bytes(1, 2) + "abcdefgh".toByteArray() + bytes(3, 4, 'x'.code)))
        // One in ten exactly is still text, and tabs, line breaks and form feeds are not counted at all.
        assertEquals("\u0001abcdefghi", read(bytes(1) + "abcdefghi".toByteArray()))
        assertEquals("a\t\n\u000C\n\ta", read("a\t\n\u000C\r\ta".toByteArray()))
    }

    @Test
    fun `a few bytes that are not UTF-8 among characters that are become marks`() {
        val text = "é".repeat(100).toByteArray()
        assertEquals("é".repeat(100) + "\uFFFD\uFFFD", read(text + bytes(0xFF, 0xC3)))
        // One invalid byte in a hundred at most: three in two hundred and three are too many.
        assertEquals(FileRefusalKind.NOT_TEXT, refusal(text + bytes(0xFF, 0xFF, 0xFF)))
    }

    @Test
    fun `what is too long, a surrogate or past the last character is not UTF-8`() {
        val filler = "é".repeat(400).toByteArray()
        val malformed = listOf(
            bytes(0xC0, 0xAF),
            bytes(0xE0, 0x80, 0xAF),
            bytes(0xED, 0xA0, 0x80),
            bytes(0xF4, 0x90, 0x80, 0x80),
            bytes(0xF5, 0x80, 0x80, 0x80),
        )
        malformed.forEach { sequence ->
            val read = read(filler + sequence)
            assertEquals("é".repeat(400) + "\uFFFD".repeat(sequence.size), read)
        }
        assertEquals("é".repeat(400) + "\uD83D\uDE42", read(filler + "🙂".toByteArray()))
    }

    @Test
    fun `bytes with nothing of UTF-8 about them are an older text file's`() {
        // Windows-1252: a curly quote, an e acute.
        assertEquals("\u201Ccaf\u00E9\u201D", read(bytes(0x93, 'c'.code, 'a'.code, 'f'.code, 0xE9, 0x94)))
    }

    @Test
    fun `the five bytes Windows-1252 gives no character are the controls of their own numbers, on every device`() {
        // Decoders differ over these: one refuses them, which made the whole file Latin-1, and another passes them.
        // Here they are spelled out, so the euro sign beside them is a euro sign whichever device reads the file.
        val read = read("price ".toByteArray() + bytes(0x80, 0x81, 0x8D, 0x8F, 0x90, 0x9D) + " caf".toByteArray() + bytes(0xE9))
        assertEquals("price \u20AC\u0081\u008D\u008F\u0090\u009D caf\u00E9", read)
    }

    @Test
    fun `every byte from 0x80 to 0x9F that Windows-1252 has a character for is that character`() {
        val defined = (0x80..0x9F).filter { it !in setOf(0x81, 0x8D, 0x8F, 0x90, 0x9D) }
        val expected = String(ByteArray(defined.size) { defined[it].toByte() }, charset("windows-1252"))
        assertEquals("a${expected}z", read(bytes('a'.code) + ByteArray(defined.size) { defined[it].toByte() } + bytes('z'.code)))
    }

    @Test
    fun `an older text file with one pair of bytes that happens to be UTF-8 is refused`() {
        // The rule both apps keep, and a known limit of it: a file in Windows-1252 with many accented letters, in
        // which one É before a no-break space (C9 A0) reads as a character of UTF-8. With a character of UTF-8
        // in it the file is taken for UTF-8, and then far more than one byte in a hundred is out of place.
        val accented = bytes('c'.code, 'a'.code, 'f'.code, 0xE9, ' '.code)
        val file = (1..40).fold(ByteArray(0)) { all, _ -> all + accented } + bytes(0xC9, 0xA0)
        assertEquals(FileRefusalKind.NOT_TEXT, refusal(file))
        // Without the pair it is read as the older text file it is.
        assertEquals("café ".repeat(40).trim(), read((1..40).fold(ByteArray(0)) { all, _ -> all + accented }))
    }

    // What is kept

    @Test
    fun `every line ends in a line feed`() {
        assertEquals("a\nb\nc\n\nd", read("a\r\nb\rc\n\r\nd".toByteArray()))
    }

    @Test
    fun `the blank space round a text is trimmed as the iPhone app trims it, before it is counted`() {
        // Tabs, every line break, form feeds, U+0085, no-break and other spaces go; what is inside stays.
        assertEquals("a \n b", read("\uFEFF \t\r\n\u000B\u000C\u0085\u00A0\u2003\u2028a \r\n b\u3000\u2029\n ".toByteArray()))
        // Not trimmed there, so not here: the separators from U+001C to U+001F, and a zero-width space.
        assertEquals("\u001Cabcdefghijklmnop\u200B", read(" \u001Cabcdefghijklmnop\u200B ".toByteArray()))
        assertEquals("a", (FileTextReader.checked("\r\n a \r") as FileText.Read).text)
        // Five million characters with blank space round them are five million characters.
        val most = "a".repeat(FileTextReader.MAXIMUM_LENGTH)
        assertEquals(most.length, read(("\n\n" + most + " \r\n".repeat(1000)).toByteArray())?.length)
        assertEquals(FileRefusalKind.TOO_LONG, refusal(("\n\n" + most + " \r\n".repeat(1000) + "b").toByteArray()))
    }

    @Test
    fun `a text too long is refused in whichever encoding it is found to be`() {
        val long = "é".repeat(FileTextReader.MAXIMUM_LENGTH + 1)
        assertEquals(FileRefusalKind.TOO_LONG, refusal(long.toByteArray()))
        assertEquals(FileRefusalKind.TOO_LONG, refusal(long.toByteArray(Charsets.ISO_8859_1)))
        assertEquals(FileRefusalKind.TOO_LONG, refusal(bytes(0xFF, 0xFE) + long.toByteArray(Charsets.UTF_16LE)))
        // What follows the last character kept still decides what the bytes are: not text, where it is not text.
        assertEquals(FileRefusalKind.NOT_TEXT, refusal(long.toByteArray() + ByteArray(long.length / 10) { 0xFF.toByte() }))
        assertEquals(FileRefusalKind.NOT_TEXT, refusal(bytes(0xFF, 0xFE) + long.toByteArray(Charsets.UTF_16LE) + bytes(0x00, 0xD8)))
    }

    @Test
    fun `a PDF is refused for its size alone past a hundred megabytes, and opened when its size is not told`() {
        assertFalse(FileTextReader.isPdfTooLarge(null))
        assertFalse(FileTextReader.isPdfTooLarge(100L * 1024 * 1024))
        assertTrue(FileTextReader.isPdfTooLarge(100L * 1024 * 1024 + 1))
    }

    @Test
    fun `a file of blank space is empty`() {
        assertEquals(FileRefusalKind.EMPTY, refusal(" \r\n\t ".toByteArray()))
        assertEquals(FileRefusalKind.EMPTY, refusal(ByteArray(0)))
    }

    @Test
    fun `a text may hold five million characters, each counted whole, and no more`() {
        val most = "a".repeat(FileTextReader.MAXIMUM_LENGTH - 1)
        assertEquals(FileTextReader.MAXIMUM_LENGTH + 1, (read((most + "🙂").toByteArray()))?.length)
        assertEquals(FileRefusalKind.TOO_LONG, refusal((most + "ab").toByteArray()))
    }

    @Test
    fun `a web page is read as its words`() {
        val read = read("<html><head><script>var a = 1;</script></head><body><p>Four beds.</p><p>Sandy loam.</p></body></html>".toByteArray(), isWebPage = true)
        assertEquals(listOf("Four beds.", "Sandy loam."), read?.lines()?.filter { it.isNotBlank() })
    }

    // Pages

    @Test
    fun `the pages of a PDF are trimmed, each followed by a form feed, and joined by line breaks`() {
        val pages = listOf("  One\r\nmore \n", "", "Th\u000Cree")
        val text = (FileTextReader.pagedText(pages.size) { pages[it] } as FileText.Read).text
        assertEquals("One\nmore\u000C\n\u000C\nThree\u000C", text)
        assertEquals(3, DocumentPages.pageCount(text))
        assertNull(DocumentPages.pageCount("No pages here."))
    }

    @Test
    fun `a PDF with no text on any page is scanned, and one with no pages cannot be read`() {
        assertEquals(FileText.Refused(FileRefusalKind.SCANNED), FileTextReader.pagedText(3) { " \n" })
        assertEquals(FileText.Refused(FileRefusalKind.UNREADABLE), FileTextReader.pagedText(0) { "" })
    }

    @Test
    fun `a PDF is read no further once it holds more than a file may`() {
        val page = "a".repeat(999_999)
        var asked = 0
        // Five pages of a million characters with their form feeds, and the four breaks between them, are four over.
        val whole = FileTextReader.pagedText(5) { page.dropLast(if (it == 4) 4 else 0) }
        assertEquals(FileTextReader.MAXIMUM_LENGTH, (whole as FileText.Read).text.length)
        val read = FileTextReader.pagedText(50) {
            asked += 1
            page
        }
        assertEquals(FileText.Refused(FileRefusalKind.TOO_LONG), read)
        assertEquals(5, asked)
    }
}
