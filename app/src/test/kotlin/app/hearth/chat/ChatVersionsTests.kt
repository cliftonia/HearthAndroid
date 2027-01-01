package app.hearth.chat

import app.hearth.domain.ChatDelta
import app.hearth.domain.Conversation
import app.hearth.domain.Message
import app.hearth.domain.MessageRole
import app.hearth.domain.allVersions
import app.hearth.domain.versionCount
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Editing a sent message keeps what it replaces as another version of the chat, which can be stepped back to. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatVersionsTests {
    private val garden = Conversation(
        title = "Garden",
        messages = listOf(
            Message(role = MessageRole.USER, text = "Tomatoes?", createdAt = -2000),
            Message(role = MessageRole.ASSISTANT, text = "Plant them in spring.", createdAt = -1000),
        ),
    )

    /** The chat presenter open on the garden chat, with its question edited and answered again. */
    private suspend fun TestScope.edited(): ChatPresenterFixture {
        val fixture = ChatPresenterFixture(this, stored = listOf(garden))
        fixture.reply = listOf(ChatDelta.Text("A reply."))
        fixture.load()
        fixture.subject.selectConversationAction(garden.id)
        fixture.subject.editAction(garden.messages[0].id)
        fixture.subject.draftAction("Basil?")
        fixture.subject.sendAction()
        advanceUntilIdle()
        return fixture
    }

    private fun place(fixture: ChatPresenterFixture, index: Int): String? {
        val viewModel = fixture.subject.viewModel.value
        return viewModel.versionPlace(viewModel.conversation.messages[index].id)?.let { "${it.index + 1}/${it.count}" }
    }

    @Test
    fun `editing a message keeps the one it replaces, and its reply, as the first of two versions`() = runTest {
        val fixture = edited()

        val conversation = fixture.subject.viewModel.value.conversation
        assertEquals(listOf("Basil?", "A reply."), conversation.messages.map { it.text })
        assertEquals(listOf(garden.messages), conversation.branches.map { it.messages })
        assertEquals("2/2", place(fixture, 0))
        assertNull(place(fixture, 1))
        assertEquals(conversation.branches, fixture.conversationStore.conversation(conversation.id)?.branches)
        assertNull(fixture.subject.viewModel.value.editingMessageId)
    }

    @Test
    fun `asking again keeps the reply's earlier attempt and leaves the versions of the chat alone`() = runTest {
        val fixture = edited()

        fixture.subject.regenerateAction()
        advanceUntilIdle()

        val conversation = fixture.subject.viewModel.value.conversation
        assertEquals(listOf("Basil?", "A reply."), conversation.messages.map { it.text })
        assertEquals(2, conversation.messages.last().versionCount)
        assertEquals(listOf(garden.messages), conversation.branches.map { it.messages })
        assertEquals("2/2", place(fixture, 0))

        // The reply's own attempts leave with its version of the chat, and come back with it.
        fixture.subject.switchVersionAction(conversation.messages[0].id, -1)
        assertEquals(garden.messages, fixture.subject.viewModel.value.conversation.messages)
        fixture.subject.switchVersionAction(garden.messages[0].id, 1)
        assertEquals(conversation.messages, fixture.subject.viewModel.value.conversation.messages)
        assertEquals(2, fixture.subject.viewModel.value.conversation.messages.last().allVersions.size)
    }

    @Test
    fun `stepping to the other version swaps the thread, clears the suggestions and saves the chat`() = runTest {
        val fixture = edited()
        val edited = fixture.subject.viewModel.value.conversation.messages
        fixture.subject.state.update { it.copy(followUps = listOf("And oregano?")) }

        fixture.subject.switchVersionAction(edited[0].id, -1)
        advanceUntilIdle()

        val conversation = fixture.subject.viewModel.value.conversation
        assertEquals(garden.messages, conversation.messages)
        assertEquals(listOf(edited), conversation.branches.map { it.messages })
        assertEquals("1/2", place(fixture, 0))
        assertTrue(fixture.subject.viewModel.value.followUps.isEmpty())
        assertEquals(garden.messages, fixture.conversationStore.conversation(conversation.id)?.messages)
        assertEquals(conversation.branches, fixture.conversationStore.conversation(conversation.id)?.branches)

        fixture.subject.switchVersionAction(garden.messages[0].id, 1)
        assertEquals(edited, fixture.subject.viewModel.value.conversation.messages)
    }

    @Test
    fun `nothing is stepped to while a message is being edited`() = runTest {
        val fixture = edited()
        val edited = fixture.subject.viewModel.value.conversation
        fixture.subject.editAction(edited.messages[0].id)

        fixture.subject.switchVersionAction(edited.messages[0].id, -1)

        assertFalse(fixture.subject.viewModel.value.canSwitchVersion)
        assertEquals(edited, fixture.subject.viewModel.value.conversation)
    }

    @Test
    fun `nothing is stepped to while a reply is being written`() = runTest {
        val fixture = edited()
        val edited = fixture.subject.viewModel.value.conversation
        // The next reply never finishes of its own accord.
        fixture.reply = listOf(ChatDelta.Text("Half a"))
        fixture.replyEnd = { awaitCancellation() }
        fixture.subject.draftAction("And mint?")
        fixture.subject.sendAction()
        advanceUntilIdle()

        fixture.subject.switchVersionAction(edited.messages[0].id, -1)

        assertTrue(fixture.subject.viewModel.value.isStreaming)
        assertFalse(fixture.subject.viewModel.value.canSwitchVersion)
        assertEquals(listOf("Basil?", "A reply.", "And mint?", "Half a"), fixture.subject.viewModel.value.conversation.messages.map { it.text })
        fixture.subject.stopAction()
        advanceUntilIdle()
    }

    @Test
    fun `the other versions of a chat are still there after it is left and opened again`() = runTest {
        val fixture = edited()
        val branches = fixture.subject.viewModel.value.conversation.branches

        fixture.subject.newChatAction()
        fixture.subject.selectConversationAction(garden.id)

        assertEquals(branches, fixture.subject.viewModel.value.conversation.branches)
        assertEquals("2/2", place(fixture, 0))
    }
}
