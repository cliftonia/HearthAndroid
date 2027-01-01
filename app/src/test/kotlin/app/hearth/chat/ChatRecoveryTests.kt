package app.hearth.chat

import app.hearth.domain.ChatDelta
import app.hearth.domain.Conversation
import app.hearth.domain.ImageCapabilities
import app.hearth.domain.ImageModelKind
import app.hearth.domain.Message
import app.hearth.domain.MessageRole
import app.hearth.domain.ServerSettings
import app.hearth.domain.ThinkingLevel
import app.hearth.shared.ErrorKind
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** What is kept when another attempt fails or is stopped, what the banner's retry repeats, and what a spoken turn waits for. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatRecoveryTests {
    private val settings = ServerSettings(
        ollamaAddress = "chat.example",
        imageAddress = "pictures.example",
        speechAddress = "speech.example",
        isFollowUpsEnabled = false,
    )
    private val asked = Message(role = MessageRole.USER, text = "A fox in the snow")
    private val picture = Message(role = MessageRole.ASSISTANT, text = "Made in 9 s", images = listOf("the first fox"))
    private val foxes = Conversation(title = "Foxes", messages = listOf(asked, picture))
    private val tides = Conversation(
        title = "Tides",
        messages = listOf(Message(role = MessageRole.USER, text = "When is high tide?"), Message(role = MessageRole.ASSISTANT, text = "At noon.")),
    )

    private suspend fun opened(fixture: ChatPresenterFixture): ChatPresenter {
        fixture.load()
        fixture.subject.selectConversationAction(foxes.id)
        return fixture.subject
    }

    @Test
    fun `a picture is put back when another attempt at it fails`() = runTest {
        // The picture server offers no model, so the attempt fails.
        val fixture = ChatPresenterFixture(this, settings, stored = listOf(foxes))
        val subject = opened(fixture)

        subject.regenerateAction()
        advanceUntilIdle()

        assertEquals(listOf(asked, picture), subject.viewModel.value.conversation.messages)
        assertEquals(listOf(asked, picture), fixture.conversationStore.conversation(foxes.id)?.messages)
        assertEquals(ErrorKind.PICTURE_NO_MODEL, subject.viewModel.value.error?.kind)
    }

    @Test
    fun `a picture is put back when another attempt at it is stopped`() = runTest {
        val fixture = ChatPresenterFixture(this, settings, stored = listOf(foxes))
        fixture.pictureCapabilities = ImageCapabilities(models = listOf(ImageModelKind.Z_IMAGE_TURBO))
        val subject = opened(fixture)

        subject.regenerateAction()
        advanceUntilIdle()
        assertTrue(subject.viewModel.value.isStreaming)
        subject.stopAction()
        advanceUntilIdle()

        assertFalse(subject.viewModel.value.isStreaming)
        assertEquals(listOf(asked, picture), subject.viewModel.value.conversation.messages)
        assertEquals(listOf(asked, picture), fixture.conversationStore.conversation(foxes.id)?.messages)
    }

    @Test
    fun `a picture that another attempt replaces is not put back beside the new one`() = runTest {
        val fixture = ChatPresenterFixture(this, settings, stored = listOf(foxes))
        fixture.pictureCapabilities = ImageCapabilities(models = listOf(ImageModelKind.Z_IMAGE_TURBO))
        fixture.picture = { "the second fox".toByteArray() }
        val subject = opened(fixture)

        subject.regenerateAction()
        advanceUntilIdle()

        assertEquals(listOf(listOf(), listOf("the second fox")), subject.viewModel.value.conversation.messages.map { it.images })
    }

    @Test
    fun `a chat left while its reply is still coming is saved with the message and what had come of the reply`() = runTest {
        val fixture = ChatPresenterFixture(this, settings)
        fixture.reply = listOf(ChatDelta.Text("Paris is"))
        fixture.replyEnd = { awaitCancellation() }
        fixture.load()
        val subject = fixture.subject
        subject.draftAction("Capital of France?")
        subject.sendAction()
        advanceUntilIdle()
        assertTrue(subject.viewModel.value.isStreaming)
        val left = subject.viewModel.value.conversation.id
        assertNull(fixture.conversationStore.conversation(left))

        subject.newChatAction()
        advanceUntilIdle()

        val saved = assertNotNull(fixture.conversationStore.conversation(left))
        assertEquals(listOf("Capital of France?", "Paris is"), saved.messages.map { it.text })
        assertEquals("Capital of France?", saved.title)
        // The chat now open is told nothing of it.
        val open = subject.viewModel.value
        assertTrue(open.conversation.id != left && open.conversation.messages.isEmpty())
        assertFalse(open.isStreaming)
        assertNull(open.error)
    }

    @Test
    fun `a chat deleted while its reply is still coming stays deleted`() = runTest {
        val fixture = ChatPresenterFixture(this, settings)
        fixture.reply = listOf(ChatDelta.Text("Paris is"))
        fixture.replyEnd = { awaitCancellation() }
        fixture.load()
        val subject = fixture.subject
        subject.draftAction("Capital of France?")
        subject.sendAction()
        advanceUntilIdle()
        val deleted = subject.viewModel.value.conversation.id

        subject.conversationDeleted(deleted)
        advanceUntilIdle()

        assertNull(fixture.conversationStore.conversation(deleted))
    }

    @Test
    fun `a chat whose delete was undone still keeps a turn it is left in the middle of`() = runTest {
        val fixture = ChatPresenterFixture(this, settings)
        fixture.load()
        val subject = fixture.subject
        subject.draftAction("Capital of France?")
        subject.sendAction()
        advanceUntilIdle()
        val chat = subject.viewModel.value.conversation.id
        subject.deleteChatAction()
        advanceUntilIdle()
        fixture.undo.undoAction(assertNotNull(fixture.undo.held.value).serial)
        advanceUntilIdle()
        assertEquals(chat, subject.viewModel.value.conversation.id)

        fixture.reply = listOf(ChatDelta.Text("Rome is"))
        fixture.replyEnd = { awaitCancellation() }
        subject.draftAction("And of Italy?")
        subject.sendAction()
        advanceUntilIdle()
        subject.newChatAction()
        advanceUntilIdle()

        val saved = assertNotNull(fixture.conversationStore.conversation(chat))
        assertEquals(listOf("And of Italy?", "Rome is"), saved.messages.takeLast(2).map { it.text })
    }

    @Test
    fun `a chat left before any of its reply has come is saved with the message alone`() = runTest {
        val fixture = ChatPresenterFixture(this, settings)
        fixture.reply = listOf(ChatDelta.Text(""))
        fixture.replyEnd = { awaitCancellation() }
        fixture.load()
        val subject = fixture.subject
        subject.draftAction("Capital of France?")
        subject.sendAction()
        advanceUntilIdle()
        val left = subject.viewModel.value.conversation.id

        subject.newChatAction()
        advanceUntilIdle()

        assertEquals(listOf("Capital of France?"), fixture.conversationStore.conversation(left)?.messages?.map { it.text })
    }

    @Test
    fun `a chat left while its picture is being made is saved with the message, and one asked again keeps the picture it had`() = runTest {
        val fixture = ChatPresenterFixture(this, settings, stored = listOf(foxes))
        fixture.pictureCapabilities = ImageCapabilities(models = listOf(ImageModelKind.Z_IMAGE_TURBO))
        fixture.load()
        val subject = fixture.subject
        subject.togglePictureModeAction()
        subject.draftAction("An owl at dusk")
        subject.sendAction()
        advanceUntilIdle()
        assertTrue(subject.viewModel.value.isStreaming)
        val left = subject.viewModel.value.conversation.id

        subject.selectConversationAction(foxes.id)
        advanceUntilIdle()
        assertEquals(listOf("An owl at dusk"), fixture.conversationStore.conversation(left)?.messages?.map { it.text })

        subject.regenerateAction()
        advanceUntilIdle()
        subject.newChatAction()
        advanceUntilIdle()
        assertEquals(listOf(asked, picture), fixture.conversationStore.conversation(foxes.id)?.messages)
    }

    @Test
    fun `a chat left and opened again before its reply has wound up keeps the message and what had come of the reply`() = runTest {
        val fixture = ChatPresenterFixture(this, settings, stored = listOf(tides))
        fixture.reply = listOf(ChatDelta.Text("Paris is"))
        fixture.replyEnd = { awaitCancellation() }
        fixture.load()
        val subject = fixture.subject
        subject.selectConversationAction(tides.id)
        subject.draftAction("Capital of France?")
        subject.sendAction()
        advanceUntilIdle()
        assertTrue(subject.viewModel.value.isStreaming)

        // Away and straight back, before the turn that was stopped has had its chance to write anything down.
        subject.newChatAction()
        subject.selectConversationAction(tides.id)
        advanceUntilIdle()

        val texts = listOf("When is high tide?", "At noon.", "Capital of France?", "Paris is")
        val open = subject.viewModel.value
        assertEquals(tides.id, open.conversation.id)
        assertEquals(texts, open.conversation.messages.map { it.text })
        assertEquals(texts, fixture.conversationStore.conversation(tides.id)?.messages?.map { it.text })
        assertFalse(open.isStreaming)
        assertNull(open.error)
    }

    @Test
    fun `a chat left and opened again while its picture is being made keeps the message`() = runTest {
        val fixture = ChatPresenterFixture(this, settings, stored = listOf(tides))
        fixture.pictureCapabilities = ImageCapabilities(models = listOf(ImageModelKind.Z_IMAGE_TURBO))
        fixture.load()
        val subject = fixture.subject
        subject.selectConversationAction(tides.id)
        subject.togglePictureModeAction()
        subject.draftAction("An owl at dusk")
        subject.sendAction()
        advanceUntilIdle()
        assertTrue(subject.viewModel.value.isStreaming)

        subject.newChatAction()
        subject.selectConversationAction(tides.id)
        advanceUntilIdle()

        val texts = listOf("When is high tide?", "At noon.", "An owl at dusk")
        assertEquals(texts, subject.viewModel.value.conversation.messages.map { it.text })
        assertEquals(texts, fixture.conversationStore.conversation(tides.id)?.messages?.map { it.text })
        assertFalse(subject.viewModel.value.isStreaming)
    }

    @Test
    fun `a report left and opened again before it has wound up keeps the question`() = runTest {
        val research = settings.copy(searchAddress = "search.example")
        val fixture = ChatPresenterFixture(this, research, stored = listOf(tides))
        // Pages that would take a minute to arrive.
        fixture.page = {
            delay(60_000)
            ChatPresenterFixture.RESEARCH_PAGE
        }
        fixture.load()
        val subject = fixture.subject
        subject.selectConversationAction(tides.id)
        subject.toggleResearchAction()
        subject.draftAction("How do heat pumps work?")
        subject.sendAction()
        runCurrent()
        assertTrue(subject.viewModel.value.isStreaming)

        subject.newChatAction()
        subject.selectConversationAction(tides.id)
        advanceUntilIdle()

        val texts = listOf("When is high tide?", "At noon.", "How do heat pumps work?")
        assertEquals(texts, subject.viewModel.value.conversation.messages.map { it.text })
        assertEquals(texts, fixture.conversationStore.conversation(tides.id)?.messages?.map { it.text })
        assertFalse(subject.viewModel.value.isStreaming)
    }

    @Test
    fun `a setting that cannot be written is said, and does not bring the app down`() = runTest {
        val fixture = ChatPresenterFixture(this, settings)
        fixture.isSettingsSaveFailing = true

        fixture.subject.thinkingLevelAction(ThinkingLevel.HIGH)
        advanceUntilIdle()

        assertEquals(ThinkingLevel.HIGH, fixture.settingsStore.settings.value.thinkingLevel)
        assertEquals(ErrorKind.SETTINGS_SAVE_FAILED, fixture.subject.viewModel.value.error?.kind)
    }

    @Test
    fun `the banner's retry asks for the models again when that is what failed, and not for the last reply`() = runTest {
        val fixture = ChatPresenterFixture(this, settings)
        fixture.load()
        val subject = fixture.subject
        subject.draftAction("Capital of France?")
        subject.sendAction()
        advanceUntilIdle()
        fixture.isModelListFailing = true
        subject.refreshModelsAction()
        assertTrue(assertNotNull(subject.viewModel.value.error).canRetry)
        fixture.isModelListFailing = false
        val askedBefore = fixture.modelListCount

        subject.retryAction()
        advanceUntilIdle()

        assertEquals(askedBefore + 1, fixture.modelListCount)
        assertEquals(1, fixture.requests.size)
        assertNull(subject.viewModel.value.error)
        // With the models fetched again, the next retry is of a reply once more.
        fixture.reply = emptyList()
        subject.regenerateAction()
        advanceUntilIdle()
        subject.retryAction()
        advanceUntilIdle()
        assertEquals(askedBefore + 1, fixture.modelListCount)
        assertEquals(3, fixture.requests.size)
    }

    @Test
    fun `a failure to read a reply aloud offers no retry`() = runTest {
        val fixture = ChatPresenterFixture(this, settings, stored = listOf(Conversation(
            id = foxes.id,
            title = "Tides",
            messages = listOf(asked, Message(role = MessageRole.ASSISTANT, text = "High tide is at noon.")),
        )))
        val subject = opened(fixture)
        fixture.isSpeechFailing = true

        subject.speakAction(subject.viewModel.value.conversation.messages.last().id)
        advanceUntilIdle()

        val error = assertNotNull(subject.viewModel.value.error)
        assertEquals(ErrorKind.UNREACHABLE, error.kind)
        assertFalse(error.canRetry)
        assertNull(subject.viewModel.value.speakingMessageId)
    }

    @Test
    fun `a spoken turn in a new chat does not wait for the chat's name`() = runTest {
        val fixture = ChatPresenterFixture(this, settings)
        val name = CompletableDeferred<String>()
        fixture.title = { name.await() }
        fixture.load()
        val subject = fixture.subject

        val turn = launch { subject.submitSpoken("What is the capital of France?") {} }
        advanceUntilIdle()

        assertTrue(turn.isCompleted)
        name.complete("Capital of France")
        advanceUntilIdle()
        assertEquals("Capital of France", subject.viewModel.value.conversation.title)
        assertEquals("Capital of France", fixture.conversationStore.conversation(subject.viewModel.value.conversation.id)?.title)
    }
}
