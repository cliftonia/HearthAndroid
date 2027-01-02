package app.hearth.domain

import app.hearth.data.ApiKey
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** How a request finds the transport for its model, and what a turn with a cloud provider's model is sent. */
class ChatRouterTests {
    /** A router over transports that only say who they are and where they were sent. */
    private class Fixture(custom: CustomProvider? = null) {
        val calls = mutableListOf<String>()
        val endpoints = mutableListOf<CloudEndpoint>()
        val requests = mutableListOf<ChatRequest>()
        val keys = CloudKeyVault.inMemory()
        val cloud = CloudProviderDataProvider(keys, loadCustom = { custom }, saveCustom = {}, transport = { transport(it.raw) })

        val subject: ChatDataProvider
            get() = ChatDataProvider.routed(
                ChatRouter(server = transport("server"), cloud = cloud.transport, endpoint = cloud::endpoint, isAllowed = cloud.consent::isGiven),
            )

        private fun transport(name: String) = ChatTransport(
            fetchModels = { emptyList() },
            streamChat = { endpoint, request ->
                calls += name
                endpoints += endpoint
                requests += request
                flowOf(ChatDelta.Text("Hello from $name"))
            },
            complete = { endpoint, _ ->
                calls += name
                endpoints += endpoint
                "Title from $name"
            },
            contextLimit = { _, _ -> if (name == "server") 8000 else 200_000 },
        )
    }

    private val local = ChatModel(ModelId("gemma4:latest"), canThink = true, canUseTools = true)

    private fun model(provider: CloudProviderKind) = ChatModel(ModelAddress.of(provider, "model-1").id)

    private fun key(text: String) = checkNotNull(ApiKey.of(text))

    @Test
    fun `a server's model goes to the server, at the server's address and with no key`() = runTest {
        val fixture = Fixture()

        val deltas = fixture.subject.streamChat(SERVER, ChatRequest(local, emptyList())).toList()

        assertEquals(listOf<ChatDelta>(ChatDelta.Text("Hello from server")), deltas)
        assertEquals(listOf(CloudEndpoint(SERVER)), fixture.endpoints)
        assertFalse(fixture.endpoints.single().hasKey)
    }

    @Test
    fun `a provider's model goes to that provider, at its own address and with its own key`() = runTest {
        for (provider in CloudProviderKind.entries - CloudProviderKind.CUSTOM) {
            val fixture = Fixture()
            fixture.keys.write(provider, key(SECRET + provider.raw))
            val subject = fixture.subject

            val deltas = subject.streamChat(SERVER, ChatRequest(model(provider), emptyList())).toList()
            val title = subject.complete(null, ChatRequest(model(provider), emptyList()))
            val limit = subject.contextLimit(null, model(provider))

            assertEquals(listOf<ChatDelta>(ChatDelta.Text("Hello from ${provider.raw}")), deltas)
            assertEquals("Title from ${provider.raw}", title)
            assertEquals(200_000, limit)
            assertEquals(listOf(provider.raw, provider.raw), fixture.calls)
            assertTrue(fixture.endpoints.all { it.baseUrl == provider.fixedUrl && it.key?.revealed == SECRET + provider.raw })
            assertTrue(provider.fixedUrl.orEmpty().startsWith("https://"))
        }
    }

    @Test
    fun `each provider is reached at its own host`() {
        assertEquals("https://api.openai.com/v1", CloudProviderKind.OPENAI.fixedUrl)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai", CloudProviderKind.GEMINI.fixedUrl)
        assertEquals("https://openrouter.ai/api/v1", CloudProviderKind.OPENROUTER.fixedUrl)
        assertEquals("https://api.anthropic.com", CloudProviderKind.ANTHROPIC.fixedUrl)
        assertNull(CloudProviderKind.CUSTOM.fixedUrl)
    }

    @Test
    fun `the custom provider is reached at the user's address, with or without a key`() = runTest {
        val fixture = Fixture(CustomProvider("Mine", "http://192.168.1.20:1234/v1"))
        val subject = fixture.subject

        subject.streamChat(null, ChatRequest(model(CloudProviderKind.CUSTOM), emptyList())).toList()
        fixture.keys.write(CloudProviderKind.CUSTOM, key(SECRET))
        subject.streamChat(null, ChatRequest(model(CloudProviderKind.CUSTOM), emptyList())).toList()

        assertEquals(listOf("custom", "custom"), fixture.calls)
        assertEquals(listOf("http://192.168.1.20:1234/v1", "http://192.168.1.20:1234/v1"), fixture.endpoints.map { it.baseUrl })
        assertEquals(listOf(null, SECRET), fixture.endpoints.map { it.key?.revealed })
        assertFalse(fixture.endpoints.joinToString().contains(SECRET))
    }

    @Test
    fun `nothing is sent for a provider that is not set up, or to a plain address out on the internet`() = runTest {
        val plain = Fixture(CustomProvider("Mine", "http://api.example.com/v1"))
        val missing = Fixture()
        plain.keys.write(CloudProviderKind.CUSTOM, key(SECRET))

        val custom = ChatRequest(model(CloudProviderKind.CUSTOM), emptyList())
        val openAi = ChatRequest(model(CloudProviderKind.OPENAI), emptyList())
        val refused = assertFailsWith<ChatError.Cloud> { plain.subject.streamChat(null, custom).toList() }
        val keyless = assertFailsWith<ChatError.Cloud> { missing.subject.streamChat(SERVER, openAi).toList() }
        val unset = assertFailsWith<ChatError.Cloud> { missing.subject.complete(null, ChatRequest(model(CloudProviderKind.CUSTOM), emptyList())) }

        assertEquals(CloudFailureKind.ADDRESS_REFUSED, refused.kind)
        assertEquals(listOf(CloudFailureKind.NOT_SET_UP, CloudFailureKind.NOT_SET_UP), listOf(keyless.kind, unset.kind))
        assertTrue(plain.calls.isEmpty() && missing.calls.isEmpty())
    }

    @Test
    fun `a server's model without a server address, and a model of an unknown provider, go nowhere`() = runTest {
        val fixture = Fixture()
        val subject = fixture.subject
        val unknown = ChatModel(ModelId("newprovider::model-1"))

        assertFailsWith<ChatError.ServerNotConfigured> { subject.streamChat(null, ChatRequest(local, emptyList())).toList() }
        assertFailsWith<ChatError.NoModelSelected> { subject.streamChat(SERVER, ChatRequest(unknown, emptyList())).toList() }
        assertFailsWith<ChatError.NoModelSelected> { subject.complete(SERVER, ChatRequest(unknown, emptyList())) }
        assertNull(subject.contextLimit(null, local))
        assertNull(subject.contextLimit(SERVER, unknown))
        assertTrue(fixture.calls.isEmpty())
    }

    @Test
    fun `a turn with a cloud model needs no chat server, is offered no tools, and still carries the user's instructions`() = runTest {
        val fixture = Fixture()
        fixture.keys.write(CloudProviderKind.ANTHROPIC, key(SECRET))
        val subject = ChatInteractor(fixture.subject, SearchDataProvider(fetchPage = { "" }, search = { _, _ -> emptyList() }))
        val model = ChatModel(ModelAddress.of(CloudProviderKind.ANTHROPIC, "model-x").id, canThink = true, canSee = true)
        val settings = ServerSettings(ollamaAddress = "", searchAddress = "https://search.example", customInstructions = "Use metric units.")
        val turn = ChatInteractor.Turn(
            history = listOf(Message(role = MessageRole.USER, text = "How far is it?")),
            model = model,
            settings = settings,
            searchMode = SearchMode.AUTOMATIC,
            remember = { MemoryOutcome.Refused(MemoryRefusal.EMPTY) },
        )

        val events = subject.run(turn).toList()
        val title = subject.title("How far is it?", model, settings)
        subject.followUps(turn.history + Message(role = MessageRole.ASSISTANT, text = "Far."), model, settings)

        val sent = fixture.requests.first()
        assertEquals(listOf("anthropic", "anthropic", "anthropic"), fixture.calls)
        assertTrue(ChatInteractor.Event.Text("Hello from anthropic") in events)
        assertFalse(sent.isWebSearchOffered || sent.isMemoryOffered)
        assertEquals(PromptRole.SYSTEM, sent.messages.first().role)
        assertTrue("Use metric units." in sent.messages.first().text)
        assertEquals(PromptMessage(PromptRole.USER, "How far is it?"), sent.messages.last())
        assertEquals("Title from anthropic", title)
        assertFailsWith<ChatError.ServerNotConfigured> { subject.title("How far is it?", local, settings) }
        assertTrue(subject.followUps(turn.history, local, settings).isEmpty())
    }

    private companion object {
        const val SERVER = "https://ollama.example"

        /** A made-up key, long enough to stand for a real one. */
        const val SECRET = "sk-made-up-for-tests-0000wxyz"
    }
}
