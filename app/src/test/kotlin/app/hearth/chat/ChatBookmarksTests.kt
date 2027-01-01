package app.hearth.chat

import app.hearth.domain.AttachedDocument
import app.hearth.domain.ChatDelta
import app.hearth.domain.Conversation
import app.hearth.domain.ImageCapabilities
import app.hearth.domain.ImageModelKind
import app.hearth.domain.Message
import app.hearth.domain.MessageId
import app.hearth.domain.MessageRole
import app.hearth.domain.ServerSettings
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Bookmarking messages of the open chat, listing them, going back to one, and what becomes of a bookmark as
 * messages are edited and replies asked for again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatBookmarksTests {
    private val garden = Conversation(
        title = "Garden",
        messages = listOf(
            Message(role = MessageRole.USER, text = "Tomatoes?", createdAt = -4000),
            Message(role = MessageRole.ASSISTANT, text = "Plant them in spring.", createdAt = -3000),
            Message(role = MessageRole.USER, text = "And basil?", createdAt = -2000),
            Message(role = MessageRole.ASSISTANT, text = "Beside them.", createdAt = -1000),
        ),
        createdAt = -4000,
        updatedAt = -1000,
    )

    /** The chat presenter open on the garden chat, over a model that replies at once. */
    private suspend fun TestScope.opened(chat: Conversation = garden): ChatPresenterFixture {
        val settings = ServerSettings(ollamaAddress = "chat.example", imageAddress = "pictures.example", isFollowUpsEnabled = false)
        val fixture = ChatPresenterFixture(this, settings, stored = listOf(chat))
        fixture.reply = listOf(ChatDelta.Text("A reply."))
        fixture.load()
        fixture.subject.selectConversationAction(chat.id)
        return fixture
    }

    private val ChatPresenterFixture.shown get() = subject.viewModel.value

    /** The saved copy of the garden chat. */
    private val ChatPresenterFixture.saved get() = conversationStore.conversation(garden.id)

    @Test
    fun `a message is bookmarked and the chat saved, and bookmarking it again takes the bookmark away`() = runTest {
        val fixture = opened()
        val reply = garden.messages[1]

        fixture.subject.toggleBookmarkAction(reply.id)
        advanceUntilIdle()

        assertEquals(listOf(false, true, false, false), fixture.shown.conversation.messages.map { it.isBookmarked })
        assertEquals(true, fixture.saved?.messages?.get(1)?.isBookmarked)
        // The chat keeps its place in the list: nothing was said in it.
        assertEquals(garden.updatedAt, fixture.saved?.updatedAt)

        fixture.subject.toggleBookmarkAction(reply.id)
        advanceUntilIdle()

        assertEquals(garden.messages, fixture.shown.conversation.messages)
        assertEquals(garden.messages, fixture.saved?.messages)
    }

    @Test
    fun `the list holds the bookmarked messages in the order of the chat, and opens only when there is one`() = runTest {
        val fixture = opened()

        fixture.subject.bookmarksAction()
        assertTrue(fixture.shown.bookmarks.isEmpty())
        assertFalse(fixture.shown.isBookmarksPresented)

        fixture.subject.toggleBookmarkAction(garden.messages[3].id)
        fixture.subject.toggleBookmarkAction(garden.messages[0].id)
        fixture.subject.bookmarksAction()

        assertEquals(listOf("Tomatoes?", "Beside them."), fixture.shown.bookmarks.map { it.text })
        assertTrue(fixture.shown.isBookmarksPresented)

        fixture.subject.dismissBookmarksAction()
        assertFalse(fixture.shown.isBookmarksPresented)
    }

    @Test
    fun `choosing a bookmark closes the list and asks for its message to be scrolled to, once`() = runTest {
        val fixture = opened()
        val question = garden.messages[0]
        fixture.subject.toggleBookmarkAction(question.id)
        fixture.subject.bookmarksAction()

        fixture.subject.showBookmarkAction(question.id)

        assertFalse(fixture.shown.isBookmarksPresented)
        assertEquals(question.id, fixture.shown.scrollRequestId)
        assertEquals(question.id, fixture.subject.takeScrollRequest())
        assertNull(fixture.subject.takeScrollRequest())
        assertNull(fixture.shown.scrollRequestId)

        // A message that is no longer in the thread is not asked for.
        fixture.subject.showBookmarkAction(MessageId.new())
        assertNull(fixture.shown.scrollRequestId)
    }

    @Test
    fun `taking the last bookmark away from the list closes it`() = runTest {
        val fixture = opened()
        fixture.subject.toggleBookmarkAction(garden.messages[0].id)
        fixture.subject.toggleBookmarkAction(garden.messages[1].id)
        fixture.subject.bookmarksAction()

        fixture.subject.toggleBookmarkAction(garden.messages[0].id)
        assertTrue(fixture.shown.isBookmarksPresented)

        fixture.subject.toggleBookmarkAction(garden.messages[1].id)
        assertFalse(fixture.shown.isBookmarksPresented)
        assertTrue(fixture.shown.bookmarks.isEmpty())
    }

    @Test
    fun `the list and a message asked for do not follow the user into another chat`() = runTest {
        val fixture = opened()
        fixture.subject.toggleBookmarkAction(garden.messages[0].id)
        fixture.subject.bookmarksAction()
        fixture.subject.showBookmarkAction(garden.messages[0].id)
        fixture.subject.bookmarksAction()

        fixture.subject.newChatAction()

        assertFalse(fixture.shown.isBookmarksPresented)
        assertNull(fixture.shown.scrollRequestId)
    }

    @Test
    fun `a bookmark stays with the message that was edited, and is listed again when its version is shown`() = runTest {
        val fixture = opened()
        val question = garden.messages[2]
        fixture.subject.toggleBookmarkAction(question.id)

        fixture.subject.editAction(question.id)
        fixture.subject.draftAction("And mint?")
        fixture.subject.sendAction()
        advanceUntilIdle()

        val edited = fixture.shown.conversation
        assertEquals(listOf("Tomatoes?", "Plant them in spring.", "And mint?", "A reply."), edited.messages.map { it.text })
        assertTrue(fixture.shown.bookmarks.isEmpty())
        assertEquals(listOf(true, false), edited.branches.first().messages.map { it.isBookmarked })
        assertEquals(edited.branches, fixture.saved?.branches)

        fixture.subject.switchVersionAction(edited.messages[2].id, -1)

        assertEquals(listOf(question.id), fixture.shown.bookmarks.map { it.id })
        assertTrue(fixture.shown.conversation.branches.flatMap { it.messages }.none { it.isBookmarked })
    }

    @Test
    fun `a bookmarked reply is still the bookmarked one when it is asked for again and its versions are stepped through`() = runTest {
        val fixture = opened()
        fixture.subject.toggleBookmarkAction(garden.messages[3].id)

        fixture.subject.regenerateAction()
        advanceUntilIdle()

        val again = fixture.shown.conversation.messages
        assertEquals(listOf("Tomatoes?", "Plant them in spring.", "And basil?", "A reply."), again.map { it.text })
        assertEquals(listOf(false, false, false, true), again.map { it.isBookmarked })
        assertEquals(listOf(false, false, false, true), fixture.saved?.messages?.map { it.isBookmarked })

        fixture.subject.selectVersionAction(0, again[3].id)
        advanceUntilIdle()

        assertEquals(listOf("Tomatoes?", "Plant them in spring.", "And basil?", "Beside them."), fixture.shown.conversation.messages.map { it.text })
        assertEquals(listOf(again[3].id), fixture.shown.bookmarks.map { it.id })
    }

    @Test
    fun `a bookmarked reply that is asked for again and comes to nothing is shown again with its bookmark`() = runTest {
        val fixture = opened()
        fixture.subject.toggleBookmarkAction(garden.messages[3].id)
        // The server goes away before a word of the new attempt arrives.
        fixture.reply = emptyList()

        fixture.subject.regenerateAction()
        advanceUntilIdle()

        assertEquals(listOf("Tomatoes?", "Plant them in spring.", "And basil?", "Beside them."), fixture.shown.conversation.messages.map { it.text })
        assertEquals(listOf(false, false, false, true), fixture.saved?.messages?.map { it.isBookmarked })
    }

    @Test
    fun `a bookmarked picture keeps its bookmark when it is asked for again`() = runTest {
        val picture = Message(role = MessageRole.ASSISTANT, text = "Made in 2 s", images = listOf("old"), createdAt = -500)
        val fixture = opened(garden.copy(messages = garden.messages.take(1) + picture))
        fixture.pictureCapabilities = ImageCapabilities(models = listOf(ImageModelKind.Z_IMAGE_TURBO))
        fixture.picture = { "new".toByteArray() }
        fixture.subject.toggleBookmarkAction(picture.id)

        fixture.subject.regenerateAction()
        advanceUntilIdle()

        assertEquals(listOf(listOf("new")), fixture.shown.bookmarks.map { it.images })
        assertEquals(listOf(false, true), fixture.saved?.messages?.map { it.isBookmarked })
    }

    /** The chat open with "And mint?" sent, over a model whose reply never finishes of its own accord. */
    private suspend fun TestScope.writing(chat: Conversation = garden): ChatPresenterFixture {
        val fixture = opened(chat)
        fixture.reply = listOf(ChatDelta.Text("Half a"))
        fixture.replyEnd = { awaitCancellation() }
        fixture.subject.draftAction("And mint?")
        fixture.subject.sendAction()
        advanceUntilIdle()
        return fixture
    }

    @Test
    fun `a bookmark made while a reply is being written is saved with the chat when the reply ends`() = runTest {
        val fixture = writing()
        val reply = fixture.shown.conversation.messages.last()
        assertEquals("Half a", reply.text)

        fixture.subject.toggleBookmarkAction(reply.id)
        fixture.subject.toggleBookmarkAction(garden.messages[0].id)
        advanceUntilIdle()
        // Nothing is saved yet: the reply is still on its way.
        assertEquals(garden.messages, fixture.saved?.messages)
        fixture.subject.stopAndWait()

        val kept = checkNotNull(fixture.saved)
        assertEquals(listOf("Tomatoes?", "Plant them in spring.", "And basil?", "Beside them.", "And mint?", "Half a"), kept.messages.map { it.text })
        assertEquals(listOf(garden.messages[0].id, reply.id), kept.messages.filter { it.isBookmarked }.map { it.id })
        assertEquals(kept.messages, fixture.shown.conversation.messages)
    }

    @Test
    fun `a bookmark made and one taken away while a reply is being written are kept when the chat is left before the reply ends`() = runTest {
        val fixture = writing(garden.replacing(garden.messages[1].bookmarked(0)))
        val reply = fixture.shown.conversation.messages.last()

        fixture.subject.toggleBookmarkAction(reply.id)
        fixture.subject.toggleBookmarkAction(garden.messages[0].id)
        fixture.subject.toggleBookmarkAction(garden.messages[1].id)
        fixture.subject.newChatAction()
        advanceUntilIdle()

        val kept = checkNotNull(fixture.saved)
        assertEquals(listOf("Tomatoes?", "Plant them in spring.", "And basil?", "Beside them.", "And mint?", "Half a"), kept.messages.map { it.text })
        assertEquals(listOf(garden.messages[0].id, reply.id), kept.messages.filter { it.isBookmarked }.map { it.id })
        assertTrue(fixture.subject.leftBookmarks.isEmpty())
    }

    @Test
    fun `bookmarks changed while a reply is being written are kept when the chat is left and opened again before the reply has wound up`() = runTest {
        val fixture = writing(garden.replacing(garden.messages[1].bookmarked(0)))
        val reply = fixture.shown.conversation.messages.last()
        fixture.subject.toggleBookmarkAction(reply.id)
        fixture.subject.toggleBookmarkAction(garden.messages[0].id)
        fixture.subject.toggleBookmarkAction(garden.messages[1].id)

        // Away and straight back, before the turn that was stopped has had its chance to write anything down.
        fixture.subject.newChatAction()
        fixture.subject.selectConversationAction(garden.id)
        // One made since coming back stands, whatever the chat held as it was left.
        fixture.subject.toggleBookmarkAction(garden.messages[2].id)
        advanceUntilIdle()

        val marked = listOf(garden.messages[0].id, garden.messages[2].id, reply.id)
        assertEquals(marked, fixture.shown.bookmarks.map { it.id })
        assertEquals(marked, fixture.saved?.messages.orEmpty().filter { it.isBookmarked }.map { it.id })
        assertTrue(fixture.subject.leftBookmarks.isEmpty())
    }

    /** The garden's first question answered with a bookmarked picture, which is being made again and never comes. */
    private suspend fun TestScope.drawingAgain(): ChatPresenterFixture {
        val picture = Message(role = MessageRole.ASSISTANT, text = "Made in 2 s", images = listOf("old"), createdAt = -500, bookmarkedAt = 5)
        val fixture = opened(garden.copy(messages = garden.messages.take(1) + picture))
        fixture.pictureCapabilities = ImageCapabilities(models = listOf(ImageModelKind.Z_IMAGE_TURBO))
        fixture.subject.regenerateAction()
        advanceUntilIdle()
        assertTrue(fixture.shown.isStreaming)
        return fixture
    }

    @Test
    fun `a bookmark taken away while its picture is made again stays away when the old picture is put back`() = runTest {
        val fixture = drawingAgain()
        val attempt = fixture.shown.conversation.messages.last()
        assertEquals(listOf(attempt.id), fixture.shown.bookmarks.map { it.id })

        fixture.subject.toggleBookmarkAction(attempt.id)
        fixture.subject.stopAndWait()

        assertEquals(listOf(emptyList(), listOf("old")), fixture.shown.conversation.messages.map { it.images })
        assertTrue(fixture.shown.bookmarks.isEmpty())
        assertEquals(fixture.shown.conversation.messages, fixture.saved?.messages)
    }

    @Test
    fun `bookmarks changed while a picture is made again are saved when the chat is left and no picture comes`() = runTest {
        val fixture = drawingAgain()
        val attempt = fixture.shown.conversation.messages.last()

        fixture.subject.toggleBookmarkAction(garden.messages[0].id)
        fixture.subject.toggleBookmarkAction(attempt.id)
        fixture.subject.newChatAction()
        advanceUntilIdle()

        assertEquals(listOf(emptyList(), listOf("old")), fixture.saved?.messages?.map { it.images })
        assertEquals(listOf(true, false), fixture.saved?.messages?.map { it.isBookmarked })
        assertTrue(fixture.subject.leftBookmarks.isEmpty())
    }

    @Test
    fun `a chat left while its picture is made again, with no bookmark changed, is left as it was saved, and nothing is kept for it`() = runTest {
        val fixture = drawingAgain()
        val before = fixture.saved

        fixture.subject.newChatAction()
        advanceUntilIdle()

        assertEquals(before, fixture.saved)
        assertTrue(fixture.subject.leftBookmarks.isEmpty())
    }

    @Test
    fun `the list closes when another device takes the last bookmark away, and stays open while one is left`() = runTest {
        val fixture = opened()
        fixture.subject.toggleBookmarkAction(garden.messages[0].id)
        fixture.subject.toggleBookmarkAction(garden.messages[1].id)
        advanceUntilIdle()
        fixture.subject.bookmarksAction()

        fixture.conversationStore.save(garden.replacing(garden.messages[1].bookmarked(7)))
        fixture.subject.conversationsChangedRemotely(setOf(garden.id))
        assertTrue(fixture.shown.isBookmarksPresented)

        fixture.conversationStore.save(garden)
        fixture.subject.conversationsChangedRemotely(setOf(garden.id))
        assertFalse(fixture.shown.isBookmarksPresented)
        assertTrue(fixture.shown.bookmarks.isEmpty())
    }

    @Test
    fun `the list shows a message's words on one line, and for one without words its picture or its file's name`() {
        val file = AttachedDocument(name = "notes.txt", text = "Water daily.")

        assertEquals("Tomatoes? And basil?", Message(role = MessageRole.USER, text = "Tomatoes?\n\nAnd basil?").bookmarkSnippet("Picture"))
        // Markdown is not drawn in the list, so its marks are left out, as they are beneath a chat a search found.
        assertEquals("Plan Water the beds daily", Message(role = MessageRole.ASSISTANT, text = "## Plan\n- **Water** the `beds` [daily](https://x.example)").bookmarkSnippet("Picture"))
        assertEquals("Picture", Message(role = MessageRole.USER, text = "", images = listOf("photo"), documents = listOf(file)).bookmarkSnippet("Picture"))
        assertEquals("notes.txt", Message(role = MessageRole.USER, text = "", documents = listOf(file)).bookmarkSnippet("Picture"))
    }

    @Test(timeout = 2_000)
    fun `the list reads only the beginning of a long message, however it is written`() {
        val long = Message(role = MessageRole.ASSISTANT, text = "**Water** " + "the beds ".repeat(1_000) + "LAST")
        val slow = listOf("\n ", "![", "[x](", "[](", "[", "_").map { Message(role = MessageRole.ASSISTANT, text = it.repeat(200_000)) }

        val snippet = long.bookmarkSnippet("Picture")

        assertTrue(snippet.startsWith("Water the beds the beds"))
        assertFalse("LAST" in snippet)
        assertTrue(snippet.length <= BOOKMARK_SNIPPET_LIMIT)
        slow.forEach { assertTrue(it.bookmarkSnippet("Picture").length <= BOOKMARK_SNIPPET_LIMIT) }
    }

    @Test
    fun `nothing kept for a chat that was left outlasts everything being erased`() = runTest {
        val fixture = opened()
        fixture.subject.leftBookmarks[0] = mapOf(garden.messages[0].id to 5L)

        fixture.subject.resetAction()

        assertTrue(fixture.subject.leftBookmarks.isEmpty())
    }
}
