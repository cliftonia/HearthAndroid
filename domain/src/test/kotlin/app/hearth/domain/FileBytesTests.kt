package app.hearth.domain

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** Taking in the bytes of a picked file: no further than it may be long, whatever was said of its size. */
class FileBytesTests {
    private val bytes = ByteArray(200_000) { (it % 251).toByte() }

    @Test
    fun `the bytes are the file's, whether its size was told rightly, wrongly or not at all`() {
        listOf<Long?>(null, bytes.size.toLong(), 10, bytes.size + 500L, 0, -1, Long.MAX_VALUE).forEach { expected ->
            assertContentEquals(bytes, FileBytes.read(ByteArrayInputStream(bytes), 1_000_000, expected), "said to be $expected")
        }
        assertContentEquals(ByteArray(0), FileBytes.read(ByteArrayInputStream(ByteArray(0)), 10, 0))
    }

    @Test
    fun `a file with more bytes than it may have is not read, however small it was said to be`() {
        assertContentEquals(bytes, FileBytes.read(ByteArrayInputStream(bytes), bytes.size, null))
        listOf<Long?>(null, 5, bytes.size - 1L, bytes.size.toLong()).forEach { expected ->
            assertNull(FileBytes.read(ByteArrayInputStream(bytes), bytes.size - 1, expected), "said to be $expected")
        }
    }

    @Test
    fun `a copy stops at the limit, with no more than the limit written`() {
        val whole = ByteArrayOutputStream()
        assertTrue(FileBytes.copy(ByteArrayInputStream(bytes), whole, bytes.size.toLong()))
        assertContentEquals(bytes, whole.toByteArray())

        val cut = ByteArrayOutputStream()
        var asked = 0
        assertFalse(FileBytes.copy(ByteArrayInputStream(bytes), cut, bytes.size - 1L) { asked += 1 })
        assertTrue(cut.size() < bytes.size)
        assertTrue(asked > 1)
    }

    @Test
    fun `a text's fingerprint is that of its UTF-8, worked without writing it out`() {
        fun written(text: String) =
            text.toByteArray(Charsets.UTF_8).fold(0xcbf29ce484222325uL.toLong()) { hash, byte -> (hash xor (byte.toLong() and 0xff)) * 0x100000001b3L }
        // One, two, three and four bytes to a character, and halves of a pair on their own.
        listOf("", "a", "né", "\u007F\u0080\u07FF\u0800\uFFFF", "中文 🙂 \uD83D\uDE42", "\uD83D", "a\uDE42b", "\uDE42\uD83D").forEach { text ->
            assertEquals(written(text), MeaningIndex.fingerprint(text), text.map { it.code }.toString())
        }
    }
}
