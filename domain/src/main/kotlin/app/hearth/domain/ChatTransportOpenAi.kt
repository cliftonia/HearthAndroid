package app.hearth.domain

import app.hearth.data.ChatEndpoint
import app.hearth.data.OpenAiChatChunkDto
import app.hearth.data.OpenAiChatRequestDto
import app.hearth.data.OpenAiChatService
import app.hearth.data.OpenAiMessageDto
import app.hearth.data.OpenAiModelDto
import app.hearth.data.OpenAiReasoningDto
import app.hearth.data.OpenAiUsageDto
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow

// The transport for every provider that speaks the OpenAI chat format: OpenAI, Gemini through its compatible
// address, OpenRouter, and the custom provider. OpenAI itself is asked for its replies through its newer Responses API.

/** What a service's list said of a model, kept for the requests made to it afterwards. */
internal data class OpenAiModelTraits(val contextLength: Int? = null, val mustThink: Boolean = false) {
    constructor(dto: OpenAiModelDto) : this(contextLength = dto.contextLength, mustThink = dto.reasoning?.mandatory == true)
}

/** The data layer's endpoint for the domain's: the same address and key. */
internal fun CloudEndpoint.forService() = ChatEndpoint(baseUrl, key)

internal object OpenAiTransport {
    /** Words in a name that mark a model as one that holds no conversation, for providers that list names alone. */
    private val notChatWords = listOf(
        "embed", "whisper", "tts", "dall-e", "imagen", "image", "veo", "sora", "audio", "realtime", "moderation", "transcribe",
        "babbage", "davinci", "instruct", "aqa", "lyria", "robotics", "computer-use",
        "nano-banana", "deep-research", "antigravity",
    )

    /** The transport for one provider. What its list says of each model is remembered for the life of the app. */
    fun transport(provider: CloudProviderKind, service: OpenAiChatService = OpenAiChatService(), now: () -> Long = System::currentTimeMillis): ChatTransport {
        val traits = ConcurrentHashMap<ModelId, OpenAiModelTraits>()
        val chat: (CloudEndpoint, ChatRequest) -> Flow<ChatDelta> = { endpoint, request ->
            val body = requestDto(request, provider, mustThink = traits[request.model.id]?.mustThink == true)
            ChatTransport.timedReply(now) { emit ->
                var usage: OpenAiUsageDto? = null
                val calls = ToolCallCollector()
                service.streamChat(endpoint.forService(), body).collect { chunk ->
                    deltas(chunk).forEach { emit(it) }
                    chunk.choices?.firstOrNull()?.delta?.toolCalls?.forEach(calls::add)
                    usage = chunk.usage ?: usage
                }
                calls.deltas().forEach { emit(it) }
                usage?.let { TokenCounts(prompt = it.promptTokens, output = it.completionTokens) }
            }
        }
        val stream: (CloudEndpoint, ChatRequest) -> Flow<ChatDelta> = { endpoint, request ->
            if (provider == CloudProviderKind.OPENAI) OpenAiResponsesTransport.reply(request, endpoint, service, now) else chat(endpoint, request)
        }
        return ChatTransport(
            fetchModels = { endpoint ->
                try {
                    val listed = withoutSnapshots(service.fetchModels(endpoint.forService()))
                    val known = listed.mapNotNull { dto -> chatModel(dto, provider)?.let { it to OpenAiModelTraits(dto) } }
                    known.forEach { (model, said) -> traits[model.id] = said }
                    known.map { it.first }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    throw cloudRemapping(failure)
                }
            },
            streamChat = stream,
            complete = { endpoint, request -> ChatTransport.text(stream(endpoint, request)) },
            contextLimit = { _, model -> traits[model.id]?.contextLength },
        )
    }

    /**
     * The request as the format takes it. OpenRouter and Gemini are told how hard to think, each in its own field, and
     * only for a model that can. Of a custom provider nothing is known, and it is told nothing. A model that must think is not told to stop, which
     * it would refuse.
     */
    fun requestDto(request: ChatRequest, provider: CloudProviderKind, mustThink: Boolean = false): OpenAiChatRequestDto {
        val isOff = request.thinking == ThinkingLevel.OFF
        val thinks = provider == CloudProviderKind.OPENROUTER && request.model.canThink && !(mustThink && isOff)
        val name = ModelAddress.of(request.model.id).name
        return OpenAiChatRequestDto(
            model = name,
            messages = request.messages.mapNotNull(::messageDto),
            reasoning = if (thinks) OpenAiReasoningDto(if (isOff) "none" else request.thinking.name.lowercase(Locale.ROOT)) else null,
            reasoningEffort = if (provider == CloudProviderKind.GEMINI && request.model.canThink) CloudEffort.word(request.thinking, name, provider) else null,
            tools = request.tools,
        )
    }

    /** One message; `null` for one with nothing in it. */
    private fun messageDto(message: PromptMessage): OpenAiMessageDto? =
        message.forCloud()?.let { OpenAiMessageDto(role = it.role.name.lowercase(Locale.ROOT), text = it.text, imagesBase64 = it.images) }

    private val snapshotDate = Regex("""-\d{4}-\d{2}-\d{2}$""")

    /**
     * The list without a model's dated copies, such as `gpt-x-2026-03-05`, where the model itself is listed: the name
     * without a date is the newest of them.
     */
    fun withoutSnapshots(listed: List<OpenAiModelDto>): List<OpenAiModelDto> {
        val names = listed.map { it.id }.toSet()
        return listed.filter { model -> snapshotDate.find(model.id)?.let { model.id.take(it.range.first) !in names } ?: true }
    }

    /** Whether a name marks a model as one that writes code for a tool of OpenAI's, or is only spoken to. */
    private fun isForOtherUse(name: String): Boolean = name.split('-').any { it == "codex" || it == "live" }

    /**
     * Whether a provider says that a model can call tools. OpenRouter lists it; OpenAI's and Gemini's own models can,
     * all but those made for ChatGPT itself or for searching. Of any other nothing is claimed.
     */
    private fun canUseTools(dto: OpenAiModelDto, name: String, provider: CloudProviderKind): Boolean = when (provider) {
        CloudProviderKind.OPENAI -> listOf("chatgpt", "chat-latest", "search").none { it in name }
        CloudProviderKind.GEMINI -> name.startsWith("gemini")
        CloudProviderKind.OPENROUTER, CloudProviderKind.ANTHROPIC, CloudProviderKind.CUSTOM -> dto.supportedParameters?.contains("tools") ?: false
    }

    /** What a piece of a reply adds: its thinking, then its words. */
    fun deltas(chunk: OpenAiChatChunkDto): List<ChatDelta> {
        val delta = chunk.choices?.firstOrNull()?.delta ?: return emptyList()
        return listOfNotNull(
            delta.reasoning?.takeIf { it.isNotEmpty() }?.let(ChatDelta::Thinking),
            delta.content?.takeIf { it.isNotEmpty() }?.let(ChatDelta::Text),
        )
    }

    /**
     * The model as the app describes it; `null` for one that holds no conversation.
     *
     * OpenRouter says what each model takes in, writes and accepts. The others list names alone, so a model that
     * makes pictures, speech or embeddings is told by its name, and nothing is claimed for the rest.
     */
    fun chatModel(dto: OpenAiModelDto, provider: CloudProviderKind): ChatModel? {
        // Gemini lists each model as `models/name` and is asked for it by the name alone.
        val name = if (provider == CloudProviderKind.GEMINI) dto.id.removePrefix("models/") else dto.id
        val lowered = name.lowercase(Locale.ROOT)
        val isNamedOnly = provider == CloudProviderKind.OPENAI || provider == CloudProviderKind.GEMINI
        val isUndescribed = dto.architecture == null
        val writesText = dto.architecture?.outputModalities?.contains("text") ?: true
        val isNotForChat = (isNamedOnly && (isForOtherUse(lowered) || notChatWords.any { it in lowered })) || (isUndescribed && "embed" in lowered)
        if (name.isEmpty() || !writesText || isNotForChat) return null
        val id = ModelAddress.of(provider, name).id
        val canUseTools = canUseTools(dto, lowered, provider)
        if (isUndescribed) return ChatModel.undescribed(id, canThink = CloudEffort.isKnownToThink(lowered, provider), canUseTools = canUseTools)
        // A model described without a word on what it takes in may be sent pictures, and is not said to see them.
        val sees = dto.architecture?.inputModalities?.contains("image")
        return ChatModel(
            id = id,
            canThink = dto.supportedParameters?.contains("reasoning") ?: false,
            canSee = sees ?: true,
            canUseTools = canUseTools,
            isUndescribed = sees == null,
        )
    }
}
