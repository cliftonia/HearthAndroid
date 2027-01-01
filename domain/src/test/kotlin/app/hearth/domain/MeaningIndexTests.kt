package app.hearth.domain

import java.util.UUID
import kotlin.math.abs
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * The index of what the chats mean: what is read of a message, how the index is kept in a file, and which chats are
 * nearest to what was typed.
 */
class MeaningIndexTests {
    private val moment = 1_800_000_000_125L

    /** What is kept of a chat whose messages have the given vectors. */
    private fun chat(vectors: List<FloatArray>, modifiedAt: Long = moment) = MeaningIndex.Chat(
        modifiedAt = modifiedAt,
        messageIds = vectors.map { UUID.randomUUID() },
        fingerprints = LongArray(vectors.size) { it * -0x61c8864680b583ebL },
        vectors = vectors.map { MeaningIndex.stored(it) ?: ByteArray(0) }.fold(ByteArray(0)) { all, vector -> all + vector },
    )

    /** An index of the given chats, each a list of two-number vectors, and the chats' identifiers in their order. */
    private fun index(vararg chats: List<FloatArray>): Pair<MeaningIndex, List<UUID>> {
        val subject = MeaningIndex("made-up-embedder", server = 0x0102030405060708L)
        val ids = chats.map { UUID.randomUUID() }
        ids.zip(chats).forEach { (id, vectors) -> assertTrue(subject.set(chat(vectors), id, vectorLength = 2)) }
        return subject to ids
    }

    private fun v(vararg numbers: Float) = floatArrayOf(*numbers)

    private fun said(text: String) = Message(role = MessageRole.USER, text = text)

    @Test
    fun `a message is read without its Markdown, on one line and cut short, and one with too little in it is not read`() {
        val long = "word ".repeat(1_000)

        assertEquals("Where to travel in summer?", MeaningIndex.text(said("## Where to\n\n**travel** in `summer`?")))
        assertEquals(MeaningIndex.TEXT_LIMIT, MeaningIndex.text(said(long))?.length)
        assertNull(MeaningIndex.text(said("Thanks!")))
        assertNull(MeaningIndex.text(said("  \n ")))
        // A character that takes two UTF-16 units counts once, and is never cut in half.
        assertNull(MeaningIndex.text(said("😀😀😀😀😀")))
        assertEquals(MeaningIndex.TEXT_LIMIT, MeaningIndex.text(said("😀".repeat(3_000)))?.let { it.codePointCount(0, it.length) })
    }

    @Test
    fun `a message's fingerprint is FNV-1a over its UTF-8, the same on every launch`() {
        assertEquals(0xcbf29ce484222325uL.toLong(), MeaningIndex.fingerprint(""))
        assertEquals(0xaf63dc4c8601ec8cuL.toLong(), MeaningIndex.fingerprint("a"))
        assertEquals(0x85944171f73967e8uL.toLong(), MeaningIndex.fingerprint("foobar"))
        assertEquals(MeaningIndex.fingerprint("the same words"), MeaningIndex.fingerprint("the same words"))
        assertNotEquals(MeaningIndex.fingerprint("the same words"), MeaningIndex.fingerprint("other words"))
        // Two bytes of UTF-8, each taken in on its own.
        assertEquals(MeaningIndex.fingerprint("\u00e9"), (((0xcbf29ce484222325uL xor 0xc3uL) * 0x100000001b3uL xor 0xa9uL) * 0x100000001b3uL).toLong())
    }

    @Test
    fun `a vector is kept at length one, a byte for each number, and one with no length is not kept`() {
        assertContentEquals(byteArrayOf(76, 0, -102), MeaningIndex.stored(v(3f, 0f, -4f)))
        assertNull(MeaningIndex.stored(v(0f, 0f)))
        assertNull(MeaningIndex.stored(v(Float.NaN, 1f)))
        assertNull(MeaningIndex.stored(v(Float.POSITIVE_INFINITY, 1f)))
    }

    @Test
    fun `the index is written as bytes and read back as it was, the model, its server and the vector length with it`() {
        val (subject, ids) = index(listOf(v(1f, 0f), v(0f, 1f)), listOf(v(0.6f, 0.8f)))
        assertTrue(subject.set(chat(emptyList()), UUID.randomUUID(), vectorLength = 0))

        val bytes = subject.fileBytes()
        val read = assertNotNull(meaningIndex(bytes))

        assertContentEquals(bytes, read.fileBytes())
        assertEquals("made-up-embedder", read.model)
        assertEquals(0x0102030405060708L, read.server)
        assertEquals(2, read.dimension)
        assertEquals(moment, read.chats[ids[0]]?.modifiedAt)
        assertEquals(subject.chats[ids[0]]?.messageIds, read.chats[ids[0]]?.messageIds)
        assertContentEquals(subject.chats[ids[0]]?.fingerprints, read.chats[ids[0]]?.fingerprints)
        assertContentEquals(byteArrayOf(127, 0, 0, 127), read.chats[ids[0]]?.vectors)
        assertEquals(3, read.messageCount)
        // The model's name and its server, three vectors of two bytes, and for each message and chat its identifier and number.
        assertEquals(4 + 4 + 4 + 16 + 8 + 4 + 3 * (16 + 8 + 4) + 3 * (16 + 8) + 3 * 2, bytes.size)
    }

    @Test
    fun `the file begins with its mark and its numbers are little-endian, an identifier in the order it is written`() {
        val subject = MeaningIndex("ab", server = 0x0a0b0c0d0e0f1011L)
        val id = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
        val messageId = UUID.fromString("ffeeddcc-bbaa-9988-7766-554433221100")
        subject.set(MeaningIndex.Chat(0x0102030405060708L, listOf(messageId), longArrayOf(0x1122334455667788L), byteArrayOf(-1, 2)), id, vectorLength = 2)

        val expected = "HMI3".toByteArray() + bytes(2, 0, 0, 0) + bytes(2, 0, 0, 0) + "ab".toByteArray() +
            bytes(0x11, 0x10, 0x0f, 0x0e, 0x0d, 0x0c, 0x0b, 0x0a) + bytes(1, 0, 0, 0) +
            bytes(0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88, 0x99, 0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0xff) +
            bytes(8, 7, 6, 5, 4, 3, 2, 1) + bytes(1, 0, 0, 0) +
            bytes(0xff, 0xee, 0xdd, 0xcc, 0xbb, 0xaa, 0x99, 0x88, 0x77, 0x66, 0x55, 0x44, 0x33, 0x22, 0x11, 0x00) +
            bytes(0x88, 0x77, 0x66, 0x55, 0x44, 0x33, 0x22, 0x11) + bytes(0xff, 2)

        assertContentEquals(expected, subject.fileBytes())
    }

    private fun bytes(vararg numbers: Int) = ByteArray(numbers.size) { numbers[it].toByte() }

    @Test
    fun `a file cut short, one that runs on, one of an earlier version and one that is something else are read as no index`() {
        val bytes = index(listOf(v(1f, 0f)), listOf(v(0f, 1f))).first.fileBytes()

        assertNotNull(meaningIndex(bytes))
        assertNull(meaningIndex(bytes.copyOf(bytes.size - 1)))
        assertNull(meaningIndex(bytes + 0))
        assertNull(meaningIndex("HMI1".toByteArray() + bytes.drop(4)))
        // The version before the server was kept: who made such a file cannot be told.
        assertNull(meaningIndex("HMI2".toByteArray() + bytes.drop(4)))
        assertNull(meaningIndex("{\"vectors\": []}".toByteArray()))
        assertNull(meaningIndex(ByteArray(0)))
        // A count the file cannot hold is not believed.
        assertNull(meaningIndex("HMI3".toByteArray() + bytes(2, 0, 0, 0) + bytes(0, 0, 0, 0) + ByteArray(8) + bytes(0xff, 0xff, 0xff, 0x7f)))
    }

    @Test
    fun `vectors of another length than those kept are not taken in`() {
        val (subject, ids) = index(listOf(v(1f, 0f)))
        val longer = MeaningIndex.Chat(moment, listOf(UUID.randomUUID()), longArrayOf(1), byteArrayOf(127, 0, 0))

        assertFalse(subject.set(longer, ids[0], vectorLength = 3))

        assertEquals(2, subject.dimension)
        assertContentEquals(byteArrayOf(127, 0), subject.chats[ids[0]]?.vectors)
    }

    @Test
    fun `each chat is found once by its nearest message, nearest first, and with few messages only above a fixed floor`() {
        // The first chat's second message points the query's way; the second chat is near it; the others are not.
        val (subject, ids) = index(listOf(v(0f, 1f), v(1f, 0f)), listOf(v(0.8f, 0.6f)), listOf(v(0.3f, 0.95f)), listOf(v(-1f, 0f)))

        val hits = subject.nearest(v(2f, 0f), ids)

        assertEquals(listOf(ids[0], ids[1]), hits.map { it.conversationId })
        assertEquals(subject.chats[ids[0]]?.messageIds?.get(1), hits.first().messageId)
        assertTrue(abs(hits.first().score - 1f) < 0.01f)
        assertTrue(abs(hits.last().score - 0.8f) < 0.01f)
    }

    @Test
    fun `only the chats asked about are given, no more than asked for, alike ones by identifier, and a query of another length finds nothing`() {
        val (subject, ids) = index(listOf(v(1f, 0f)), listOf(v(0.9f, 0.1f)), listOf(v(0.8f, 0.2f)))

        assertEquals(listOf(ids[1], ids[2]), subject.nearest(v(1f, 0f), listOf(ids[1], ids[2])).map { it.conversationId })
        assertEquals(listOf(ids[0]), subject.nearest(v(1f, 0f), ids, limit = 1).map { it.conversationId })
        assertTrue(subject.nearest(v(1f, 0f, 0f), ids).isEmpty())
        assertTrue(subject.nearest(v(0f, 0f), ids).isEmpty())

        val (alike, alikeIds) = index(listOf(v(1f, 0f)), listOf(v(1f, 0f)), listOf(v(1f, 0f)))
        assertEquals(alikeIds.sortedBy { it.toString() }, alike.nearest(v(1f, 0f), alikeIds).map { it.conversationId })
    }

    @Test
    fun `a chat is found only if it stands out from the rest and is alike enough at all`() {
        // Thirty-eight messages half alike to what is typed, as a model finds any two texts, in one chat.
        val alike = List(38) { v(0.5f, 0.866f) }
        val (near, nearIds) = index(alike, listOf(v(1f, 0f)), listOf(v(0.6f, 0.8f)))
        // Above the low floor, and still not found: it does not stand far enough above the mean.
        assertEquals(listOf(nearIds[1]), near.nearest(v(1f, 0f), nearIds).map { it.conversationId })

        // Far above a rest that is nothing like what is typed, and above the low floor: found.
        val rest = List(39) { v(0f, 1f) }
        val (fair, fairIds) = index(rest, listOf(v(0.45f, 0.893f)))
        assertEquals(listOf(fairIds[1]), fair.nearest(v(1f, 0f), fairIds).map { it.conversationId })

        // Far above the rest, and too little alike to be about the same thing: not found.
        val (faint, faintIds) = index(rest, listOf(v(0.25f, 0.968f)))
        assertTrue(faint.nearest(v(1f, 0f), faintIds).isEmpty())
    }

    @Test
    fun `the mean is of every message read, in whatever chat, though only the chats asked about are given`() {
        // Asked about alone, the two chats would be too few to measure, and 0.6 would pass the fixed floor of 0.5.
        // Measured against all forty messages, whose mean is a little over 0.5, it must better some 0.64, and only the first does.
        val (subject, ids) = index(List(38) { v(0.5f, 0.866f) }, listOf(v(1f, 0f)), listOf(v(0.6f, 0.8f)))

        assertEquals(listOf(ids[1]), subject.nearest(v(1f, 0f), listOf(ids[1], ids[2])).map { it.conversationId })

        val (few, fewIds) = index(listOf(v(1f, 0f)), listOf(v(0.6f, 0.8f)))
        assertEquals(fewIds, few.nearest(v(1f, 0f), fewIds).map { it.conversationId })
    }

    @Test
    fun `the cut is the margin above the mean, never under the low floor, and fixed for few messages`() {
        assertTrue(abs(MeaningIndex.cut(count = 40, sum = 20.0) - 0.62f) < 0.001f)
        assertEquals(MeaningIndex.LOW_FLOOR, MeaningIndex.cut(count = 40, sum = 1.0))
        assertEquals(MeaningIndex.FEW_MESSAGES_FLOOR, MeaningIndex.cut(count = 19, sum = 19.0))
        assertTrue(abs(MeaningIndex.cut(count = 20, sum = 10.0) - 0.62f) < 0.001f)
        assertEquals(0.12f, MeaningIndex.MARGIN)
        assertEquals(0.3f, MeaningIndex.LOW_FLOOR)
        assertEquals(0.5f, MeaningIndex.FEW_MESSAGES_FLOOR)
        assertEquals(20, MeaningIndex.FEW_MESSAGES)
    }

    @Test
    fun `texts are never sent to a model the server passes on, or to a cloud provider's`() {
        listOf("made-up-embedder:cloud", "embedder:335m-cloud", "Made-Up-Embedder:CLOUD ", "openai::text-embedder", "", "  ").forEach { name ->
            assertFalse(EmbeddingModelRule.allows(name), name)
        }
        assertTrue(EmbeddingModelRule.allows("made-up-embedder:latest"))
    }

    @Test
    fun `the models offered are those the server runs itself that make vectors, by what they say or by their name`() {
        assertTrue(EmbeddingModelRule.offers("small-vectors", listOf("embedding"), isPassedOn = false))
        assertTrue(EmbeddingModelRule.offers("Made-Up-Embed-Text:latest", null, isPassedOn = false))
        assertFalse(EmbeddingModelRule.offers("made-up-chat:latest", listOf("completion", "tools"), isPassedOn = false))
        assertFalse(EmbeddingModelRule.offers("made-up-embed", listOf("embedding"), isPassedOn = true))
        assertFalse(EmbeddingModelRule.offers("made-up-embed:cloud", listOf("embedding"), isPassedOn = false))
    }

    @Test
    fun `only the models known to want one are given a prefix, by how their names begin`() {
        val nomic = EmbeddingModelRule.TaskPrefixes(query = "search_query: ", document = "search_document: ")
        val mxbai = EmbeddingModelRule.TaskPrefixes(query = "Represent this sentence for searching relevant passages: ", document = "")
        val none = EmbeddingModelRule.TaskPrefixes(query = "", document = "")

        assertEquals(nomic, EmbeddingModelRule.prefixes("nomic-embed-text"))
        assertEquals(nomic, EmbeddingModelRule.prefixes(" Nomic-Embed-Text-v2-moe:latest"))
        assertEquals(mxbai, EmbeddingModelRule.prefixes("mxbai-embed-large:335m"))
        assertEquals(none, EmbeddingModelRule.prefixes("made-up-embedder"))
        assertEquals(none, EmbeddingModelRule.prefixes("library/nomic-embed-text"))
    }
}
