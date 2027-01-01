package app.hearth.chat

import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.Message
import app.hearth.domain.MessageId
import app.hearth.domain.MessageRole
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Opening a chat at one of its messages, as a search across the chats asks, through the request a bookmark makes too. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatJumpTests {
    private val garden = Conversation(
        title = "Garden",
        messages = listOf(
            Message(role = MessageRole.USER, text = "When do I plant tomatoes?"),
            Message(role = MessageRole.ASSISTANT, text = "Plant the tomatoes in spring, once the frost has passed."),
        ),
    )
    private val boat = Conversation(title = "Boat", messages = listOf(Message(role = MessageRole.USER, text = "Paint the hull.")))

    /** The chat screen on a new chat, over a store that holds the two chats. */
    private suspend fun TestScope.makeTestSubject(): ChatPresenter {
        val fixture = ChatPresenterFixture(this, stored = listOf(garden, boat))
        fixture.load()
        return fixture.subject
    }

    private val ChatPresenter.shown get() = viewModel.value

    @Test
    fun `a chat opened at a message is shown and asked to scroll to it, once`() = runTest {
        val subject = makeTestSubject()
        val reply = garden.messages[1]

        subject.openAction(garden.id, reply.id)

        assertEquals(garden.id, subject.shown.conversation.id)
        assertEquals(reply.id, subject.shown.scrollRequestId)
        assertEquals(reply.id, subject.takeScrollRequest())
        assertNull(subject.takeScrollRequest())

        // The chat that is already open is not opened again, and still goes to the message.
        subject.openAction(garden.id, garden.messages[0].id)
        assertEquals(garden.messages[0].id, subject.shown.scrollRequestId)
    }

    @Test
    fun `a message that has gone from the chat since it was found is not scrolled to, nor one of a chat that has gone`() = runTest {
        val subject = makeTestSubject()

        // The message was deleted, or its version set aside, after the search found it.
        subject.openAction(garden.id, MessageId.new())
        assertEquals(garden.id, subject.shown.conversation.id)
        assertNull(subject.shown.scrollRequestId)

        // The chat itself was deleted: the open chat stays, and is not searched for the other chat's message.
        subject.openAction(ConversationId.new(), garden.messages[0].id)
        assertEquals(garden.id, subject.shown.conversation.id)
        assertNull(subject.shown.scrollRequestId)
    }

    @Test
    fun `a message still to be scrolled to is forgotten when another chat is opened`() = runTest {
        val subject = makeTestSubject()
        subject.openAction(garden.id, garden.messages[1].id)

        subject.openAction(boat.id, null)

        assertEquals(boat.id, subject.shown.conversation.id)
        assertNull(subject.shown.scrollRequestId)
    }
}
