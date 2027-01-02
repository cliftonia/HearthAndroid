package app.hearth.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

// The chat completions wire format that OpenAI began and many services now speak: OpenAI itself, Google's Gemini
// through its compatible address, OpenRouter, and servers a user runs themselves. Only what the app sends and
// reads is described; everything a service adds beyond it is ignored.

/** A request for a reply, always streamed, with its token counts asked for at the end. */
@Serializable
data class OpenAiChatRequestDto(
    val model: String,
    val messages: List<OpenAiMessageDto>,
    /** How hard to think, for a service that takes the field; left out for one that does not. */
    val reasoning: OpenAiReasoningDto? = null,
    /** Gemini's way of saying the same. */
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
    /** The tools offered, in the form Ollama took from this format. */
    val tools: List<JsonElement>? = null,
    val stream: Boolean = true,
    @SerialName("stream_options") val streamOptions: OpenAiStreamOptionsDto = OpenAiStreamOptionsDto(),
)

@Serializable
data class OpenAiStreamOptionsDto(@SerialName("include_usage") val includeUsage: Boolean = true)

@Serializable
data class OpenAiReasoningDto(val effort: String)

/** One message. Its words alone are sent as text; with pictures they are sent as parts, each picture a data address. */
@Serializable(with = OpenAiMessageSerializer::class)
data class OpenAiMessageDto(val role: String, val text: String, val imagesBase64: List<String> = emptyList())

/** Writes a message as the format has it: `content` a string, or a list of parts when there are pictures. */
internal object OpenAiMessageSerializer : KSerializer<OpenAiMessageDto> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("OpenAiMessage")

    override fun serialize(encoder: Encoder, value: OpenAiMessageDto) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("A message is written as JSON only")
        json.encodeJsonElement(
            buildJsonObject {
                put("role", value.role)
                put("content", if (value.imagesBase64.isEmpty()) JsonPrimitive(value.text) else parts(value))
            },
        )
    }

    private fun parts(value: OpenAiMessageDto): JsonArray = buildJsonArray {
        if (value.text.isNotEmpty()) {
            add(
                buildJsonObject {
                    put("type", "text")
                    put("text", value.text)
                },
            )
        }
        value.imagesBase64.forEach { image ->
            add(
                buildJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") { put("url", "data:image/jpeg;base64,$image") }
                },
            )
        }
    }

    override fun deserialize(decoder: Decoder): OpenAiMessageDto = throw SerializationException("A message is only ever sent")
}

/** One piece of a streamed reply. Read leniently: services differ in what they add and in what they leave out. */
data class OpenAiChatChunkDto(
    val choices: List<OpenAiChoiceDto>? = null,
    /** The token counts, on the last piece from a service that reports them. */
    val usage: OpenAiUsageDto? = null,
    /** A failure reported after the stream had begun. */
    val error: OpenAiStreamErrorDto? = null,
) {
    companion object {
        /** The piece in one line of data; `null` when it is not a JSON object. */
        fun fromJson(text: String): OpenAiChatChunkDto? {
            val json = runCatching { hearthJson.decodeFromString(JsonObject.serializer(), text) }.getOrNull() ?: return null
            val choices = (json["choices"] as? JsonArray)?.map { choice ->
                OpenAiChoiceDto(((choice as? JsonObject)?.get("delta") as? JsonObject)?.let(::delta))
            }
            val usage = (json["usage"] as? JsonObject)?.let { OpenAiUsageDto(int(it["prompt_tokens"]), int(it["completion_tokens"])) }
            val error = (json["error"] as? JsonObject)?.let { OpenAiStreamErrorDto(string(it["message"]), int(it["code"])) }
            return OpenAiChatChunkDto(choices, usage, error)
        }

        /** The words and the thinking a piece adds. Thinking goes by three names, and is taken from the first that has any. */
        internal fun delta(json: JsonObject): OpenAiDeltaDto {
            val plain = listOf("reasoning", "reasoning_content").firstNotNullOfOrNull { name -> string(json[name])?.takeIf { it.isNotEmpty() } }
            val detailed = (json["reasoning_details"] as? JsonArray).orEmpty().mapNotNull { string((it as? JsonObject)?.get("text")) }.joinToString("")
            return OpenAiDeltaDto(content = string(json["content"]), reasoning = plain ?: detailed.ifEmpty { null }, toolCalls = toolCalls(json))
        }

        private fun toolCalls(json: JsonObject): List<ToolCallPieceDto> = (json["tool_calls"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.get("function") as? JsonObject }
            .map { ToolCallPieceDto(string(it["name"]), string(it["arguments"])) }

        private fun string(element: JsonElement?): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun int(element: JsonElement?): Int? = (element as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
    }
}

data class OpenAiChoiceDto(val delta: OpenAiDeltaDto?)

data class OpenAiDeltaDto(val content: String? = null, val reasoning: String? = null, val toolCalls: List<ToolCallPieceDto> = emptyList())

data class OpenAiUsageDto(val promptTokens: Int?, val completionTokens: Int?)

/** A failure inside a stream. The code is a status where the service gives a number, and is passed over where it gives a word. */
data class OpenAiStreamErrorDto(val message: String?, val code: Int?)

/** The answer to `models`. */
@Serializable
internal data class OpenAiModelListDto(val data: List<OpenAiModelDto>)

/** One model as a service lists it. Most say no more than its name; OpenRouter says what it can do. */
@Serializable
data class OpenAiModelDto(
    val id: String,
    @SerialName("context_length") val contextLength: Int? = null,
    val architecture: OpenAiArchitectureDto? = null,
    @SerialName("supported_parameters") val supportedParameters: List<String>? = null,
    /** What OpenRouter says of a model's thinking. Another service's use of the field is passed over. */
    @Serializable(with = OpenAiModelReasoningSerializer::class) val reasoning: OpenAiModelReasoningDto? = null,
)

@Serializable
data class OpenAiModelReasoningDto(
    /** Whether the model always thinks, and refuses a request that tells it not to. */
    val mandatory: Boolean? = null,
)

/** Reads only what the app knows of the field, so that a service that uses it for something else does not spoil the list. */
internal object OpenAiModelReasoningSerializer : JsonTransformingSerializer<OpenAiModelReasoningDto>(OpenAiModelReasoningDto.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement {
        val mandatory = ((element as? JsonObject)?.get("mandatory") as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
        return buildJsonObject { mandatory?.let { put("mandatory", it) } }
    }
}

@Serializable
data class OpenAiArchitectureDto(
    @SerialName("input_modalities") val inputModalities: List<String>? = null,
    @SerialName("output_modalities") val outputModalities: List<String>? = null,
)
