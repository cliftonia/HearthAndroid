package app.hearth.domain

import app.hearth.data.OllamaTools
import app.hearth.data.OpenAiChatService
import app.hearth.data.OpenAiReasoningDto
import app.hearth.data.OpenAiResponsesEventDto
import app.hearth.data.OpenAiResponsesMessageDto
import app.hearth.data.OpenAiResponsesRequestDto
import app.hearth.data.OpenAiUsageDto
import java.util.Locale
import kotlinx.coroutines.flow.Flow

/**
 * OpenAI's own models are asked through its Responses API, where all of them call tools. The services that borrowed
 * its older chat format are asked in that ([OpenAiTransport]).
 */
internal object OpenAiResponsesTransport {
    /** OpenAI's reply to one request as it is written. */
    fun reply(request: ChatRequest, endpoint: CloudEndpoint, service: OpenAiChatService, now: () -> Long): Flow<ChatDelta> {
        val body = requestDto(request)
        return ChatTransport.timedReply(now) { emit ->
            var usage: OpenAiUsageDto? = null
            service.streamResponse(endpoint.forService(), body).collect { event ->
                delta(event)?.let { emit(it) }
                usage = event.usage ?: usage
            }
            usage?.let { TokenCounts(prompt = it.promptTokens, output = it.completionTokens) }
        }
    }

    fun requestDto(request: ChatRequest) = OpenAiResponsesRequestDto(
        model = ModelAddress.of(request.model.id).name,
        input = request.messages.mapNotNull { it.forCloud() }
            .map { OpenAiResponsesMessageDto.of(it.role.name.lowercase(Locale.ROOT), it.text, it.images) },
        tools = request.tools?.map(OllamaTools::forResponses),
        reasoning = if (request.model.canThink) {
            OpenAiReasoningDto(CloudEffort.word(request.thinking, ModelAddress.of(request.model.id).name, CloudProviderKind.OPENAI))
        } else {
            null
        },
    )

    /** What an event adds to the reply; `null` for an event that adds nothing the app shows or does. */
    fun delta(event: OpenAiResponsesEventDto): ChatDelta? {
        val words = event.delta?.takeIf { it.isNotEmpty() }
        return when (event.type) {
            "response.output_text.delta", "response.refusal.delta" -> words?.let(ChatDelta::Text)
            "response.reasoning_summary_text.delta", "response.reasoning_text.delta" -> words?.let(ChatDelta::Thinking)
            else -> event.call?.let { call -> ToolCallCollector().apply { add(call) }.deltas().firstOrNull() }
        }
    }
}
