package app.hearth.chat

import app.hearth.domain.Conversation
import app.hearth.domain.ImageCapabilities
import app.hearth.domain.ImageModelKind
import app.hearth.domain.Message
import app.hearth.domain.MessageRole
import app.hearth.domain.ServerSettings
import app.hearth.shared.ErrorKind
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** What is kept when another attempt fails or is stopped, what the banner's retry repeats, and what a spoken turn waits for. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatRecoveryTests {
    private val settings = ServerSettings(ollamaAddress = "chat.example", imageAddress = "pictures.example", speechAddress = "speech.example", isFollowUpsEnabled = false)
    private val asked = Message(role = MessageRole.USER, text = "A fox in the snow")
    private val picture = Message(role = MessageRole.ASSISTANT, text = "Made in 9 s", images = listOf("the first fox"))
    private val foxes = Conversation(title = "Foxes", messages = listOf(asked, picture))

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
        val fixture = ChatPresenterFixture(this, settings, stored = listOf(Conversation(id = foxes.id, title = "Tides", messages = listOf(asked, Message(role = MessageRole.ASSISTANT, text = "High tide is at noon.")))))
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
