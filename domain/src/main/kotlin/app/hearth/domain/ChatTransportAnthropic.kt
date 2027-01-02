package app.hearth.domain

import app.hearth.data.AnthropicContentBlockDto
import app.hearth.data.AnthropicMessageDto
import app.hearth.data.AnthropicMessagesRequestDto
import app.hearth.data.AnthropicModelDto
import app.hearth.data.AnthropicOutputConfigDto
import app.hearth.data.AnthropicService
import app.hearth.data.AnthropicStreamEventDto
import app.hearth.data.AnthropicThinkingDto
import app.hearth.data.OllamaTools
import app.hearth.data.ToolCallPieceDto
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow

// The transport for Anthropic's own Messages API.

/** What the API's list said of a model, kept for the requests made to it afterwards. */
internal data class AnthropicModelTraits(
    val maxInputTokens: Int? = null,
    val maxOutputTokens: Int? = null,
    val thinking: ThinkingKind = ThinkingKind.NONE,
    /** The levels of effort the model accepts, as the API names them. */
    val efforts: Set<String> = emptySet(),
) {
    /** How a model is asked to think: not at all, as much as it sees fit, or within a number of tokens. */
    enum class ThinkingKind { NONE, ADAPTIVE, BUDGET }

    companion object {
        fun of(dto: AnthropicModelDto): AnthropicModelTraits {
            val thinks = dto.capabilities?.thinking
            val thinking = when {
                thinks?.supported != true -> ThinkingKind.NONE
                thinks.types?.adaptive?.supported == true -> ThinkingKind.ADAPTIVE
                thinks.types?.enabled?.supported == true -> ThinkingKind.BUDGET
                else -> ThinkingKind.NONE
            }
            val effort = dto.capabilities?.effort
            val levels = listOf("low" to effort?.low, "medium" to effort?.medium, "high" to effort?.high)
            return AnthropicModelTraits(
                maxInputTokens = dto.maxInputTokens,
                maxOutputTokens = dto.maxTokens,
                thinking = thinking,
                efforts = if (effort?.supported == true) levels.filter { it.second?.supported == true }.map { it.first }.toSet() else emptySet(),
            )
        }
    }
}

internal object AnthropicTransport {
    /** The most tokens a reply may run to when the API did not say what the model can write. */
    const val FALLBACK_MAX_TOKENS = 8192

    /** The most tokens ever asked for in one reply, whatever the model could write. */
    const val LARGEST_MAX_TOKENS = 32_000

    /** The fewest tokens of thinking the API accepts. */
    const val SMALLEST_BUDGET = 1024

    /** The transport. What the API's list says of each model is remembered for the life of the app. */
    fun transport(service: AnthropicService = AnthropicService(), now: () -> Long = System::currentTimeMillis): ChatTransport {
        val traits = ConcurrentHashMap<ModelId, AnthropicModelTraits>()
        val stream: (CloudEndpoint, ChatRequest) -> Flow<ChatDelta> = { endpoint, request ->
            reply(requestDto(request, traits[request.model.id]), endpoint, service, now)
        }
        return ChatTransport(
            fetchModels = { endpoint ->
                try {
                    val listed = service.fetchModels(endpoint.forService())
                    listed.forEach { dto -> traits[chatModel(dto).id] = AnthropicModelTraits.of(dto) }
                    listed.map(::chatModel).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    throw cloudRemapping(failure)
                }
            },
            streamChat = stream,
            complete = { endpoint, request -> ChatTransport.text(stream(endpoint, request)) },
            contextLimit = { _, model -> traits[model.id]?.maxInputTokens },
        )
    }

    private fun reply(body: AnthropicMessagesRequestDto, endpoint: CloudEndpoint, service: AnthropicService, now: () -> Long): Flow<ChatDelta> =
        ChatTransport.timedReply(now) { emit ->
            var promptTokens: Int? = null
            var outputTokens: Int? = null
            val calls = ToolCallCollector()
            service.streamMessages(endpoint.forService(), body).collect { event ->
                delta(event)?.let { emit(it) }
                event.contentBlock?.takeIf { it.type == "tool_use" }?.let { calls.add(ToolCallPieceDto(it.name, null)) }
                event.delta?.partialJson?.let { calls.add(ToolCallPieceDto(null, it)) }
                promptTokens = event.message?.usage?.promptTokens ?: promptTokens
                outputTokens = event.usage?.outputTokens ?: event.message?.usage?.outputTokens ?: outputTokens
            }
            calls.deltas().forEach { emit(it) }
            if (promptTokens != null || outputTokens != null) TokenCounts(prompt = promptTokens, output = outputTokens) else null
        }

    /**
     * The model as the app describes it. Nothing is claimed for one the list says nothing of, and a model is not said
     * to see pictures when the list does not say whether it does, though it may still be sent them.
     */
    fun chatModel(dto: AnthropicModelDto): ChatModel {
        val id = ModelAddress.of(CloudProviderKind.ANTHROPIC, dto.id).id
        val capabilities = dto.capabilities ?: return ChatModel.undescribed(id, canUseTools = true)
        val sees = capabilities.imageInput?.supported
        return ChatModel(
            id = id,
            canThink = capabilities.thinking?.supported ?: false,
            canSee = sees ?: true,
            canUseTools = true,
            isUndescribed = sees == null,
        )
    }

    /**
     * The request as the API takes it. The instructions are joined and sent apart from the conversation. Thinking is
     * asked for in the way the model accepts, and not at all when it is off or the list said nothing of the model.
     */
    fun requestDto(request: ChatRequest, traits: AnthropicModelTraits?): AnthropicMessagesRequestDto {
        val maxTokens = minOf(traits?.maxOutputTokens ?: FALLBACK_MAX_TOKENS, LARGEST_MAX_TOKENS)
        val system = request.messages.filter { it.role == PromptRole.SYSTEM && it.text.isNotEmpty() }.joinToString("\n\n") { it.text }
        val level = request.thinking.takeIf { request.model.canThink && it != ThinkingLevel.OFF }
        val kind = if (level == null) AnthropicModelTraits.ThinkingKind.NONE else traits?.thinking ?: AnthropicModelTraits.ThinkingKind.NONE
        val name = level?.name?.lowercase(Locale.ROOT)
        val thinking = when (kind) {
            AnthropicModelTraits.ThinkingKind.NONE -> null
            AnthropicModelTraits.ThinkingKind.ADAPTIVE -> AnthropicThinkingDto.adaptive
            // The thinking is part of the reply's allowance, and must leave room for the reply itself.
            AnthropicModelTraits.ThinkingKind.BUDGET ->
                minOf(budget(level ?: ThinkingLevel.MEDIUM), maxTokens - SMALLEST_BUDGET).takeIf { it >= SMALLEST_BUDGET }?.let(AnthropicThinkingDto::enabled)
        }
        val effort = name?.takeIf { kind == AnthropicModelTraits.ThinkingKind.ADAPTIVE && traits?.efforts?.contains(it) == true }
        return AnthropicMessagesRequestDto(
            model = ModelAddress.of(request.model.id).name,
            maxTokens = maxTokens,
            system = system.ifEmpty { null },
            messages = request.messages.mapNotNull(::messageDto),
            thinking = thinking,
            outputConfig = effort?.let(::AnthropicOutputConfigDto),
            tools = request.tools?.map(OllamaTools::forAnthropic),
        )
    }

    /** How many tokens of thinking each level asks for, of a model that takes a number. */
    private fun budget(level: ThinkingLevel): Int = when (level) {
        ThinkingLevel.OFF -> 0
        ThinkingLevel.LOW -> 2048
        ThinkingLevel.MEDIUM -> 8192
        ThinkingLevel.HIGH -> 16_000
    }

    /**
     * One message in blocks, its pictures first; `null` for the instructions, which go apart, and for one with
     * nothing in it.
     */
    private fun messageDto(message: PromptMessage): AnthropicMessageDto? {
        val sent = message.takeIf { it.role != PromptRole.SYSTEM }?.forCloud() ?: return null
        val words = sent.text.takeIf { it.isNotEmpty() }?.let(AnthropicContentBlockDto::text)
        val pictures = sent.images.map(AnthropicContentBlockDto::imageJpeg)
        return AnthropicMessageDto(role = sent.role.name.lowercase(Locale.ROOT), content = pictures + listOfNotNull(words))
    }

    /** The words or the thinking an event adds; `null` for every other event. */
    fun delta(event: AnthropicStreamEventDto): ChatDelta? {
        val delta = event.delta?.takeIf { event.type == "content_block_delta" } ?: return null
        return when (delta.type) {
            "text_delta" -> delta.text?.takeIf { it.isNotEmpty() }?.let(ChatDelta::Text)
            "thinking_delta" -> delta.thinking?.takeIf { it.isNotEmpty() }?.let(ChatDelta::Thinking)
            else -> null
        }
    }
}
