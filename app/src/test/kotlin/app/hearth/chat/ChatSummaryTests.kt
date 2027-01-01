package app.hearth.chat

import app.hearth.domain.ChatCompactor
import app.hearth.domain.ChatDelta
import app.hearth.domain.Conversation
import app.hearth.domain.Message
import app.hearth.domain.MessageRole
import app.hearth.domain.ReplyVersion
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Summarising the older turns of a long chat once a reply to it has finished. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatSummaryTests {
    /** Thirty messages of about a thousand tokens each, written before the fixture's clock, which stands at nothing. */
    private val long = Conversation(
        title = "Long",
        messages = (0 until 30).map { Message(
            role = if (it % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT,
            text = "a".repeat(3000),
            createdAt = -1000,
        ) },
    )

    /** The chat presenter open on the long saved chat, over a model that replies at once and summarises when asked. */
    private suspend fun TestScope.opened(long: Conversation = this@ChatSummaryTests.long): ChatPresenterFixture {
        val fixture = ChatPresenterFixture(this, stored = listOf(long))
        fixture.reply = listOf(ChatDelta.Text("A reply."))
        fixture.summary = { "Goal\nA trip." }
        fixture.load()
        fixture.subject.selectConversationAction(long.id)
        return fixture
    }

    private fun TestScope.send(fixture: ChatPresenterFixture, text: String) {
        fixture.subject.draftAction(text)
        fixture.subject.sendAction()
        advanceUntilIdle()
    }

    private fun summaries(fixture: ChatPresenterFixture) = fixture.subject.viewModel.value.conversation.messages.map { it.contextSummary }

    /** The summaries kept on the saved chat's messages, in order. */
    private fun savedSummaries(fixture: ChatPresenterFixture) = fixture.conversationStore.conversation(long.id)?.messages.orEmpty().map { it.contextSummary }

    @Test
    fun `after a long chat's reply one summary is asked for and kept on the first message still sent`() = runTest {
        val fixture = opened()

        send(fixture, "Next")

        // The question and its reply are kept with seven of the messages before them; the eighth is a reply, so the
        // kept turns begin at the question after it.
        val expected = List(32) { if (it == 24) "Goal\nA trip." else null }
        assertEquals(1, fixture.summaryAskedCount)
        assertEquals(expected, summaries(fixture))
        assertEquals(expected, savedSummaries(fixture))
        assertEquals(listOf("Next", "A reply."), fixture.subject.viewModel.value.conversation.messages.takeLast(2).map { it.text })
        assertTrue(fixture.subject.summaryJobs.isEmpty())
    }

    @Test
    fun `the message after a summary is sent with the summary and only the messages from its checkpoint on`() = runTest {
        val fixture = opened()
        send(fixture, "Next")

        send(fixture, "And then?")

        val request = fixture.requests.last()
        // The system message, then the eight messages from the checkpoint to the reply before this one, then the question.
        assertEquals(10, request.messages.size)
        assertTrue(request.messages.first().text.endsWith("do not mention that it is a summary.\n\nGoal\nA trip."))
        assertEquals("And then?", request.messages.last().text)
        // The chat on screen and on disk is never shortened.
        assertEquals(34, fixture.subject.viewModel.value.conversation.messages.size)
        assertEquals(34, fixture.conversationStore.conversation(long.id)?.messages?.size)
    }

    @Test
    fun `a summary that cannot be made changes nothing and shows no error`() = runTest {
        val fixture = opened()
        fixture.summary = { throw IOException("The server went away") }

        send(fixture, "Next")

        assertEquals(1, fixture.summaryAskedCount)
        assertEquals(List(32) { null }, savedSummaries(fixture))
        assertTrue(summaries(fixture).all { it == null })
        assertNull(fixture.subject.viewModel.value.error)
        assertTrue(fixture.subject.summaryJobs.isEmpty())
    }

    @Test
    fun `a summary that arrives after its message was edited away is dropped`() = runTest {
        val fixture = opened()
        val gate = CompletableDeferred<Unit>()
        fixture.summary = {
            gate.await()
            "Goal\nA trip."
        }
        send(fixture, "Next")
        assertTrue(long.id in fixture.subject.summaryJobs)

        fixture.subject.editAction(long.messages[2].id)
        send(fixture, "Something else")
        gate.complete(Unit)
        advanceUntilIdle()

        val messages = fixture.subject.viewModel.value.conversation.messages
        assertEquals(listOf("Something else", "A reply."), messages.takeLast(2).map { it.text })
        assertEquals(4, messages.size)
        assertTrue(messages.all { it.contextSummary == null })
        assertEquals(List(4) { null }, savedSummaries(fixture))
    }

    @Test
    fun `a second reply while a summary is on its way does not ask for another`() = runTest {
        val fixture = opened()
        val gate = CompletableDeferred<Unit>()
        fixture.summary = {
            gate.await()
            "Goal\nA trip."
        }
        send(fixture, "Next")

        send(fixture, "And then?")
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, fixture.summaryAskedCount)
        assertEquals(34, fixture.subject.viewModel.value.conversation.messages.size)
        assertEquals("Goal\nA trip.", fixture.subject.viewModel.value.conversation.messages[24].contextSummary)
        assertEquals(listOf("Goal\nA trip."), savedSummaries(fixture).filterNotNull())
    }

    @Test
    fun `editing a message before the checkpoint drops it, and the chat is sent whole again`() = runTest {
        val fixture = opened()
        send(fixture, "Next")

        fixture.subject.editAction(long.messages[2].id)
        send(fixture, "Something else")

        assertNull(ChatCompactor.checkpointId(fixture.subject.viewModel.value.conversation.messages))
        assertEquals(4, fixture.subject.viewModel.value.conversation.messages.size)
    }

    @Test
    fun `a summary still on its way when the chat is deleted is given up, and writes nothing back`() = runTest {
        val fixture = opened()
        val gate = CompletableDeferred<Unit>()
        fixture.summary = {
            gate.await()
            "Goal\nA trip."
        }
        send(fixture, "Next")

        fixture.subject.deleteChatAction()
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(fixture.subject.summaryJobs.isEmpty())
        assertTrue(savedSummaries(fixture).all { it == null })
    }

    @Test
    fun `a summary asked for before its version was left is kept once that version is back`() = runTest {
        val fixture = opened()
        val gate = CompletableDeferred<Unit>()
        fixture.summary = {
            gate.await()
            "Goal\nA trip."
        }
        send(fixture, "Next")
        fixture.subject.editAction(long.messages[2].id)
        send(fixture, "Something else")

        fixture.subject.switchVersionAction(fixture.subject.viewModel.value.conversation.messages[2].id, -1)
        gate.complete(Unit)
        advanceUntilIdle()

        // The messages before the checkpoint are the very ones that were summarised.
        val conversation = fixture.subject.viewModel.value.conversation
        assertEquals(32, conversation.messages.size)
        assertEquals("Goal\nA trip.", conversation.messages[24].contextSummary)
        assertEquals(listOf("Goal\nA trip."), savedSummaries(fixture).filterNotNull())
        assertTrue(conversation.branches.flatMap { it.messages }.all { it.contextSummary == null })
    }

    /** The long chat with its first reply asked for twice, the second attempt shown. */
    private val twice = long.replacing(long.messages[1].copy(otherVersions = listOf(ReplyVersion("Another attempt.")), versionIndex = 1))

    @Test
    fun `using another attempt at a reply the summary covers drops the summary, so the next reply makes a fresh one`() = runTest {
        val fixture = opened(twice)
        send(fixture, "Next")
        assertNotNull(ChatCompactor.checkpointId(fixture.subject.viewModel.value.conversation.messages))

        fixture.subject.compareAction(long.messages[1].id)
        fixture.subject.useComparedVersionAction(0)
        advanceUntilIdle()

        assertEquals("Another attempt.", fixture.subject.viewModel.value.conversation.messages[1].text)
        assertNull(ChatCompactor.checkpointId(fixture.subject.viewModel.value.conversation.messages))
        assertEquals(List(32) { null }, savedSummaries(fixture))
    }

    @Test
    fun `a summary on its way when a reply is switched to another attempt is given up`() = runTest {
        val fixture = opened(twice)
        val gate = CompletableDeferred<Unit>()
        fixture.summary = {
            gate.await()
            "Goal\nA trip."
        }
        send(fixture, "Next")
        assertTrue(fixture.subject.summaryJobs.containsKey(long.id))

        fixture.subject.selectVersionAction(0, long.messages[1].id)
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(summaries(fixture).all { it == null })
        assertEquals(List(32) { null }, savedSummaries(fixture))
    }

    @Test
    fun `editing the message that carries the summary hands the summary on to the message that takes its place`() = runTest {
        val fixture = opened()
        send(fixture, "Next")

        fixture.subject.editAction(long.messages[24].id)
        send(fixture, "Something else")

        val messages = fixture.subject.viewModel.value.conversation.messages
        assertEquals(26, messages.size)
        assertEquals("Something else", messages[24].text)
        assertEquals("Goal\nA trip.", messages[24].contextSummary)
        assertTrue(messages[24].id != long.messages[24].id)
        assertEquals(messages[24].id, ChatCompactor.checkpointId(messages))
        assertEquals(listOf("Goal\nA trip."), savedSummaries(fixture).filterNotNull())
    }
}
