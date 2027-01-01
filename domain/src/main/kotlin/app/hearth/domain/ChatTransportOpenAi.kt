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
// address, OpenRouter, and the custom provider. None of them is offered a tool.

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
    )

    /** The transport for one provider. What its list says of each model is remembered for the life of the app. */
    fun transport(provider: CloudProviderKind, service: OpenAiChatService = OpenAiChatService(), now: () -> Long = System::currentTimeMillis): ChatTransport {
        val traits = ConcurrentHashMap<ModelId, OpenAiModelTraits>()
        val stream: (CloudEndpoint, ChatRequest) -> Flow<ChatDelta> = { endpoint, request ->
            val body = requestDto(request, provider, mustThink = traits[request.model.id]?.mustThink == true)
            ChatTransport.timedReply(now) { emit ->
                var usage: OpenAiUsageDto? = null
                service.streamChat(endpoint.forService(), body).collect { chunk ->
                    deltas(chunk).forEach { emit(it) }
                    usage = chunk.usage ?: usage
                }
                usage?.let { TokenCounts(prompt = it.promptTokens, output = it.completionTokens) }
            }
        }
        return ChatTransport(
            fetchModels = { endpoint ->
                try {
                    val known = service.fetchModels(endpoint.forService()).mapNotNull { dto -> chatModel(dto, provider)?.let { it to OpenAiModelTraits(dto) } }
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
     * The request as the format takes it. Only OpenRouter is told how hard to think, and only for a model that can:
     * the others each have a field of their own for it, or none. A model that must think is not told to stop, which
     * it would refuse.
     */
    fun requestDto(request: ChatRequest, provider: CloudProviderKind, mustThink: Boolean = false): OpenAiChatRequestDto {
        val isOff = request.thinking == ThinkingLevel.OFF
        val thinks = provider == CloudProviderKind.OPENROUTER && request.model.canThink && !(mustThink && isOff)
        return OpenAiChatRequestDto(
            model = ModelAddress.of(request.model.id).name,
            messages = request.messages.mapNotNull(::messageDto),
            reasoning = if (thinks) OpenAiReasoningDto(if (isOff) "none" else request.thinking.name.lowercase(Locale.ROOT)) else null,
        )
    }

    /** One message; `null` for one with nothing in it. A tool's result is given as the user's, since no tool is offered. */
    private fun messageDto(message: PromptMessage): OpenAiMessageDto? {
        if (message.text.isEmpty() && message.images.isEmpty()) return null
        val role = if (message.role == PromptRole.TOOL) PromptRole.USER else message.role
        return OpenAiMessageDto(
            role = role.name.lowercase(Locale.ROOT),
            text = message.text,
            imagesBase64 = if (message.role == PromptRole.USER) message.images else emptyList(),
        )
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
        val isNotForChat = (isNamedOnly && notChatWords.any { it in lowered }) || (isUndescribed && "embed" in lowered)
        if (name.isEmpty() || !writesText || isNotForChat) return null
        val id = ModelAddress.of(provider, name).id
        if (isUndescribed) return ChatModel.undescribed(id)
        // A model described without a word on what it takes in may be sent pictures, and is not said to see them.
        val sees = dto.architecture?.inputModalities?.contains("image")
        return ChatModel(
            id = id,
            canThink = dto.supportedParameters?.contains("reasoning") ?: false,
            canSee = sees ?: true,
            isUndescribed = sees == null,
        )
    }
}
