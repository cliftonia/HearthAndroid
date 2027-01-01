package app.hearth.domain

import app.hearth.domain.MeaningHarness.Companion.chat
import app.hearth.domain.MeaningHarness.Companion.messageKeys
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Reading the chats into the index of meanings and searching it, with a made-up server that needs no network. */
@OptIn(ExperimentalCoroutinesApi::class)
class MeaningSearchInteractorTests {
    private val harness = MeaningHarness()
    private val target = MeaningHarness.TARGET
    private val trip = chat("Trip", listOf("Where should we travel in summer?", "Somewhere with a beach and good food."))
    private val money = chat("Money", listOf("When is the tax invoice due?"))
    private val mixed = chat("Notes", listOf("A holiday on a small budget."))

    /** The interactor over the harness's server and file, on the test's own clock. */
    private fun TestScope.makeTestSubject() = MeaningSearchInteractor(harness.provider, StandardTestDispatcher(testScheduler))

    private suspend fun MeaningSearchInteractor.found(
        query: String,
        chats: List<Conversation>,
        projectId: ProjectId? = null,
        excluded: Set<ConversationId> = emptySet(),
    ) = related(query, chats, projectId, excluded, target).map { it.conversationId }

    @Test
    fun `only new and changed chats are sent to the server, a changed chat only for its new words, and a deleted chat is let go of`() = runTest {
        val subject = makeTestSubject()

        assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, subject.update(listOf(trip, money), target))
        assertEquals(3, harness.texts.size)
        assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, subject.update(listOf(trip, money), target))
        assertEquals(3, harness.texts.size)

        val added = Message(role = MessageRole.USER, text = "And what about the holiday budget?")
        val changed = trip.copy(messages = trip.messages + added, modifiedAt = MeaningHarness.MOMENT + 1)
        subject.update(listOf(changed, money), target)
        assertEquals(listOf("And what about the holiday budget?"), harness.texts.drop(3))
        assertEquals(changed.messageKeys(), with(MeaningHarness) { harness.savedIndex?.chat(changed) }?.messageIds)

        subject.update(listOf(changed), target)
        assertEquals(4, harness.texts.size)
        assertEquals(setOfNotNull(MeaningIndex.key(changed.id.raw)), harness.savedIndex?.chats?.keys)
    }

    @Test
    fun `progress is told as the chats are read, and ends with every message read`() = runTest {
        val subject = makeTestSubject()
        val told = mutableListOf<MeaningIndexProgress>()

        subject.update(listOf(trip, money, chat("Short", listOf("Thanks!"))), target, MeaningSearchInteractor.Hooks(onProgress = { told += it }))

        assertEquals(MeaningIndexProgress(read = 0, total = 3), told.first())
        assertEquals(MeaningIndexProgress(read = 3, total = 3), told.last())
        // As the reading begins, and after each of the three chats.
        assertEquals(4, told.size)
    }

    @Test
    fun `a private chat is never sent to the server, and one made private is let go of`() = runTest {
        val subject = makeTestSubject()
        val secret = chat("Surprise", listOf("A summer holiday for her birthday."), isPrivate = true)

        subject.update(listOf(secret, money), target)
        assertEquals(listOf("When is the tax invoice due?"), harness.texts)
        assertTrue(subject.found("holiday ideas", listOf(secret, money)).isEmpty())

        val hidden = money.copy(isPrivate = true, modifiedAt = MeaningHarness.MOMENT + 1)
        subject.update(listOf(secret, hidden), target)
        // Only the one message, and the words searched for, were ever sent.
        assertEquals(listOf("When is the tax invoice due?", "holiday ideas"), harness.texts)
        assertEquals(true, harness.savedIndex?.chats?.isEmpty())
    }

    @Test
    fun `a chat's title is not read, and neither is a message with too little in it`() = runTest {
        val subject = makeTestSubject()

        subject.update(listOf(chat("Holiday travel in summer", listOf("Thanks!", "When is the tax invoice due?"))), target)

        assertEquals(listOf("When is the tax invoice due?"), harness.texts)
    }

    @Test
    fun `messages are sent a few at a time`() = runTest {
        val subject = makeTestSubject()

        subject.update(listOf(chat("Long", (1..40).map { "Message number $it of the chat." })), target)

        assertEquals(listOf(16, 16, 8), harness.asked.map { it.size })
    }

    @Test
    fun `the index is read from its file by the next launch, and nothing is sent again`() = runTest {
        makeTestSubject().update(listOf(trip, money), target)

        val subject = makeTestSubject()
        assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, subject.update(listOf(trip, money), target))

        assertEquals(3, harness.texts.size)
        assertEquals(listOf(trip.id), subject.found("holiday ideas", listOf(trip, money)))
    }

    @Test
    fun `a chat whose identifier is written in capitals, as the iPhone app writes them, is the same chat when the file is read back`() = runTest {
        val capitals = trip.copy(id = ConversationId(trip.id.raw.uppercase()), messages = trip.messages.map { it.copy(id = MessageId(it.id.raw.uppercase())) })
        makeTestSubject().update(listOf(capitals, money), target)

        val subject = makeTestSubject()
        subject.update(listOf(capitals, money), target)
        val found = subject.related("holiday ideas", listOf(capitals, money), null, emptySet(), target)

        assertEquals(3, harness.texts.size - 1)
        assertEquals(listOf(capitals.id), found.map { it.conversationId })
        assertEquals(capitals.messages[0].id, found.first().match?.messageId)
    }

    @Test
    fun `another model, or vectors of another length, throw the index away and everything is read again`() = runTest {
        val subject = makeTestSubject()
        subject.update(listOf(trip, money), target)

        val other = target.copy(model = "another-embedder")
        subject.update(listOf(trip, money), other)
        assertEquals(6, harness.texts.size)
        assertEquals("another-embedder", harness.savedIndex?.model)

        harness.length = 5
        val added = Message(role = MessageRole.ASSISTANT, text = "At the end of the month.")
        val changed = money.copy(messages = money.messages + added, modifiedAt = MeaningHarness.MOMENT + 1)
        assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, subject.update(listOf(trip, changed), other))
        // The new message's vector showed the new length; then all four messages were read again.
        assertEquals(6 + 1 + 4, harness.texts.size)
        assertEquals(5, harness.savedIndex?.dimension)
        assertEquals(4, harness.savedIndex?.messageCount)
    }

    @Test
    fun `the chats nearest in meaning are found nearest first, once each, by the message that is nearest`() = runTest {
        val subject = makeTestSubject()
        val chats = listOf(money, mixed, trip)
        subject.update(chats, target)

        val found = subject.related("holiday ideas", chats, null, emptySet(), target)

        // The chat about tax is nothing like it, and is left out by the floor.
        assertEquals(listOf(trip.id, mixed.id), found.map { it.conversationId })
        val match = found.first().match
        assertEquals(trip.messages[0].id, match?.messageId)
        assertEquals(MessageRole.USER, match?.role)
        assertEquals("Where should we travel in summer?", match?.snippet?.text)
        assertEquals(true, match?.snippet?.emphasis?.isEmpty())
        assertEquals(listOf("holiday ideas"), harness.asked.last())
    }

    @Test
    fun `chats the words already found are left out, and only a project's chats are found while it is looked at`() = runTest {
        val subject = makeTestSubject()
        val project = ProjectId.new()
        val filed = chat("Filed", listOf("Travel plans for the summer."), projectId = project)
        val chats = listOf(trip, mixed, filed)
        subject.update(chats, target)

        assertEquals(listOf(mixed.id), subject.found("holiday", chats, excluded = setOf(trip.id, filed.id)))
        assertEquals(listOf(filed.id), subject.found("holiday", chats, projectId = project))
        // With no chat left to find, the server is not asked at all.
        val askedCount = harness.asked.size
        assertTrue(subject.found("holiday", chats, excluded = chats.map { it.id }.toSet()).isEmpty())
        assertEquals(askedCount, harness.asked.size)
    }

    @Test
    fun `a message that has gone from the thread since it was read is not shown`() = runTest {
        val subject = makeTestSubject()
        subject.update(listOf(trip, money), target)

        val shorter = trip.copy(messages = trip.messages.drop(1))

        assertTrue(subject.found("holiday ideas", listOf(shorter, money)).isEmpty())
    }

    @Test
    fun `a server that is off ends the reading quietly and finds nothing, and the reading goes on when it is back`() = runTest {
        val subject = makeTestSubject()
        subject.update(listOf(trip), target)
        harness.isOff = true

        assertEquals(MeaningSearchInteractor.PassEndKind.STOPPED, subject.update(listOf(trip, money), target))
        assertTrue(subject.found("holiday ideas", listOf(trip, money)).isEmpty())

        harness.isOff = false
        assertEquals(MeaningSearchInteractor.PassEndKind.FINISHED, subject.update(listOf(trip, money), target))
        assertEquals(trip.messages.map { it.text } + "When is the tax invoice due?", harness.texts)
    }

    @Test
    fun `nothing is ever sent to a model the server passes on, or to a cloud provider's`() = runTest {
        listOf("made-up-embedder:cloud", "embedder:335m-cloud", "openai::text-embedder").forEach { model ->
            val subject = makeTestSubject()
            subject.update(listOf(trip), target)
            val cloud = target.copy(model = model)

            assertEquals(MeaningSearchInteractor.PassEndKind.STOPPED, subject.update(listOf(trip, money), cloud), model)
            assertTrue(subject.related("holiday ideas", listOf(trip), null, emptySet(), cloud).isEmpty(), model)

            assertEquals(setOf("made-up-embedder"), harness.models.toSet(), model)
            assertEquals(2, harness.texts.size, model)
        }
    }

    @Test
    fun `nothing is sent while the reading is asked to wait`() = runTest {
        val subject = makeTestSubject()

        assertEquals(MeaningSearchInteractor.PassEndKind.PAUSED, subject.update(listOf(trip), target, MeaningSearchInteractor.Hooks(isPaused = { true })))

        assertTrue(harness.texts.isEmpty())
    }

    @Test
    fun `clearing removes the file and what was read, and a search of one letter asks nothing`() = runTest {
        val subject = makeTestSubject()
        subject.update(listOf(trip), target)
        assertTrue(subject.found("h", listOf(trip)).isEmpty())
        assertTrue(subject.found(" \n h  ", listOf(trip)).isEmpty())
        assertEquals(2, harness.texts.size)

        subject.clear()

        assertNull(harness.file)
        assertTrue(subject.found("holiday ideas", listOf(trip)).isEmpty())
        assertEquals(2, harness.texts.size)
    }

    @Test
    fun `what is searched for is sent on one line, cut to the most a message is read`() = runTest {
        val subject = makeTestSubject()
        subject.update(listOf(trip), target)

        subject.found("  holiday\n\n ideas " + "x".repeat(3_000), listOf(trip))

        assertEquals(MeaningIndex.TEXT_LIMIT, harness.texts.last().length)
        assertTrue(harness.texts.last().startsWith("holiday ideas x"))
    }
}
