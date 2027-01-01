package app.hearth.domain

import app.hearth.data.HttpError
import app.hearth.domain.MeaningHarness.Companion.chat
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What breaks a reading of the chats off, and what it leaves behind: another model chosen while it runs, a chat made
 * private, a server that refuses one chat, a wait in the middle of a chat, and a file of the first version.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MeaningSearchReadingTests {
    private val harness = MeaningHarness()
    private val target = MeaningHarness.TARGET
    private val other = target.copy(model = "another-embedder")
    private val trip = chat("Trip", listOf("Where should we travel in summer?", "Somewhere with a beach and good food."))
    private val money = chat("Money", listOf("When is the tax invoice due?"))

    /** The time the subject is given, which a test moves on by hand. */
    private var clock = MeaningHarness.MOMENT

    private fun TestScope.makeTestSubject(provider: MeaningSearchDataProvider = harness.provider, queryTimeoutMillis: Long = 8_000) =
        MeaningSearchInteractor(provider, StandardTestDispatcher(testScheduler), queryTimeoutMillis, now = { clock })

    private fun kept(conversation: Conversation) = with(MeaningHarness) { harness.savedIndex?.chat(conversation) }

    @Test
    fun `vectors a reading brings after another model was chosen are not kept, and the new model reads those chats itself`() = runTest {
        val subject = makeTestSubject()
        val chats = listOf(trip, money)
        harness.heldModel = target.model

        val reading = async { subject.update(chats, target) }
        runCurrent()
        assertEquals(1, harness.arrivalCount.get())
        // A search with the new model begins its index while the old model's answer is still on its way.
        assertTrue(subject.related("holiday ideas", chats, null, emptySet(), other).isEmpty())
        harness.gate.complete(Unit)

        assertEquals(MeaningSearchInteractor.PassEndKind.STOPPED, reading.await())
        // Nothing more was sent to the old model once its index was let go of, and nothing it made was written.
        assertEquals(1, harness.models.count { it == target.model })
        assertNull(harness.file)
        assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, subject.update(chats, other))
        assertEquals(2, harness.models.count { it == other.model })
        assertEquals(3, harness.models.zip(harness.asked).filter { it.first == other.model }.sumOf { it.second.size })
        assertEquals(other.model, harness.savedIndex?.model)
        assertEquals(3, harness.savedIndex?.messageCount)
    }

    @Test
    fun `a chat made private while the chats are read is never sent and never kept`() = runTest {
        val subject = makeTestSubject()
        val hidden = mutableSetOf<ConversationId>()
        harness.heldModel = target.model
        // The trip is the more lately active, and so the first to be read.
        val newer = trip.copy(updatedAt = MeaningHarness.MOMENT + 5)

        val reading = async { subject.update(listOf(money, newer), target, MeaningSearchInteractor.Hooks(isWanted = { it !in hidden })) }
        runCurrent()
        assertEquals(newer.messages.map { it.text }, harness.texts)
        hidden += money.id
        harness.gate.complete(Unit)

        assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, reading.await())
        assertEquals(1, harness.asked.size)
        assertFalse(money.messages[0].text in harness.texts)
        assertEquals(1, harness.savedIndex?.chats?.size)
        assertNull(kept(money))
    }

    @Test
    fun `a chat made private between two requests is sent no further, and what was made of it is let go of`() = runTest {
        val subject = makeTestSubject()
        val long = chat("Long", (1..40).map { "Message number $it of the chat." })
        subject.update(listOf(long), target, MeaningSearchInteractor.Hooks(isPaused = { harness.asked.size == 1 }))
        assertEquals(16, kept(long)?.messageIds?.size)

        val end = subject.update(listOf(long), target, MeaningSearchInteractor.Hooks(isWanted = { harness.asked.size < 2 }))

        assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, end)
        assertEquals(listOf(16, 16), harness.asked.map { it.size })
        assertNull(kept(long))
    }

    @Test
    fun `a chat made private while its only request is with the server is not kept`() = runTest {
        val subject = makeTestSubject()

        // Wanted when the chat is come to, and no longer by the time the server has answered.
        val end = subject.update(listOf(trip, money), target, MeaningSearchInteractor.Hooks(isWanted = { it != trip.id || harness.texts.isEmpty() }))

        assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, end)
        assertEquals(3, harness.texts.size)
        assertNull(kept(trip))
        assertEquals(1, kept(money)?.messageIds?.size)
    }

    @Test
    fun `a chat the server refuses does not hold up the chats after it, and is not asked about again until it changes`() = runTest {
        val subject = makeTestSubject()
        val newer = money.copy(updatedAt = MeaningHarness.MOMENT + 5)
        harness.refusedText = newer.messages[0].text

        // The refused chat is the most lately active, and so the first to be read.
        assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, subject.update(listOf(newer, trip), target))
        assertEquals(2, harness.asked.size)
        assertEquals(2, kept(trip)?.messageIds?.size)
        assertNull(kept(newer))

        subject.update(listOf(newer, trip), target)
        assertEquals(2, harness.asked.size)

        harness.refusedText = null
        subject.update(listOf(newer.copy(modifiedAt = MeaningHarness.MOMENT + 9), trip), target)
        assertEquals(3, harness.asked.size)
        assertEquals(3, harness.savedIndex?.messageCount)
    }

    @Test
    fun `a chat the server refused is asked about again by the next launch`() = runTest {
        harness.refusedText = money.messages[0].text
        makeTestSubject().update(listOf(money), target)
        harness.refusedText = null

        makeTestSubject().update(listOf(money), target)

        assertEquals(2, harness.asked.size)
        assertEquals(1, harness.savedIndex?.messageCount)
    }

    @Test
    fun `a server that refuses chat after chat is not asked about every one`() = runTest {
        val subject = makeTestSubject()
        val words = "The same words in every chat."
        harness.refusedText = words

        assertEquals(MeaningSearchInteractor.PassEndKind.STOPPED, subject.update((1..5).map { chat("Chat $it", listOf(words)) }, target))

        assertEquals(MeaningSearchInteractor.FAILURE_LIMIT, harness.asked.size)
    }

    @Test
    fun `a refusal by status or an answer that cannot be read passes one chat over, and a connection that fails stops the reading`() = runTest {
        val refusals = listOf<Exception>(HttpError.Status(500, ""), HttpError.InvalidResponse(), HttpError.Server("no such model"), IllegalStateException())
        refusals.forEach { refusal ->
            val asked = AtomicInteger()
            val embed: suspend (String, String, List<String>) -> List<FloatArray> = { _, _, texts ->
                if (asked.incrementAndGet() == 1) throw refusal else texts.map { floatArrayOf(1f, 0f) }
            }
            val subject = makeTestSubject(MeaningSearchDataProvider(embed))

            assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, subject.update(listOf(trip, money), target), refusal.javaClass.simpleName)
            assertEquals(2, asked.get())
        }

        val asked = AtomicInteger()
        val subject = makeTestSubject(MeaningSearchDataProvider(embed = { _, _, _ -> throw SocketTimeoutException(asked.incrementAndGet().toString()) }))
        assertEquals(MeaningSearchInteractor.PassEndKind.STOPPED, subject.update(listOf(trip, money), target))
        assertEquals(1, asked.get())
    }

    @Test
    fun `a wait in the middle of a chat keeps the vectors made so far, and only the rest is asked for afterwards`() = runTest {
        val subject = makeTestSubject()
        val long = chat("Long", (1..40).map { "Message number $it of the chat." })
        val askCount = AtomicInteger()

        // Asked before the chat and before its second request, when it says to wait.
        val end = subject.update(listOf(long), target, MeaningSearchInteractor.Hooks(isPaused = { askCount.incrementAndGet() > 1 }))
        assertEquals(MeaningSearchInteractor.PassEndKind.PAUSED, end)
        assertEquals(listOf(16), harness.asked.map { it.size })
        assertEquals(16, kept(long)?.messageIds?.size)
        assertEquals(MeaningIndex.UNFINISHED_STAMP, kept(long)?.modifiedAt)

        assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, subject.update(listOf(long), target))
        assertEquals(listOf(16, 16, 8), harness.asked.map { it.size })
        assertEquals(40, harness.texts.toSet().size)
        assertEquals(long.modifiedAt, kept(long)?.modifiedAt)
    }

    @Test
    fun `a wait before anything was made of a chat keeps nothing of it`() = runTest {
        val subject = makeTestSubject()

        assertEquals(MeaningSearchInteractor.PassEndKind.PAUSED, subject.update(listOf(trip), target, MeaningSearchInteractor.Hooks(isPaused = { true })))

        assertNull(harness.file)
    }

    @Test
    fun `a model that wants telling what a text is for is told, for messages and for what is searched for, and the fingerprint is of the words alone`() =
        runTest {
        val subject = makeTestSubject()
        val nomic = target.copy(model = "nomic-embed-text:latest")

        subject.update(listOf(money), nomic)
        subject.related("holiday ideas", listOf(money), null, emptySet(), nomic)

        assertEquals(listOf("search_document: When is the tax invoice due?", "search_query: holiday ideas"), harness.texts)
        assertContentEquals(longArrayOf(MeaningIndex.fingerprint("When is the tax invoice due?")), kept(money)?.fingerprints)
    }

    @Test
    fun `a file of the first version, made without prefixes, is read as no index and everything is read again`() = runTest {
        makeTestSubject().update(listOf(trip, money), target)
        val file = harness.file ?: ByteArray(0)
        assertEquals("HMI3", String(file.copyOf(4)))
        harness.file = "HMI1".toByteArray() + file.drop(4)
        assertNull(harness.savedIndex)

        makeTestSubject().update(listOf(trip, money), target)

        assertEquals(6, harness.texts.size)
        assertEquals(3, harness.savedIndex?.messageCount)
    }

    @Test
    fun `a file cut short is read as no index and everything is read again`() = runTest {
        makeTestSubject().update(listOf(trip, money), target)
        harness.file = harness.file?.let { it.copyOf(it.size - 1) }

        makeTestSubject().update(listOf(trip, money), target)

        assertEquals(6, harness.texts.size)
        assertEquals(3, harness.savedIndex?.messageCount)
    }

    @Test
    fun `the file is written every five thousand messages read, and at the end`() = runTest {
        var saveCount = 0
        val provider = MeaningSearchDataProvider(embed = { _, _, texts -> texts.map { floatArrayOf(1f, 0f) } }, save = { saveCount += 1 })
        val subject = makeTestSubject(provider)
        // Three chats of two thousand messages: the file is written once the third has been read, and not again.
        val chats = (1..3).map { chat -> chat("Chat $chat", (1..2_000).map { "Message number $it of the chat." }) }

        subject.update(chats.take(2), target)
        assertEquals(1, saveCount)
        subject.update(chats.take(2), target)
        assertEquals(1, saveCount)

        subject.clear()
        saveCount = 0
        subject.update(chats + chat("Last", listOf("One more message here.")), target)
        assertEquals(2, saveCount)
    }

    @Test
    fun `the file is also written once a minute of reading has gone by, however little was read`() = runTest {
        var saveCount = 0
        // Each request takes the server forty seconds.
        val slow = MeaningSearchDataProvider(
            embed = { _, _, texts ->
                clock += 40_000
                texts.map { floatArrayOf(1f, 0f) }
            },
            save = { saveCount += 1 },
        )
        val chats = (1..4).map { chat("Chat $it", listOf("Message number $it of the chats.")) }

        makeTestSubject(slow).update(chats, target)

        // After the second chat and after the fourth, which is also the end: nothing is then left to write.
        assertEquals(2, saveCount)
    }

    @Test
    fun `what was read since the file was last written is written when asked, and only then`() = runTest {
        val subject = makeTestSubject()
        val newer = trip.copy(updatedAt = MeaningHarness.MOMENT + 5)
        // The second chat's request waits at the gate, with the first chat read and not yet written.
        val hooks = MeaningSearchInteractor.Hooks(onProgress = { if (it.read > 0) harness.heldModel = target.model })
        val reading = async { subject.update(listOf(newer, money), target, hooks) }
        runCurrent()
        assertEquals(1, harness.arrivalCount.get())
        assertNull(harness.file)

        try {
            subject.saveUnsaved()
            assertEquals(2, harness.savedIndex?.messageCount)
            harness.file = null
            subject.saveUnsaved()
            assertNull(harness.file)
        } finally {
            // Let go whatever was found, so that a failure is told and the reading does not wait for ever.
            harness.gate.complete(Unit)
        }
        reading.await()
        assertEquals(3, harness.savedIndex?.messageCount)
    }

    @Test
    fun `a file that cannot be read is logged by its kind, is no index, and is not asked for again`() = runTest {
        var loadCount = 0
        val logged = mutableListOf<String>()
        val broken = MeaningSearchDataProvider(
            embed = harness.provider.embed,
            load = {
                loadCount += 1
                throw IOException("made-up disk failure")
            },
            save = harness.provider.save,
        )
        val subject = MeaningSearchInteractor(broken, StandardTestDispatcher(testScheduler), log = { logged += it })

        assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, subject.update(listOf(trip, money), target))
        assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, subject.update(listOf(trip, money), target))

        assertEquals(3, harness.savedIndex?.messageCount)
        assertEquals(1, loadCount)
        assertEquals(listOf("The index for search by meaning could not be read: IOException"), logged)
    }

    @Test
    fun `an index made on another server is thrown away and everything is read again, and the address is not in the file`() = runTest {
        val elsewhere = target.copy(baseUrl = "https://another-server.example")
        makeTestSubject().update(listOf(trip, money), target)
        assertEquals(MeaningIndex.fingerprint(target.baseUrl), harness.savedIndex?.server)

        // Found by the next launch, as when the app was ended while the address was being changed.
        val subject = makeTestSubject()
        assertTrue(subject.related("holiday ideas", listOf(trip, money), null, emptySet(), elsewhere).isEmpty())
        assertEquals(3, harness.texts.size)
        subject.update(listOf(trip, money), elsewhere)

        assertEquals(6, harness.texts.size)
        assertEquals(MeaningIndex.fingerprint(elsewhere.baseUrl), harness.savedIndex?.server)
        assertEquals(3, harness.savedIndex?.messageCount)
        assertFalse("another-server" in String(harness.file ?: ByteArray(0), Charsets.ISO_8859_1))
    }

    @Test
    fun `a server too slow with what was typed is given eight seconds, and is then not waited for`() = runTest {
        makeTestSubject().update(listOf(trip), target)
        val slow = MeaningSearchDataProvider(
            embed = { _, _, _ ->
                delay(600_000)
                listOf(floatArrayOf(1f, 0f, 0f))
            },
            load = { harness.file },
        )
        val subject = makeTestSubject(slow, MeaningSearchInteractor.QUERY_TIMEOUT_MILLIS)
        val began = currentTime

        assertTrue(subject.related("holiday ideas", listOf(trip), null, emptySet(), target).isEmpty())

        assertEquals(8_000, currentTime - began)
    }
}
