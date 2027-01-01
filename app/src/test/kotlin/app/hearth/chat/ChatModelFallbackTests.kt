package app.hearth.chat

import app.hearth.domain.ChatModel
import app.hearth.domain.CloudProviderKind
import app.hearth.domain.Conversation
import app.hearth.domain.Message
import app.hearth.domain.MessageRole
import app.hearth.domain.ModelId
import app.hearth.domain.ServerSettings
import app.hearth.shared.CloudProvidersFixture
import app.hearth.shared.CloudProvidersFixture.Companion.SECRET
import app.hearth.shared.ErrorKind
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Which model a chat is left with when the one it was held with is not listed, and which model the short requests
 * beside a chat are sent to.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatModelFallbackTests {
    private val local = ChatModel(ModelId("gemma4:latest"))
    private val localChat = Conversation(title = "Private", modelId = local.id, messages = listOf(asked("A secret")))
    private val cloudChat = Conversation(title = "Cloud", modelId = ModelId("openai::gpt-x"), messages = listOf(asked("Hello")))
    /** A chat brought in from elsewhere, which names no model. */
    private val importedChat = Conversation(title = "Brought in", messages = listOf(asked("Something private")))
    private val withServer = ServerSettings(ollamaAddress = "https://a.example", defaultModelId = local.id, isFollowUpsEnabled = false)
    private val withoutServer = ServerSettings(ollamaAddress = "", isFollowUpsEnabled = false)

    private fun asked(text: String) = Message(role = MessageRole.USER, text = text)

    /** A chat presenter over a chat server with one model and cloud providers that each list one, `gpt-x`. */
    private class Opened(val cloud: CloudProvidersFixture, val fixture: ChatPresenterFixture) {
        val subject get() = fixture.subject
        val state get() = fixture.subject.viewModel.value
        val listed get() = fixture.subject.dependencies.modelStore.models.value.map { it.id.raw }
    }

    private fun TestScope.opened(settings: ServerSettings, serverModels: List<ChatModel> = listOf(local)): Opened {
        val cloud = CloudProvidersFixture(names = listOf("gpt-x"))
        val fixture = ChatPresenterFixture(
            this,
            settings,
            stored = listOf(localChat, cloudChat, importedChat),
            model = local,
            models = serverModels,
            cloudProviders = cloud.store,
        )
        return Opened(cloud, fixture)
    }

    @Test
    fun `with the server down a local chat is left with no model, never with a cloud provider's`() = runTest {
        val chat = opened(withServer)
        chat.cloud.store.saveKey(SECRET, CloudProviderKind.OPENAI)
        chat.fixture.isModelListFailing = true

        chat.fixture.load()

        // The default is the server's model, which is not listed: the provider's model does not take its place.
        assertEquals(listOf("openai::gpt-x"), chat.listed)
        assertNull(chat.state.selectedModel)
        assertNotNull(chat.state.error)

        // Nor does a cloud model chosen for another chat stay chosen when the local chat is opened.
        chat.subject.selectModelAction(chat.fixture.subject.dependencies.modelStore.models.value.first())
        chat.subject.selectConversationAction(localChat.id)
        assertNull(chat.state.selectedModel)
        chat.subject.draftAction("More of the secret")
        chat.subject.sendAction()
        advanceUntilIdle()
        assertEquals(listOf("A secret"), chat.state.conversation.messages.map { it.text })
        assertTrue(chat.fixture.requests.isEmpty() && chat.fixture.completions.isEmpty())

        // A new chat takes the default, which the user has since made the cloud model.
        chat.subject.newChatAction()
        assertEquals("openai::gpt-x", chat.state.selectedModel?.id?.raw)
    }

    @Test
    fun `opening a saved chat with no model while a provider model is selected does not keep the provider model`() = runTest {
        val chat = opened(withServer)
        chat.cloud.store.saveKey(SECRET, CloudProviderKind.OPENAI)
        chat.fixture.load()
        val cloudModel = chat.subject.dependencies.modelStore.models.value.first { !it.isOnServer }
        chat.subject.selectModelAction(cloudModel)

        chat.subject.selectConversationAction(importedChat.id)

        // The provider's model is the default by now, too: the chat is given the server's all the same.
        assertEquals(local, chat.state.selectedModel)
        chat.subject.draftAction("More of it")
        chat.subject.sendAction()
        advanceUntilIdle()
        assertEquals(listOf(local), chat.fixture.requests.map { it.model })

        // A new chat, with nothing in it yet, keeps the model that was chosen.
        chat.subject.selectModelAction(cloudModel)
        chat.subject.newChatAction()
        assertEquals(cloudModel, chat.state.selectedModel)
    }

    @Test
    fun `a saved chat with no model is left with none when the server lists none, even as the models are listed again`() = runTest {
        val chat = opened(withServer, serverModels = emptyList())
        chat.cloud.store.saveKey(SECRET, CloudProviderKind.OPENAI)
        chat.fixture.load()
        chat.subject.selectModelAction(chat.subject.dependencies.modelStore.models.value.single())

        chat.subject.selectConversationAction(importedChat.id)
        assertNull(chat.state.selectedModel)
        chat.subject.refreshModelsAction()

        assertNull(chat.state.selectedModel)
    }

    @Test
    fun `opening a saved chat with no model keeps the server's model that is selected`() = runTest {
        val other = ChatModel(ModelId("qwen4:latest"))
        val chat = opened(withServer, serverModels = listOf(local, other))
        chat.fixture.load()
        chat.subject.selectModelAction(other)
        // The default is another of the server's models: the one chosen is kept before it.
        chat.subject.updateSettings { it.copy(defaultModelId = local.id) }

        chat.subject.selectConversationAction(importedChat.id)

        assertEquals(other, chat.state.selectedModel)
    }

    @Test
    fun `the server's model is chosen while a cloud provider has yet to answer`() = runTest {
        val chat = opened(withServer)
        chat.cloud.store.saveKey(SECRET, CloudProviderKind.OPENAI)
        val answer = CompletableDeferred<Unit>()
        chat.cloud.answerDelay = { answer.await() }
        backgroundScope.launch { chat.subject.followModels() }

        val loading = launch { chat.fixture.load() }
        runCurrent()

        // The asking is not over, and the server's model is there to send to already.
        assertTrue(loading.isActive)
        assertEquals(listOf(local.id.raw), chat.listed)
        assertEquals(local, chat.state.selectedModel)

        answer.complete(Unit)
        advanceUntilIdle()
        // The provider's models, once listed, do not take the place of the one chosen.
        assertEquals(listOf(local.id.raw, "openai::gpt-x"), chat.listed)
        assertEquals(local, chat.state.selectedModel)
    }

    @Test
    fun `sending with no model says so and sends nothing`() = runTest {
        val chat = opened(withServer)
        chat.cloud.store.saveKey(SECRET, CloudProviderKind.OPENAI)
        chat.fixture.isModelListFailing = true
        chat.fixture.load()
        chat.subject.dismissErrorAction()

        chat.subject.followUpAction("Where is it?")
        advanceUntilIdle()

        assertEquals(ErrorKind.NO_MODEL, chat.state.error?.kind)
        assertTrue(chat.fixture.requests.isEmpty())
    }

    @Test
    fun `a cloud chat whose provider was removed is not moved to another provider`() = runTest {
        val chat = opened(withoutServer)
        chat.cloud.store.saveKey(SECRET, CloudProviderKind.OPENAI)
        chat.cloud.store.saveKey(SECRET, CloudProviderKind.ANTHROPIC)
        chat.fixture.load()
        chat.subject.selectConversationAction(cloudChat.id)
        assertEquals("openai::gpt-x", chat.state.selectedModel?.id?.raw)

        chat.cloud.store.removeKey(CloudProviderKind.OPENAI)
        chat.subject.refreshModelsAction()

        assertEquals(listOf("anthropic::gpt-x"), chat.listed)
        assertNull(chat.state.selectedModel)
    }

    @Test
    fun `a chat whose provider was removed falls back to the server's model`() = runTest {
        val chat = opened(withServer.copy(defaultModelId = null))
        chat.cloud.store.saveKey(SECRET, CloudProviderKind.OPENAI)
        chat.cloud.store.saveKey(SECRET, CloudProviderKind.ANTHROPIC)
        chat.fixture.load()
        chat.subject.selectConversationAction(cloudChat.id)
        assertEquals("openai::gpt-x", chat.state.selectedModel?.id?.raw)

        chat.cloud.store.removeKey(CloudProviderKind.OPENAI)
        chat.subject.refreshModelsAction()

        assertEquals(local, chat.state.selectedModel)
        assertNull(chat.state.error)
    }

    @Test
    fun `a key the keystore gives up only later is read when the app comes to the front`() = runTest {
        val chat = opened(withoutServer)
        chat.cloud.store.saveKey(SECRET, CloudProviderKind.OPENAI)
        chat.cloud.isLocked = true
        chat.cloud.store.rereadKeys()
        chat.fixture.load()
        assertTrue(chat.listed.isEmpty())
        assertNull(chat.state.selectedModel)
        // Nothing was asked of the provider while its key could not be read.
        assertTrue(chat.cloud.asked.isEmpty())

        chat.cloud.isLocked = false
        chat.subject.rereadCloudKeysAction()

        assertEquals("openai::gpt-x", chat.state.selectedModel?.id?.raw)
        // Coming to the front again with nothing changed asks nothing more.
        chat.subject.rereadCloudKeysAction()
        assertEquals(listOf(CloudProviderKind.OPENAI), chat.cloud.asked)
    }

    @Test
    fun `with a cloud provider and no chat server there is something to chat with, and side requests go to its model`() = runTest {
        val chat = opened(withoutServer, serverModels = emptyList())
        chat.cloud.store.saveKey(SECRET, CloudProviderKind.OPENAI)
        chat.fixture.title = { "A greeting" }

        chat.fixture.load()

        val chosen = assertNotNull(chat.state.selectedModel)
        assertEquals("openai::gpt-x", chosen.id.raw)
        assertNull(chat.state.error)
        assertEquals(chosen, chat.subject.sideRequestModel(chosen))
        chat.subject.draftAction("Hello")
        chat.subject.sendAction()
        advanceUntilIdle()
        assertEquals(listOf(chosen), chat.fixture.requests.map { it.model })
        assertEquals(listOf(chosen), chat.fixture.completions.map { it.model })
        assertEquals("A greeting", chat.state.conversation.title)
    }

    @Test
    fun `with a chat server the short requests beside a cloud chat go to the server's model, and the reply to the provider's`() = runTest {
        val passedOn = ChatModel(ModelId("glm-5.3:cloud"), isCloud = true)
        val chat = opened(withServer.copy(isFollowUpsEnabled = true, defaultModelId = passedOn.id), serverModels = listOf(passedOn, local))
        chat.cloud.store.saveKey(SECRET, CloudProviderKind.OPENAI)
        chat.fixture.load()
        val cloudModel = chat.subject.dependencies.modelStore.models.value.first { !it.isOnServer }
        chat.subject.newChatAction()
        chat.subject.selectModelAction(cloudModel)

        chat.subject.draftAction("Hello")
        chat.subject.sendAction()
        advanceUntilIdle()
        chat.subject.learnFromChatAction()
        advanceUntilIdle()

        assertEquals(listOf(cloudModel), chat.fixture.requests.map { it.model })
        // A model the server runs itself is preferred to one it passes on to the cloud, even when that is the default.
        assertTrue(chat.fixture.completions.size >= 2)
        assertEquals(setOf(local), chat.fixture.completions.map { it.model }.toSet())
    }

    @Test
    fun `a cloud chat beside a server that lists no model makes no short request at all`() = runTest {
        val chat = opened(withServer.copy(isFollowUpsEnabled = true), serverModels = emptyList())
        chat.cloud.store.saveKey(SECRET, CloudProviderKind.OPENAI)
        chat.fixture.load()
        val cloudModel = chat.subject.dependencies.modelStore.models.value.single()
        chat.subject.selectModelAction(cloudModel)

        chat.subject.draftAction("Hello")
        chat.subject.sendAction()
        advanceUntilIdle()

        assertEquals(listOf(cloudModel), chat.fixture.requests.map { it.model })
        assertTrue(chat.fixture.completions.isEmpty())
        assertNull(chat.subject.sideRequestModel(cloudModel))
    }
}
