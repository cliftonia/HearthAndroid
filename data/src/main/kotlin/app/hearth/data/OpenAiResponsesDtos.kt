package app.hearth.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

// OpenAI's Responses API, as far as the app sends and reads it. Its newest models call tools here alone, and not
// through chat completions, which other services still speak.

/** A request for a reply. Nothing of it is kept by OpenAI to be continued from: each request carries the whole chat. */
@Serializable
data class OpenAiResponsesRequestDto(
    val model: String,
    val input: List<OpenAiResponsesMessageDto>,
    val tools: List<JsonElement>? = null,
    /** How hard to think; left out for a model that does not. */
    val reasoning: OpenAiReasoningDto? = null,
    val stream: Boolean = true,
    val store: Boolean = false,
)

/** One message. The content is its words, or a list of parts when there are pictures. */
@Serializable
data class OpenAiResponsesMessageDto(val role: String, val content: JsonElement) {
    companion object {
        fun of(role: String, text: String, imagesBase64: List<String> = emptyList()): OpenAiResponsesMessageDto {
            if (imagesBase64.isEmpty()) return OpenAiResponsesMessageDto(role, JsonPrimitive(text))
            val parts = buildJsonArray {
                if (text.isNotEmpty()) add(part("input_text", "text", text))
                imagesBase64.forEach { add(part("input_image", "image_url", "data:image/jpeg;base64,$it")) }
            }
            return OpenAiResponsesMessageDto(role, parts)
        }

        private fun part(type: String, name: String, value: String): JsonObject = buildJsonObject {
            put("type", type)
            put(name, value)
        }
    }
}

/** One event of a streamed reply. Its [type] says which of the other fields it carries. */
data class OpenAiResponsesEventDto(
    val type: String,
    /** The words added, on the events that add any. */
    val delta: String? = null,
    /** A tool call, once it is finished. */
    val call: ToolCallPieceDto? = null,
    /** The token counts, on the event that ends the reply. */
    val usage: OpenAiUsageDto? = null,
    /** What went wrong, on the events that say the reply failed. */
    val error: OpenAiResponsesErrorDto? = null,
) {
    companion object {
        /**
         * The event in one line of data; `null` when it is not one. A field of another form than expected is passed
         * over, since kinds of event the app does not know use the same names for other things.
         */
        fun fromJson(text: String): OpenAiResponsesEventDto? {
            val json = runCatching { hearthJson.decodeFromString(JsonObject.serializer(), text) }.getOrNull() ?: return null
            val type = json.text("type") ?: return null
            val response = json["response"] as? JsonObject
            val item = (json["item"] as? JsonObject)?.takeIf { type == "response.output_item.done" && it.text("type") == "function_call" }
            // An `error` gives its words beside its type or within.
            val error = json["error"] as? JsonObject ?: response?.get("error") as? JsonObject ?: json.takeIf { type == "error" }
            return OpenAiResponsesEventDto(
                type = type,
                delta = json.text("delta"),
                call = item?.let { ToolCallPieceDto(it.text("name"), it.text("arguments")) },
                usage = (response?.get("usage") as? JsonObject)?.let { OpenAiUsageDto(it.number("input_tokens"), it.number("output_tokens")) },
                error = error?.let { OpenAiResponsesErrorDto(it.text("code"), it.text("message")) },
            )
        }

        private fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.number(name: String): Int? = (get(name) as? JsonPrimitive)?.intOrNull
    }
}

data class OpenAiResponsesErrorDto(val code: String?, val message: String?)

/**
 * A piece of a tool call. The first names the tool, and it and those after it each add to the arguments, which are
 * JSON written as text.
 */
data class ToolCallPieceDto(val name: String?, val arguments: String?)
