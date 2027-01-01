package app.hearth.data

import java.io.InputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeToSequence

// The shapes of `conversations.json` in a ChatGPT data export. The format has changed over time and is not promised
// to stay as it is, so everything is read tolerantly: a part that is missing or of another type is read as absent,
// and one chat that cannot be read does not stop the others. Nothing here is ever sent anywhere.

/**
 * One chat: its name, its times, and every message ever written in it as a tree, of which one path is the chat as it
 * was last shown.
 */
class ChatGptConversationDto(
    /** The chat's identifier, from `conversation_id` or, in files that have none, `id`. */
    val id: String?,
    val title: String?,
    /** Seconds since 1970. */
    val createTime: Double?,
    val updateTime: Double?,
    /** The last message of the path that was shown. */
    val currentNode: String?,
    /** Every node of the tree, by its identifier. */
    val mapping: Map<String, ChatGptNodeDto>,
)

/** One node of a chat's tree. It may hold no message, as the root does. */
class ChatGptNodeDto(val parent: String?, val children: List<String>, val message: ChatGptMessageDto?)

/** One message of a chat, reduced to what an import reads. */
class ChatGptMessageDto(
    /** Who wrote it: `user`, `assistant`, `system` or `tool`. */
    val role: String?,
    /** Seconds since 1970. */
    val createTime: Double?,
    /** What the content is: `text`, `multimodal_text`, `code`, `thoughts` and others. */
    val contentKind: String?,
    /**
     * Whom the message is addressed to: `all` for one the reader saw, or the name of a tool for a call the assistant
     * made to it, which is written as text all the same. `null` where the file does not say.
     */
    val recipient: String?,
    /** The parts of the content that are text, in order, the words of a part spoken aloud among them. */
    val textParts: List<String>,
    /** Whether the content had parts that are neither, such as a picture. */
    val hasOtherParts: Boolean,
    /** Whether the message was kept from the reader, as the instructions a chat begins with are. */
    val isHidden: Boolean,
)

/** Reads the chats of an export. */
object ChatGptExport {
    /** The kind of part that holds what was said aloud in a voice chat, beside the sound. */
    private const val SPOKEN_KIND = "audio_transcription"

    /**
     * The entries of the file, read one at a time as the sequence is walked, so that the whole file is never held in
     * memory: `null` for an entry that is not a chat that could be read.
     *
     * Walking it throws (a `SerializationException` or an `IOException`) when the file is not a list, or stops
     * being one part of the way through. The caller closes [stream].
     */
    @OptIn(ExperimentalSerializationApi::class)
    fun conversations(stream: InputStream): Sequence<ChatGptConversationDto?> =
        Json.decodeToSequence<JsonElement>(stream, DecodeSequenceMode.ARRAY_WRAPPED).map(::conversation)

    /** A chat; `null` when there is no tree of messages, which is what makes an entry a chat. */
    private fun conversation(element: JsonElement): ChatGptConversationDto? {
        val fields = element as? JsonObject ?: return null
        val mapping = fields["mapping"] as? JsonObject ?: return null
        return ChatGptConversationDto(
            id = fields.string("conversation_id") ?: fields.string("id"),
            title = fields.string("title"),
            createTime = fields.seconds("create_time"),
            updateTime = fields.seconds("update_time"),
            currentNode = fields.string("current_node"),
            mapping = mapping.mapValues { node(it.value) },
        )
    }

    /** A node. One that cannot be read is one with no message and no links. */
    private fun node(element: JsonElement): ChatGptNodeDto {
        val fields = element as? JsonObject
        val children = (fields?.get("children") as? JsonArray)?.map { it.string() }
        return ChatGptNodeDto(
            parent = fields?.string("parent"),
            // A list with anything in it that is not a name is no list of children at all.
            children = children?.filterNotNull()?.takeIf { it.size == children.size }.orEmpty(),
            message = (fields?.get("message") as? JsonObject)?.let(::message),
        )
    }

    private fun message(fields: JsonObject): ChatGptMessageDto {
        val content = fields["content"] as? JsonObject
        val parts = content?.get("parts") as? JsonArray
        // A voice chat keeps what was said as a part of its own, beside the sound.
        val texts = parts?.map { it.string() ?: spoken(it) }
        return ChatGptMessageDto(
            role = (fields["author"] as? JsonObject)?.string("role"),
            createTime = fields.seconds("create_time"),
            contentKind = content?.string("content_type"),
            recipient = fields.string("recipient"),
            // Some files write a message's text on its own, with no list of parts.
            textParts = texts?.filterNotNull() ?: listOfNotNull(content?.string("text")),
            hasOtherParts = texts?.any { it == null } == true,
            isHidden = ((fields["metadata"] as? JsonObject)?.get("is_visually_hidden_from_conversation") as? JsonPrimitive)
                ?.takeIf { !it.isString }?.booleanOrNull == true,
        )
    }

    /** What was said, for a part of the kind `audio_transcription`; `null` for every other kind of part. */
    private fun spoken(part: JsonElement): String? =
        (part as? JsonObject)?.takeIf { it.string("content_type") == SPOKEN_KIND }?.string("text")

    private fun JsonElement.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.string(key: String): String? = this[key]?.string()

    /** A time written as a number, or as a number in quotes; `null` for anything else. */
    private fun JsonObject.seconds(key: String): Double? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }
}
