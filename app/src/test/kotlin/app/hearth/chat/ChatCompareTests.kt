package app.hearth.chat

import app.hearth.domain.ChatDelta
import app.hearth.domain.ChatModel
import app.hearth.domain.Conversation
import app.hearth.domain.Message
import app.hearth.domain.MessageRole
import app.hearth.domain.ModelId
import app.hearth.domain.ReplyComparison
import app.hearth.domain.ReplyStatistics
import app.hearth.domain.ReplyStatisticsFormatter
import app.hearth.domain.ReplyVersion
import app.hearth.domain.allVersions
import app.hearth.domain.versionCount
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Asking another model for the last reply, choosing between the versions of a reply set beside each other, and the
 * speed and size each version keeps.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatCompareTests {
    private val own = ChatModel(ModelId("gemma4:latest"))
    private val other = ChatModel(ModelId("qwen3:cloud"), isCloud = true)
    private val garden = Conversation(
        title = "Garden",
        modelId = own.id,
        messages = listOf(
            Message(role = MessageRole.USER, text = "Tomatoes?"),
            Message(role = MessageRole.ASSISTANT, text = "Plant them in spring.", modelId = own.id),
        ),
    )
    private val fast = ReplyStatistics(outputTokens = 512, generationSeconds = 12.25, promptTokens = 1204)
    private val slow = ReplyStatistics(outputTokens = 1, generationSeconds = 0.5, promptTokens = 1)

    /** The figures the server gives as a reply ends; `null` for a server that gives none. */
    private var statistics: ReplyStatistics? = null

    /**
     * The chat presenter open on a saved chat of one question and one reply, over a server that offers two models and
     * answers in the name of whichever it is asked for.
     */
    private suspend fun TestScope.opened(): ChatPresenterFixture {
        val fixture = ChatPresenterFixture(this, stored = listOf(garden), model = own, models = listOf(own, other), cloudKey = "key")
        fixture.replyTo = { request ->
            listOf(ChatDelta.Text("An answer from ${request.model.displayName}.")) + listOfNotNull(statistics?.let(ChatDelta::Statistics))
        }
        fixture.load()
        fixture.subject.selectConversationAction(garden.id)
        return fixture
    }

    private fun TestScope.send(fixture: ChatPresenterFixture, text: String) {
        fixture.subject.draftAction(text)
        fixture.subject.sendAction()
        advanceUntilIdle()
    }

    private fun canAsk(fixture: ChatPresenterFixture, message: Message) = fixture.subject.viewModel.value.canAskAnotherModel(message, hasModels = true)

    // Asking another model

    @Test
    fun `asking another model adds a version written by it and leaves the chat's model as it was`() = runTest {
        val fixture = opened()

        fixture.subject.askAnotherModelAction(other)
        advanceUntilIdle()

        val conversation = fixture.subject.viewModel.value.conversation
        val reply = conversation.messages.last()
        assertEquals(listOf(other.id), fixture.requests.map { it.model.id })
        assertEquals(listOf("Tomatoes?", "An answer from qwen3."), conversation.messages.map { it.text })
        assertEquals(listOf("Plant them in spring.", "An answer from qwen3."), reply.allVersions.map { it.text })
        assertEquals(listOf(own.id, other.id), reply.allVersions.map { it.modelId })
        assertEquals(1 to other.id, reply.versionIndex to reply.modelId)
        assertEquals("qwen3", ReplyComparison.shownModelName(reply))
        assertEquals(own, fixture.subject.viewModel.value.selectedModel)
        assertEquals(own.id, conversation.modelId)
        assertEquals(conversation.messages, fixture.conversationStore.conversation(conversation.id)?.messages)
        // The plan is asked about after a cloud model answered, though the chat's own model draws nothing from it.
        assertEquals(1, fixture.cloudAskedCount)
    }

    @Test
    fun `trying again asks the chat's own model, and the next message is sent with it too`() = runTest {
        val fixture = opened()
        fixture.subject.askAnotherModelAction(other)
        advanceUntilIdle()

        fixture.subject.regenerateAction()
        advanceUntilIdle()
        send(fixture, "And basil?")

        val messages = fixture.subject.viewModel.value.conversation.messages
        assertEquals(listOf(other.id, own.id, own.id), fixture.requests.map { it.model.id })
        assertEquals(listOf(own.id, other.id, own.id), messages[1].allVersions.map { it.modelId })
        assertEquals(own.id, messages.last().modelId)
        assertEquals(1, fixture.cloudAskedCount)
    }

    @Test
    fun `another model that fails or says nothing leaves the reply as it was`() = runTest {
        listOf(true, false).forEach { isFailing ->
            val fixture = opened()
            // No pieces at all is a server that went away; a piece with nothing in it is a model that said nothing.
            fixture.replyTo = { if (isFailing) emptyList() else listOf(ChatDelta.Text("")) }

            fixture.subject.askAnotherModelAction(other)
            advanceUntilIdle()

            val reply = fixture.subject.viewModel.value.conversation.messages.last()
            assertEquals(listOf("Tomatoes?", "Plant them in spring."), fixture.subject.viewModel.value.conversation.messages.map { it.text })
            assertEquals(Triple(1, 0, own.id), Triple(reply.versionCount, reply.versionIndex, reply.modelId))
            assertEquals(isFailing, fixture.subject.viewModel.value.error != null)
            assertEquals(own, fixture.subject.viewModel.value.selectedModel)
            assertEquals(listOf("Tomatoes?", "Plant them in spring."), fixture.conversationStore.conversation(garden.id)?.messages?.map { it.text })
        }
    }

    @Test
    fun `another model is offered for the last reply alone, and not while editing or making pictures`() = runTest {
        val fixture = opened()
        send(fixture, "And basil?")
        val messages = fixture.subject.viewModel.value.conversation.messages

        assertEquals(listOf(false, false, false, true), messages.map { canAsk(fixture, it) })
        assertFalse(fixture.subject.viewModel.value.canAskAnotherModel(messages[3], hasModels = false))

        fixture.subject.editAction(messages[0].id)
        assertFalse(canAsk(fixture, messages[3]))
        fixture.subject.cancelEditAction()
        fixture.subject.state.update { it.copy(isPictureMode = true) }
        assertFalse(canAsk(fixture, messages[3]))
        fixture.subject.askAnotherModelAction(other)
        advanceUntilIdle()
        assertEquals(messages, fixture.subject.viewModel.value.conversation.messages)
    }

    @Test
    fun `another model is not offered for a report or a picture`() = runTest {
        val fixture = opened()
        val report = Message(role = MessageRole.ASSISTANT, text = "A report.", isResearch = true)
        val picture = Message(role = MessageRole.ASSISTANT, text = "", images = listOf("a picture"))

        listOf(report, picture).forEach { reply ->
            fixture.subject.state.update { it.copy(conversation = it.conversation.copy(messages = listOf(garden.messages[0], reply))) }
            assertFalse(canAsk(fixture, reply))
        }
    }

    @Test
    fun `nothing is asked of another model, or compared, while a reply is being written`() = runTest {
        val earlier = Message(role = MessageRole.ASSISTANT, text = "b", otherVersions = listOf(ReplyVersion("a")), versionIndex = 1)
        val fixture = opened()
        fixture.subject.state.update { it.copy(conversation = it.conversation.copy(messages = listOf(garden.messages[0], earlier))) }
        // The next reply never finishes of its own accord.
        fixture.replyTo = { listOf(ChatDelta.Text("Half a")) }
        fixture.replyEnd = { awaitCancellation() }
        send(fixture, "And mint?")
        val writing = fixture.subject.viewModel.value.conversation.messages.last()

        fixture.subject.askAnotherModelAction(other)
        fixture.subject.compareAction(earlier.id)
        advanceUntilIdle()

        val viewModel = fixture.subject.viewModel.value
        assertTrue(viewModel.isStreaming)
        assertFalse(canAsk(fixture, writing))
        assertFalse(viewModel.canCompare(earlier))
        assertNull(viewModel.comparedMessageId)
        assertEquals(listOf("Tomatoes?", "b", "And mint?", "Half a"), viewModel.conversation.messages.map { it.text })
        fixture.subject.stopAction()
        advanceUntilIdle()
    }

    // Comparing

    @Test
    fun `using an answer from the comparison shows that version in the chat and closes the sheet`() = runTest {
        val fixture = opened()
        fixture.subject.askAnotherModelAction(other)
        advanceUntilIdle()
        val reply = fixture.subject.viewModel.value.conversation.messages.last()

        fixture.subject.compareAction(reply.id)
        assertEquals(reply, fixture.subject.viewModel.value.comparedMessage)

        fixture.subject.useComparedVersionAction(0)
        advanceUntilIdle()

        val chosen = fixture.subject.viewModel.value.conversation.messages.last()
        assertNull(fixture.subject.viewModel.value.comparedMessageId)
        assertEquals(Triple("Plant them in spring.", 0, own.id), Triple(chosen.text, chosen.versionIndex, chosen.modelId))
        assertEquals(reply.allVersions, chosen.allVersions)
        assertEquals(chosen, fixture.conversationStore.conversation(garden.id)?.messages?.last())
    }

    @Test
    fun `a reply with one version has nothing to compare, and a comparison put away leaves the chat as it was`() = runTest {
        val fixture = opened()

        fixture.subject.compareAction(garden.messages[1].id)

        assertFalse(fixture.subject.viewModel.value.canCompare(garden.messages[1]))
        assertNull(fixture.subject.viewModel.value.comparedMessageId)

        fixture.subject.askAnotherModelAction(other)
        advanceUntilIdle()
        val conversation = fixture.subject.viewModel.value.conversation
        fixture.subject.compareAction(conversation.messages.last().id)
        fixture.subject.dismissCompareAction()
        assertNull(fixture.subject.viewModel.value.comparedMessageId)
        assertEquals(conversation, fixture.subject.viewModel.value.conversation)
    }

    // Speed and size

    @Test
    fun `a finished reply keeps the server's figures, and they are saved with it`() = runTest {
        val fixture = opened()
        statistics = fast

        send(fixture, "And basil?")

        val reply = fixture.subject.viewModel.value.conversation.messages.last()
        assertEquals("An answer from gemma4.", reply.text)
        // The fixture's clock stands still, so the first word is timed at nothing.
        assertEquals(fast.timed(0.0), reply.statistics)
        assertEquals(reply.statistics, fixture.conversationStore.conversation(garden.id)?.messages?.last()?.statistics)
    }

    @Test
    fun `each version of a reply keeps its own figures, and one from a server that gives none keeps none`() = runTest {
        val fixture = opened()
        statistics = fast
        fixture.subject.askAnotherModelAction(other)
        advanceUntilIdle()
        statistics = slow

        fixture.subject.regenerateAction()
        advanceUntilIdle()

        val reply = fixture.subject.viewModel.value.conversation.messages.last()
        assertEquals(listOf(null, 512, 1), reply.allVersions.map { it.statistics?.outputTokens })
        fixture.subject.selectVersionAction(1, reply.id)
        val shown = assertNotNull(fixture.subject.viewModel.value.conversation.messages.lastOrNull())
        assertEquals(512, shown.statistics?.outputTokens)
        assertEquals(listOf(null, 512, 1), shown.allVersions.map { it.statistics?.outputTokens })
    }

    @Test
    fun `a reply that is stopped keeps what arrived and no figures`() = runTest {
        val fixture = opened()
        statistics = fast
        fixture.replyEnd = { awaitCancellation() }
        send(fixture, "And basil?")

        fixture.subject.stopAction()
        advanceUntilIdle()

        val reply = fixture.subject.viewModel.value.conversation.messages.last()
        assertEquals("An answer from gemma4.", reply.text)
        assertNull(reply.statistics)
        assertNull(fixture.conversationStore.conversation(garden.id)?.messages?.last()?.statistics)
    }

    @Test
    fun `the line names the known figures in order, leaving out the ones that are not known`() {
        val formatter = ReplyStatisticsFormatter(Locale.US)
        val full = formatter.parts(fast.timed(0.75))
        val single = formatter.parts(slow)

        assertEquals(
            listOf("42", "512", "1,204", "0.8"),
            listOfNotNull(full.tokensPerSecond, full.outputTokens?.let(formatter::count), full.promptTokens?.let(formatter::count), full.firstWordSeconds),
        )
        assertEquals(
            listOf("2.0", "1", "1"),
            listOfNotNull(single.tokensPerSecond, single.outputTokens?.toString(), single.promptTokens?.toString(), single.firstWordSeconds),
        )
    }
}
