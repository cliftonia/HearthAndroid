package app.hearth.chat

import app.hearth.domain.ChatModel
import app.hearth.domain.CloudConsent
import app.hearth.domain.CloudKeyVault
import app.hearth.domain.CloudProviderDataProvider
import app.hearth.domain.CloudProviderStore
import app.hearth.domain.CloudRecipientKind
import app.hearth.domain.ChatTransport
import app.hearth.domain.Message
import app.hearth.domain.MessageRole
import app.hearth.domain.ModelId
import app.hearth.domain.versionCount
import app.hearth.shared.ErrorKind
import app.hearth.shared.ReplyReportReason
import app.hearth.shared.replyReportText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The user is asked before a chat first goes to anyone but their own server, and loses nothing by refusing. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatConsentTests {
    private val own = ChatModel(ModelId("gemma4:latest"))
    private val cloud = ChatModel(ModelId("qwen3:cloud"), isCloud = true)

    private suspend fun TestScope.opened(model: ChatModel, models: List<ChatModel> = listOf(own, cloud)): ChatPresenterFixture {
        val provider = CloudProviderDataProvider(
            CloudKeyVault.inMemory(), { null }, {}, { ChatTransport.unavailable }, CloudConsent.inMemory(emptySet()),
        )
        val fixture = ChatPresenterFixture(this, model = model, models = models, cloudProviders = CloudProviderStore(provider))
        fixture.load()
        if (models.isNotEmpty()) fixture.subject.selectModelAction(model)
        fixture.subject.draftAction("Hello")
        advanceUntilIdle()
        return fixture
    }

    private val ChatPresenterFixture.state get() = subject.viewModel.value

    @Test
    fun `a message to a cloud model waits for an answer, and goes once allowed`() = runTest {
        val fixture = opened(cloud)

        fixture.subject.sendAction()
        advanceUntilIdle()
        assertEquals(CloudRecipientKind.ServerCloud, fixture.state.consentRecipient)
        assertEquals("Hello", fixture.state.draft)
        assertTrue(fixture.requests.isEmpty())

        fixture.subject.giveConsentAction()
        advanceUntilIdle()
        assertNull(fixture.state.consentRecipient)
        assertEquals(1, fixture.requests.size)
        assertEquals("", fixture.state.draft)

        fixture.subject.draftAction("Again")
        fixture.subject.sendAction()
        advanceUntilIdle()
        assertEquals(2, fixture.requests.size)
    }

    @Test
    fun `a voice conversation with a cloud model waits for an answer too`() = runTest {
        val fixture = opened(cloud)
        var hasBegun = false

        assertFalse(fixture.subject.canBeginVoice { hasBegun = true })
        assertEquals(CloudRecipientKind.ServerCloud, fixture.state.consentRecipient)
        assertFalse(hasBegun)

        fixture.subject.giveConsentAction()
        assertTrue(hasBegun && fixture.subject.canBeginVoice {})
    }

    @Test
    fun `what is shared into the message, or another chat, takes the question back`() = runTest {
        val fixture = opened(cloud)

        fixture.subject.sendAction()
        fixture.subject.receiveSharedAction("Shared", emptyList(), emptyList(), 0)
        fixture.subject.giveConsentAction()
        advanceUntilIdle()
        assertNull(fixture.state.consentRecipient)
        assertEquals("Hello\nShared", fixture.state.draft)

        fixture.subject.sendAction()
        fixture.subject.newChatAction()
        fixture.subject.giveConsentAction()
        advanceUntilIdle()
        assertNull(fixture.state.consentRecipient)
        assertTrue(fixture.requests.isEmpty())
    }

    @Test
    fun `refusing keeps the message in the composer, and the next send asks again`() = runTest {
        val fixture = opened(cloud)

        fixture.subject.sendAction()
        fixture.subject.refuseConsentAction()
        fixture.subject.giveConsentAction()
        advanceUntilIdle()
        assertEquals("Hello", fixture.state.draft)
        assertTrue(fixture.requests.isEmpty())

        fixture.subject.sendAction()
        assertEquals(CloudRecipientKind.ServerCloud, fixture.state.consentRecipient)
    }

    @Test
    fun `asking a cloud model for another version waits too, and keeps the first reply`() = runTest {
        val fixture = opened(own)
        fixture.subject.sendAction()
        advanceUntilIdle()

        fixture.subject.askAnotherModelAction(cloud)
        advanceUntilIdle()
        assertEquals(1, fixture.state.conversation.messages.last().versionCount)

        fixture.subject.giveConsentAction()
        advanceUntilIdle()
        assertEquals(2, fixture.state.conversation.messages.last().versionCount)
    }

    @Test
    fun `a server with no models says so as the chat opens, and what is written stays`() = runTest {
        val fixture = opened(own, models = emptyList())

        assertEquals(ErrorKind.NO_MODELS_ON_SERVER, fixture.state.error?.kind)
        assertEquals("Hello", fixture.state.draft)
    }

    @Test
    fun `a report says why, by which model and what was said, and not what was asked`() {
        val reply = Message(role = MessageRole.ASSISTANT, text = "Drink bleach.", modelId = own.id)

        assertEquals(
            "Reason: Harmful or dangerous\n\nNote: Never do this\n\nModel: gemma4\n\nReply:\nDrink bleach.",
            replyReportText(reply, ReplyReportReason.HARMFUL, " Never do this "),
        )
    }
}
