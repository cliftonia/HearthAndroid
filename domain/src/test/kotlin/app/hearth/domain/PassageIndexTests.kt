package app.hearth.domain

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** The index of what the passages of reference files mean: what it keeps, what it finds, and its file. */
class PassageIndexTests {
    private val first = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    private val second = UUID.fromString("00000000-0000-0000-0000-00000000000b")
    private val server = MeaningIndex.fingerprint("https://made-up-server.example")

    private fun vectors(vararg rows: FloatArray): ByteArray = rows.fold(ByteArray(0)) { all, row -> all + checkNotNull(MeaningIndex.stored(row)) }

    private fun index() = PassageIndex("made-up-embedder", server)

    private fun passage(file: String, ordinal: Int, length: Int) = DocumentPassage(file, "$file.txt", ordinal, null, "x".repeat(length))

    // Keeping

    @Test
    fun `a file is whole once every passage has a vector, at the fingerprint it was read at`() {
        val index = index()
        assertTrue(index.set(PassageIndex.File(7, 2, vectors(floatArrayOf(1f, 0f))), first, 2))
        assertEquals(1, index.readCount(first, 7))
        assertFalse(index.isWhole(first, 7))
        assertTrue(index.set(PassageIndex.File(7, 2, vectors(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f))), first, 2))
        assertTrue(index.isWhole(first, 7))
        assertEquals(0, index.readCount(first, 8))
        assertFalse(index.isWhole(first, 8))
        // A file with no passages is whole with nothing read, and one never heard of is not.
        assertTrue(index.set(PassageIndex.File(1, 0, ByteArray(0)), second, 0))
        assertTrue(index.isWhole(second, 1))
        assertFalse(index.isWhole(UUID.randomUUID(), 1))
    }

    @Test
    fun `vectors of another length, or more of them than passages, are not taken in`() {
        val index = index()
        assertTrue(index.set(PassageIndex.File(7, 1, ByteArray(3)), first, 3))
        assertFalse(index.set(PassageIndex.File(7, 1, ByteArray(4)), second, 4))
        assertFalse(index.set(PassageIndex.File(7, 1, ByteArray(6)), second, 3))
        assertFalse(index.set(PassageIndex.File(7, 2, ByteArray(4)), second, 3))
        assertNull(index.files[second])
    }

    @Test
    fun `files are let go of one at a time or all but some`() {
        val index = index()
        index.set(PassageIndex.File(1, 1, ByteArray(2)), first, 2)
        index.set(PassageIndex.File(1, 1, ByteArray(2)), second, 2)
        assertFalse(index.keepOnly(setOf(first, second)))
        assertTrue(index.keepOnly(setOf(second)))
        assertEquals(setOf(second), index.files.keys)
        assertTrue(index.remove(second))
        assertFalse(index.remove(second))
    }

    // Finding

    @Test
    fun `the nearest passages come first, those at or under the floor not at all`() {
        val index = index()
        index.set(PassageIndex.File(1, 3, vectors(floatArrayOf(1f, 0f), floatArrayOf(1f, 1f), floatArrayOf(0.1f, 1f))), first, 2)
        index.set(PassageIndex.File(1, 1, vectors(floatArrayOf(0f, 1f))), second, 2)
        val hits = index.nearest(floatArrayOf(2f, 0f), listOf(first, second))
        assertEquals(listOf(first to 0, first to 1), hits.map { it.documentId to it.place })
        assertTrue(hits[0].score > 0.99f && hits[1].score in 0.69f..0.72f)
        assertTrue(index.nearest(floatArrayOf(1f, 0f, 0f), listOf(first)).isEmpty())
        assertTrue(index.nearest(floatArrayOf(1f, 0f), listOf(second)).isEmpty())
    }

    @Test
    fun `passages that score alike come in the order of their files and places, and no more than asked for`() {
        val index = index()
        index.set(PassageIndex.File(1, 2, vectors(floatArrayOf(1f, 0f), floatArrayOf(1f, 0f))), second, 2)
        index.set(PassageIndex.File(1, 2, vectors(floatArrayOf(1f, 0f), floatArrayOf(1f, 0f))), first, 2)
        val hits = index.nearest(floatArrayOf(1f, 0f), listOf(second, first), limit = 3)
        assertEquals(listOf(first to 0, first to 1, second to 0), hits.map { it.documentId to it.place })
        assertEquals(200, PassageIndex.CANDIDATE_LIMIT)
    }

    @Test
    fun `passages are fitted best first, and one too long for the room left is passed over`() {
        val chosen = PassageIndex.fit(listOf(passage("a", 1, 600), passage("a", 2, 500), passage("a", 3, 400)), allowance = 1000)
        assertEquals(listOf(1, 3), chosen.map { it.ordinal })
    }

    @Test
    fun `no file takes more than half while another has passages, and what is left goes to those passed over`() {
        val candidates = listOf(passage("a", 1, 400), passage("a", 2, 400), passage("a", 3, 300), passage("b", 1, 100))
        val chosen = PassageIndex.fit(candidates, allowance = 1000)
        // The second of "a" would take it past its half; it is given the room left once "b" has had its turn.
        assertEquals(listOf("a" to 1, "b" to 1, "a" to 2), chosen.map { it.documentId to it.ordinal })
        assertEquals(30_000, PromptBuilder.MAXIMUM_PROJECT_DOCUMENTS_LENGTH / PassageIndex.SHARE_DIVISOR)
    }

    // The file

    private fun filled(): PassageIndex = index().also {
        it.set(PassageIndex.File(7, 3, vectors(floatArrayOf(1f, 0f), floatArrayOf(0f, -1f))), first, 2)
        it.set(PassageIndex.File(-9, 0, ByteArray(0)), second, 2)
    }

    @Test
    fun `the index comes back from its file as it went in`() {
        val bytes = filled().fileBytes()
        val read = assertNotNull(passageIndex(bytes))
        assertEquals("made-up-embedder", read.model)
        assertEquals(server, read.server)
        assertEquals(2, read.dimension)
        assertEquals(listOf(first, second), read.files.keys.toList())
        assertEquals(7, read.files.getValue(first).fingerprint)
        assertEquals(3, read.files.getValue(first).passageCount)
        assertContentEquals(byteArrayOf(127, 0, 0, -127), read.files.getValue(first).vectors)
        assertContentEquals(bytes, read.fileBytes())
    }

    @Test
    fun `the file is laid out as the other apps lay it out`() {
        val index = PassageIndex("m", 0x0102030405060708)
        index.set(PassageIndex.File(0x1112131415161718, 2, byteArrayOf(127, -127)), first, 1)
        val expected = "HPI2".toByteArray() +
            byteArrayOf(1, 0, 0, 0) + byteArrayOf(1, 0, 0, 0) + "m".toByteArray() +
            byteArrayOf(8, 7, 6, 5, 4, 3, 2, 1) + byteArrayOf(1, 0, 0, 0) +
            ByteArray(15) + byteArrayOf(0x0a) + byteArrayOf(0x18, 0x17, 0x16, 0x15, 0x14, 0x13, 0x12, 0x11) +
            byteArrayOf(2, 0, 0, 0) + byteArrayOf(2, 0, 0, 0) + byteArrayOf(127, -127)
        assertContentEquals(expected, index.fileBytes())
    }

    @Test
    fun `a file cut short, run on, or of another kind is no index`() {
        val bytes = filled().fileBytes()
        assertNull(passageIndex(bytes.copyOf(bytes.size - 1)))
        assertNull(passageIndex(bytes + 0))
        assertNull(passageIndex("HPI1".toByteArray() + bytes.drop(4)))
        assertNull(passageIndex(ByteArray(0)))
    }

    /** A file of one reference file that claims the given counts and length of vector, with a few bytes after them. */
    private fun claiming(vectorLength: Int, passageCount: Int, readCount: Int, fileCount: Int = 1): ByteArray {
        val buffer = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("HPI2".toByteArray()).putInt(vectorLength).putInt(1).put('m'.code.toByte()).putLong(0).putInt(fileCount)
        buffer.putLong(0).putLong(0).putLong(7).putInt(passageCount).putInt(readCount).put(ByteArray(8))
        return buffer.array().copyOf(buffer.position())
    }

    @Test
    fun `counts that cannot be are refused before anything is set aside for them`() {
        assertNotNull(passageIndex(claiming(vectorLength = 4, passageCount = 2, readCount = 2)))
        // More read than there are passages.
        assertNull(passageIndex(claiming(vectorLength = 4, passageCount = 1, readCount = 2)))
        // A product that comes out small in 32 bits: 65,536 × 65,536, and one that comes out as eight.
        assertNull(passageIndex(claiming(vectorLength = 65_536, passageCount = 65_536, readCount = 65_536)))
        assertNull(passageIndex(claiming(vectorLength = 0x4000_0001, passageCount = 8, readCount = 8)))
        // Counts with the top bit set, more files than the file could hold, and vectors of no length.
        assertNull(passageIndex(claiming(vectorLength = -1, passageCount = 2, readCount = 2)))
        assertNull(passageIndex(claiming(vectorLength = 4, passageCount = -1, readCount = -1)))
        assertNull(passageIndex(claiming(vectorLength = 4, passageCount = 2, readCount = 2, fileCount = Int.MAX_VALUE)))
        assertNull(passageIndex(claiming(vectorLength = 0, passageCount = 8, readCount = 8)))
    }

    @Test
    fun `the chats' index refuses the same impossible counts`() {
        val buffer = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("HMI3".toByteArray()).putInt(0x4000_0001).putInt(1).put('m'.code.toByte()).putLong(0).putInt(1)
        // One chat of eight messages, whose vectors would come to eight bytes if the product were worked in 32 bits.
        buffer.putLong(0).putLong(0).putLong(7).putInt(8).put(ByteArray(8))
        assertNull(meaningIndex(buffer.array().copyOf(buffer.position())))
    }
}
