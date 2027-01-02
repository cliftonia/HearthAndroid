package app.hearth.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// Anthropic's Messages API, as far as the app sends and reads it.

/** A request for a reply, always streamed. The instructions go apart from the conversation. */
@Serializable
data class AnthropicMessagesRequestDto(
    val model: String,
    @SerialName("max_tokens") val maxTokens: Int,
    val system: String? = null,
    val messages: List<AnthropicMessageDto>,
    val thinking: AnthropicThinkingDto? = null,
    @SerialName("output_config") val outputConfig: AnthropicOutputConfigDto? = null,
    val tools: List<JsonElement>? = null,
    val stream: Boolean = true,
)

@Serializable
data class AnthropicMessageDto(val role: String, val content: List<AnthropicContentBlockDto>)

/** One block of a message: words, or a picture. */
@Serializable
data class AnthropicContentBlockDto(val type: String, val text: String? = null, val source: AnthropicImageSourceDto? = null) {
    companion object {
        fun text(text: String) = AnthropicContentBlockDto(type = "text", text = text)

        fun imageJpeg(base64: String) =
            AnthropicContentBlockDto(type = "image", source = AnthropicImageSourceDto(type = "base64", mediaType = "image/jpeg", data = base64))
    }
}

@Serializable
data class AnthropicImageSourceDto(val type: String, @SerialName("media_type") val mediaType: String, val data: String)

/** How a model is asked to think: as much as it sees fit, or within a number of tokens. */
@Serializable
data class AnthropicThinkingDto(val type: String, @SerialName("budget_tokens") val budgetTokens: Int? = null, val display: String? = null) {
    companion object {
        /** The model decides how much to think, and its thinking is sent back in summary. */
        val adaptive = AnthropicThinkingDto(type = "adaptive", display = "summarized")

        fun enabled(budgetTokens: Int) = AnthropicThinkingDto(type = "enabled", budgetTokens = budgetTokens)
    }
}

@Serializable
data class AnthropicOutputConfigDto(val effort: String)

/** One event of a streamed reply. */
@Serializable
data class AnthropicStreamEventDto(
    val type: String,
    val message: AnthropicStreamMessageDto? = null,
    val delta: AnthropicDeltaDto? = null,
    /** What a block that begins is, with the tool's name when it is a tool call. */
    @SerialName("content_block") val contentBlock: AnthropicBlockStartDto? = null,
    val usage: AnthropicUsageDto? = null,
    val error: AnthropicErrorDto? = null,
)

@Serializable
data class AnthropicBlockStartDto(val type: String, val name: String? = null)

@Serializable
data class AnthropicStreamMessageDto(val usage: AnthropicUsageDto? = null)

@Serializable
data class AnthropicDeltaDto(
    val type: String? = null,
    val text: String? = null,
    val thinking: String? = null,
    /** More of a tool call's arguments, which are JSON written as text. */
    @SerialName("partial_json") val partialJson: String? = null,
)

@Serializable
data class AnthropicUsageDto(
    @SerialName("input_tokens") val inputTokens: Int? = null,
    @SerialName("output_tokens") val outputTokens: Int? = null,
    @SerialName("cache_creation_input_tokens") val cacheCreationInputTokens: Int? = null,
    @SerialName("cache_read_input_tokens") val cacheReadInputTokens: Int? = null,
) {
    /** Everything the model read for this request: what was sent, and what was read from or written to its cache. */
    val promptTokens: Int?
        get() = inputTokens?.let { it + (cacheCreationInputTokens ?: 0) + (cacheReadInputTokens ?: 0) }
}

@Serializable
data class AnthropicErrorDto(val type: String? = null, val message: String? = null)

/** One page of the answer to `v1/models`. */
@Serializable
internal data class AnthropicModelListDto(
    val data: List<AnthropicModelDto>,
    @SerialName("has_more") val hasMore: Boolean? = null,
    @SerialName("last_id") val lastId: String? = null,
)

/** One model as the API lists it, with what it can take in, write and do. */
@Serializable
data class AnthropicModelDto(
    val id: String,
    @SerialName("max_input_tokens") val maxInputTokens: Int? = null,
    @SerialName("max_tokens") val maxTokens: Int? = null,
    val capabilities: AnthropicCapabilitiesDto? = null,
)

@Serializable
data class AnthropicCapabilitiesDto(
    @SerialName("image_input") val imageInput: AnthropicSupportDto? = null,
    val thinking: AnthropicThinkingSupportDto? = null,
    val effort: AnthropicEffortSupportDto? = null,
)

@Serializable
data class AnthropicSupportDto(val supported: Boolean? = null)

@Serializable
data class AnthropicThinkingSupportDto(val supported: Boolean? = null, val types: AnthropicThinkingTypesDto? = null)

@Serializable
data class AnthropicThinkingTypesDto(val adaptive: AnthropicSupportDto? = null, val enabled: AnthropicSupportDto? = null)

@Serializable
data class AnthropicEffortSupportDto(
    val supported: Boolean? = null,
    val low: AnthropicSupportDto? = null,
    val medium: AnthropicSupportDto? = null,
    val high: AnthropicSupportDto? = null,
)
