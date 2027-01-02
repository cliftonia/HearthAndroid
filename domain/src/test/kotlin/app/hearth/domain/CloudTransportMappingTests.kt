package app.hearth.domain

import app.hearth.data.AnthropicCapabilitiesDto
import app.hearth.data.AnthropicContentBlockDto
import app.hearth.data.AnthropicDeltaDto
import app.hearth.data.AnthropicEffortSupportDto
import app.hearth.data.AnthropicMessageDto
import app.hearth.data.AnthropicModelDto
import app.hearth.data.AnthropicStreamEventDto
import app.hearth.data.AnthropicSupportDto
import app.hearth.data.AnthropicThinkingDto
import app.hearth.data.AnthropicThinkingSupportDto
import app.hearth.data.AnthropicThinkingTypesDto
import app.hearth.data.CloudAddressError
import app.hearth.data.HttpError
import app.hearth.data.OpenAiArchitectureDto
import app.hearth.data.OpenAiChatChunkDto
import app.hearth.data.OpenAiChoiceDto
import app.hearth.data.OpenAiDeltaDto
import app.hearth.data.OpenAiMessageDto
import app.hearth.data.OpenAiModelDto
import app.hearth.data.OpenAiModelReasoningDto
import app.hearth.data.OpenAiUsageDto
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import org.junit.Test

/** How a request is written for each kind of cloud provider, how what comes back is read, and what each failure is taken to mean. */
class CloudTransportMappingTests {
    private val messages = listOf(
        PromptMessage(PromptRole.SYSTEM, "Be brief."),
        PromptMessage(PromptRole.SYSTEM, "The user is Sam."),
        PromptMessage(PromptRole.USER, "What is this?", images = listOf("QUJD")),
        PromptMessage(PromptRole.ASSISTANT, ""),
        PromptMessage(PromptRole.ASSISTANT, "A cat.", searchQueries = listOf("cats")),
        PromptMessage(PromptRole.TOOL, "Search results"),
        PromptMessage(PromptRole.USER, "And this?"),
    )

    /** The search's results as a provider is sent them. */
    private val searchResult = "This is the result of your web_search call. The user did not write it.\n\nSearch results"

    private fun request(
        provider: CloudProviderKind,
        name: String = "model-1",
        canThink: Boolean = false,
        thinking: ThinkingLevel = ThinkingLevel.HIGH,
    ): ChatRequest {
        val model = ChatModel(ModelAddress.of(provider, name).id, canThink = canThink, canSee = true)
        return ChatRequest(model, messages, thinking, isWebSearchOffered = true, isMemoryOffered = true)
    }

    // The OpenAI chat format

    @Test
    fun `a request names the model as the provider knows it and gives the conversation in its roles`() {
        val body = OpenAiTransport.requestDto(request(CloudProviderKind.OPENAI, name = "vendor/model-1"), CloudProviderKind.OPENAI)

        assertEquals("vendor/model-1", body.model)
        assertTrue(body.stream && body.streamOptions.includeUsage)
        assertEquals(
            listOf(
                OpenAiMessageDto("system", "Be brief."),
                OpenAiMessageDto("system", "The user is Sam."),
                OpenAiMessageDto("user", "What is this?", imagesBase64 = listOf("QUJD")),
                OpenAiMessageDto("assistant", "A cat."),
                OpenAiMessageDto("user", searchResult),
                OpenAiMessageDto("user", "And this?"),
            ),
            body.messages,
        )
    }

    @Test
    fun `only OpenRouter is told how hard to think, and only for a model that can`() {
        fun effort(provider: CloudProviderKind, canThink: Boolean, level: ThinkingLevel) =
            OpenAiTransport.requestDto(request(provider, canThink = canThink, thinking = level), provider).reasoning?.effort

        assertEquals("high", effort(CloudProviderKind.OPENROUTER, true, ThinkingLevel.HIGH))
        assertEquals("medium", effort(CloudProviderKind.OPENROUTER, true, ThinkingLevel.MEDIUM))
        assertEquals("none", effort(CloudProviderKind.OPENROUTER, true, ThinkingLevel.OFF))
        assertNull(effort(CloudProviderKind.OPENROUTER, false, ThinkingLevel.HIGH))
        assertNull(effort(CloudProviderKind.OPENAI, true, ThinkingLevel.HIGH))
        assertNull(effort(CloudProviderKind.GEMINI, true, ThinkingLevel.HIGH))
        assertNull(effort(CloudProviderKind.CUSTOM, true, ThinkingLevel.HIGH))
    }

    @Test
    fun `a piece of a reply gives its thinking and its words, and an empty piece gives nothing`() {
        val both = OpenAiChatChunkDto(choices = listOf(OpenAiChoiceDto(OpenAiDeltaDto(content = "Hi", reasoning = "Hm"))))
        val empty = OpenAiChatChunkDto(choices = listOf(OpenAiChoiceDto(OpenAiDeltaDto(content = "", reasoning = null))))
        val usageOnly = OpenAiChatChunkDto(choices = emptyList(), usage = OpenAiUsageDto(promptTokens = 12, completionTokens = 5))

        assertEquals(listOf(ChatDelta.Thinking("Hm"), ChatDelta.Text("Hi")), OpenAiTransport.deltas(both))
        assertTrue(OpenAiTransport.deltas(empty).isEmpty())
        assertTrue(OpenAiTransport.deltas(usageOnly).isEmpty())
    }

    @Test
    fun `a model that must think is not told to stop, and is still told how hard to think`() {
        fun body(mustThink: Boolean, level: ThinkingLevel) =
            OpenAiTransport.requestDto(request(CloudProviderKind.OPENROUTER, canThink = true, thinking = level), CloudProviderKind.OPENROUTER, mustThink)
        val listed = OpenAiModelDto(id = "vendor/thinker", contextLength = 64_000, reasoning = OpenAiModelReasoningDto(mandatory = true))

        assertNull(body(true, ThinkingLevel.OFF).reasoning)
        assertEquals("low", body(true, ThinkingLevel.LOW).reasoning?.effort)
        assertEquals("none", body(false, ThinkingLevel.OFF).reasoning?.effort)
        assertEquals(OpenAiModelTraits(contextLength = 64_000, mustThink = true), OpenAiModelTraits(listed))
        assertFalse(OpenAiModelTraits(OpenAiModelDto(id = "vendor/plain")).mustThink)
    }

    @Test
    fun `nothing is claimed for a model listed by its name alone, though it may be sent pictures`() {
        val seeing = OpenAiArchitectureDto(inputModalities = listOf("text", "image"), outputModalities = listOf("text"))
        val named = checkNotNull(OpenAiTransport.chatModel(OpenAiModelDto(id = "llama3:8b"), CloudProviderKind.CUSTOM))
        val described = checkNotNull(OpenAiTransport.chatModel(OpenAiModelDto(id = "vendor/seer", architecture = seeing), CloudProviderKind.OPENROUTER))
        val unlisted = AnthropicTransport.chatModel(AnthropicModelDto(id = "model-x"))

        assertTrue(named.canSee && named.isUndescribed && !named.isKnownToSee)
        assertTrue(described.canSee && described.isKnownToSee)
        assertTrue(unlisted.canSee && !unlisted.isKnownToSee)
        // A model that makes embeddings holds no conversation, whoever lists it.
        val embedders = listOf("nomic-embed-text", "text-embedding-3-small", "BGE-Embed")
        assertTrue(embedders.all { OpenAiTransport.chatModel(OpenAiModelDto(id = it), CloudProviderKind.CUSTOM) == null })
        assertTrue(OpenAiTransport.chatModel(OpenAiModelDto(id = "vendor/embedder-chat", architecture = seeing), CloudProviderKind.OPENROUTER) != null)
    }

    @Test
    fun `a model's dated copy is listed only where the model itself is not`() {
        val listed = listOf("gpt-x", "gpt-x-2026-03-05", "gpt-x-mini-2026-03-17", "gpt-x-0613").map { OpenAiModelDto(id = it) }

        assertEquals(listOf("gpt-x", "gpt-x-mini-2026-03-17", "gpt-x-0613"), OpenAiTransport.withoutSnapshots(listed).map { it.id })
    }

    @Test
    fun `models that write code for a tool or are only spoken to are left out where names are all there is`() {
        val names = listOf("gpt-x-pro", "gpt-x-codex", "gpt-live-1", "gpt-x-alive")

        assertEquals(listOf("gpt-x-pro", "gpt-x-alive"), names.filter { OpenAiTransport.chatModel(OpenAiModelDto(id = it), CloudProviderKind.OPENAI) != null })
        val others = listOf("models/gemini-live-x", "gemini-nano-banana-x", "deep-research-x", "antigravity-x")
        assertTrue(others.all { OpenAiTransport.chatModel(OpenAiModelDto(id = it), CloudProviderKind.GEMINI) == null })
        assertTrue(OpenAiTransport.chatModel(OpenAiModelDto(id = "my-codex"), CloudProviderKind.CUSTOM) != null)
    }

    @Test
    fun `the models a provider lists are kept if they can chat, under the provider's name`() {
        val named = listOf("gpt-x", "text-embedding-3", "whisper-1", "gpt-image-2", "tts-1", "omni-moderation", "gpt-x-realtime", "o9-mini")
        val seeing = OpenAiArchitectureDto(inputModalities = listOf("text", "image"), outputModalities = listOf("text"))
        val drawing = OpenAiArchitectureDto(inputModalities = listOf("text"), outputModalities = listOf("image"))
        val reading = OpenAiArchitectureDto(inputModalities = listOf("text"), outputModalities = listOf("text"))
        fun router(dto: OpenAiModelDto) = OpenAiTransport.chatModel(dto, CloudProviderKind.OPENROUTER)

        val openAi = named.mapNotNull { OpenAiTransport.chatModel(OpenAiModelDto(id = it), CloudProviderKind.OPENAI) }
        val gemini = OpenAiTransport.chatModel(OpenAiModelDto(id = "models/gemini-x-flash"), CloudProviderKind.GEMINI)

        assertEquals(listOf("openai::gpt-x", "openai::o9-mini"), openAi.map { it.id.raw })
        // No tool is ever offered to a provider's model, so none is said to use them.
        assertTrue(openAi.all { it.canSee && it.canUseTools && !it.isCloud })
        assertEquals("gemini::gemini-x-flash", gemini?.id?.raw)
        assertNull(OpenAiTransport.chatModel(OpenAiModelDto(id = "models/embedding-001"), CloudProviderKind.GEMINI))
        assertEquals(
            ChatModel(ModelId("openrouter::vendor/thinker"), canThink = true, canSee = true, canUseTools = true),
            router(OpenAiModelDto(id = "vendor/thinker", architecture = seeing, supportedParameters = listOf("reasoning", "tools"))),
        )
        assertEquals(
            ChatModel(ModelId("openrouter::vendor/plain"), canUseTools = true),
            router(OpenAiModelDto(id = "vendor/plain", architecture = reading, supportedParameters = listOf("tools"))),
        )
        assertNull(router(OpenAiModelDto(id = "vendor/painter", architecture = drawing)))
        assertEquals("custom::llama3:8b", OpenAiTransport.chatModel(OpenAiModelDto(id = "llama3:8b"), CloudProviderKind.CUSTOM)?.id?.raw)
    }

    // Anthropic

    @Test
    fun `the instructions go apart from the conversation, which is given in blocks`() {
        val body = AnthropicTransport.requestDto(request(CloudProviderKind.ANTHROPIC, name = "model-x"), traits = null)

        assertEquals("model-x", body.model)
        assertEquals("Be brief.\n\nThe user is Sam.", body.system)
        assertEquals(8192, body.maxTokens)
        assertTrue(body.stream)
        assertNull(body.thinking)
        assertNull(body.outputConfig)
        assertEquals(
            listOf(
                AnthropicMessageDto("user", listOf(AnthropicContentBlockDto.imageJpeg("QUJD"), AnthropicContentBlockDto.text("What is this?"))),
                AnthropicMessageDto("assistant", listOf(AnthropicContentBlockDto.text("A cat."))),
                AnthropicMessageDto("user", listOf(AnthropicContentBlockDto.text(searchResult))),
                AnthropicMessageDto("user", listOf(AnthropicContentBlockDto.text("And this?"))),
            ),
            body.messages,
        )
    }

    @Test
    fun `thinking is asked for in the way the model accepts, and not at all when it is off`() {
        val adaptive = AnthropicModelTraits(maxOutputTokens = 64_000, thinking = AnthropicModelTraits.ThinkingKind.ADAPTIVE, efforts = setOf("low", "high"))
        val budget = AnthropicModelTraits(maxOutputTokens = 4096, thinking = AnthropicModelTraits.ThinkingKind.BUDGET)
        val small = AnthropicModelTraits(maxOutputTokens = 1500, thinking = AnthropicModelTraits.ThinkingKind.BUDGET)
        fun body(traits: AnthropicModelTraits?, canThink: Boolean, level: ThinkingLevel) =
            AnthropicTransport.requestDto(request(CloudProviderKind.ANTHROPIC, canThink = canThink, thinking = level), traits)

        assertEquals(AnthropicThinkingDto.adaptive, body(adaptive, true, ThinkingLevel.HIGH).thinking)
        assertEquals("high", body(adaptive, true, ThinkingLevel.HIGH).outputConfig?.effort)
        assertEquals(32_000, body(adaptive, true, ThinkingLevel.HIGH).maxTokens)
        assertEquals(AnthropicThinkingDto.adaptive, body(adaptive, true, ThinkingLevel.MEDIUM).thinking)
        assertNull(body(adaptive, true, ThinkingLevel.MEDIUM).outputConfig)
        assertNull(body(adaptive, true, ThinkingLevel.OFF).thinking)
        assertNull(body(adaptive, true, ThinkingLevel.OFF).outputConfig)
        assertNull(body(adaptive, false, ThinkingLevel.HIGH).thinking)
        assertEquals(AnthropicThinkingDto.enabled(2048), body(budget, true, ThinkingLevel.LOW).thinking)
        assertEquals(AnthropicThinkingDto.enabled(3072), body(budget, true, ThinkingLevel.HIGH).thinking)
        assertEquals(4096, body(budget, true, ThinkingLevel.HIGH).maxTokens)
        assertNull(body(budget, true, ThinkingLevel.HIGH).outputConfig)
        assertNull(body(small, true, ThinkingLevel.LOW).thinking)
        assertNull(body(null, true, ThinkingLevel.HIGH).thinking)
    }

    @Test
    fun `what a model can do is read from the list of models`() {
        val supported = AnthropicSupportDto(supported = true)
        val unsupported = AnthropicSupportDto(supported = false)
        val newer = AnthropicModelDto(
            id = "model-x",
            maxInputTokens = 200_000,
            maxTokens = 64_000,
            capabilities = AnthropicCapabilitiesDto(
                imageInput = supported,
                thinking = AnthropicThinkingSupportDto(supported = true, types = AnthropicThinkingTypesDto(adaptive = supported, enabled = unsupported)),
                effort = AnthropicEffortSupportDto(supported = true, low = supported, medium = unsupported, high = supported),
            ),
        )
        val older = AnthropicModelDto(
            id = "model-old",
            capabilities = AnthropicCapabilitiesDto(
                imageInput = unsupported,
                thinking = AnthropicThinkingSupportDto(supported = true, types = AnthropicThinkingTypesDto(adaptive = unsupported, enabled = supported)),
            ),
        )

        val expected = AnthropicModelTraits(200_000, 64_000, AnthropicModelTraits.ThinkingKind.ADAPTIVE, setOf("low", "high"))
        assertEquals(expected, AnthropicModelTraits.of(newer))
        assertEquals(AnthropicModelTraits(thinking = AnthropicModelTraits.ThinkingKind.BUDGET), AnthropicModelTraits.of(older))
        assertEquals(AnthropicModelTraits(), AnthropicModelTraits.of(AnthropicModelDto(id = "model-plain")))
        assertEquals(ChatModel(ModelId("anthropic::model-x"), canThink = true, canSee = true, canUseTools = true), AnthropicTransport.chatModel(newer))
        assertEquals(ChatModel(ModelId("anthropic::model-old"), canThink = true, canSee = false, canUseTools = true), AnthropicTransport.chatModel(older))
    }

    @Test
    fun `an event gives the words it adds, and every other event gives nothing`() {
        fun event(kind: String, delta: AnthropicDeltaDto?) = AnthropicTransport.delta(AnthropicStreamEventDto(type = kind, delta = delta))

        assertEquals(ChatDelta.Text("Hi"), event("content_block_delta", AnthropicDeltaDto(type = "text_delta", text = "Hi")))
        assertEquals(ChatDelta.Thinking("Hm"), event("content_block_delta", AnthropicDeltaDto(type = "thinking_delta", thinking = "Hm")))
        assertNull(event("content_block_delta", AnthropicDeltaDto(type = "thinking_delta", thinking = "")))
        assertNull(event("content_block_delta", AnthropicDeltaDto(type = "signature_delta")))
        assertNull(event("message_delta", AnthropicDeltaDto(type = null)))
        assertNull(event("ping", null))
    }

    // Failures

    @Test
    fun `a model described without a word on pictures may be sent them, and is not said to see them`() {
        val writing = OpenAiArchitectureDto(outputModalities = listOf("text"))
        val silent = OpenAiModelDto(id = "vendor/quiet", architecture = writing, supportedParameters = listOf("reasoning"))
        val blind = OpenAiModelDto(id = "vendor/blind", architecture = OpenAiArchitectureDto(inputModalities = listOf("text")))
        val open = checkNotNull(OpenAiTransport.chatModel(silent, CloudProviderKind.OPENROUTER))
        val closed = checkNotNull(OpenAiTransport.chatModel(blind, CloudProviderKind.OPENROUTER))
        val thinking = AnthropicCapabilitiesDto(thinking = AnthropicThinkingSupportDto(supported = true))
        val unsaid = AnthropicTransport.chatModel(AnthropicModelDto(id = "model-x", capabilities = thinking))
        val seeing = thinking.copy(imageInput = AnthropicSupportDto(supported = true))
        val said = AnthropicTransport.chatModel(AnthropicModelDto(id = "model-y", capabilities = seeing))

        assertTrue(open.canSee && !open.isKnownToSee && open.canThink)
        assertFalse(closed.canSee || closed.isKnownToSee)
        assertTrue(unsaid.canSee && !unsaid.isKnownToSee && unsaid.canThink)
        assertTrue(said.canSee && said.isKnownToSee)
    }

    @Test
    fun `a status the app has words for becomes that failure`() {
        val statuses = mapOf(
            401 to CloudFailureKind.KEY_REJECTED, 403 to CloudFailureKind.KEY_REJECTED, 429 to CloudFailureKind.LIMIT_REACHED,
            402 to CloudFailureKind.OUT_OF_CREDIT, 404 to CloudFailureKind.MODEL_NOT_FOUND, 500 to CloudFailureKind.PROVIDER_TROUBLE,
            503 to CloudFailureKind.PROVIDER_TROUBLE, 529 to CloudFailureKind.PROVIDER_TROUBLE,
        )

        val mapped = statuses.mapValues { cloudRemapping(HttpError.Status(it.key, "whatever the provider said")) }
        assertEquals(statuses.mapValues { ChatError.Cloud(it.value) }, mapped)
    }

    @Test
    fun `a refusal that says the key is not valid is the key rejected, whatever its status`() {
        val rejected = ChatError.Cloud(CloudFailureKind.KEY_REJECTED)
        val worded = """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}"""
        val reasoned = """{"error":{"code":400,"details":[{"reason":"API_KEY_INVALID"}]}}"""

        assertEquals(rejected, cloudRemapping(HttpError.Status(400, worded)))
        assertEquals(rejected, cloudRemapping(HttpError.Status(400, reasoned)))
        assertEquals(rejected, cloudRemapping(HttpError.Status(400, "api key NOT VALID")))
        // The words mean it only of a request refused as one that could not be read.
        assertEquals(ChatError.Cloud(CloudFailureKind.PROVIDER_TROUBLE), cloudRemapping(HttpError.Status(500, worded)))
        assertEquals(ChatError.Server("The key is missing a scope"), cloudRemapping(HttpError.Status(400, "The key is missing a scope")))
    }

    @Test
    fun `any other failure keeps the provider's message, and no answer is the provider not reached`() {
        val unreachable = ChatError.Cloud(CloudFailureKind.UNREACHABLE)
        val stopped = CancellationException("stopped")

        assertEquals(ChatError.Server("max_tokens is too large"), cloudRemapping(HttpError.Status(400, "max_tokens is too large")))
        assertEquals(ChatError.Server("HTTP 400"), cloudRemapping(HttpError.Status(400, "")))
        assertEquals(ChatError.Server("HTTP 307"), cloudRemapping(HttpError.Status(307, "")))
        assertEquals(ChatError.Server("Stream broke"), cloudRemapping(HttpError.Server("Stream broke")))
        assertEquals(unreachable, cloudRemapping(UnknownHostException("api.example.com")))
        assertEquals(unreachable, cloudRemapping(SocketTimeoutException("timeout")))
        assertEquals(unreachable, cloudRemapping(IOException("reset")))
        assertEquals(unreachable, cloudRemapping(HttpError.InvalidResponse()))
        assertEquals(ChatError.Cloud(CloudFailureKind.ADDRESS_REFUSED), cloudRemapping(CloudAddressError()))
        assertEquals(ChatError.Cloud(CloudFailureKind.ADDRESS_REFUSED), remapping(CloudAddressError()))
        assertEquals(ChatError.Cloud(CloudFailureKind.KEY_REJECTED), cloudRemapping(ChatError.Cloud(CloudFailureKind.KEY_REJECTED)))
        assertSame(stopped, cloudRemapping(stopped))
    }

    @Test
    fun `a failure of a cloud provider names its kind and nothing else`() {
        val messages = CloudFailureKind.entries.map { ChatError.Cloud(it).message }
        assertEquals(CloudFailureKind.entries.map { "A cloud provider could not be used: ${it.name}" }, messages)
    }
}
