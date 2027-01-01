package app.hearth.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// The shapes Hearth Hub exchanges, as written down in the hub's docs/WIRE_FORMAT.md. Times are whole milliseconds
// since 1970 here and ISO-8601 text on the wire, by `WireTimeSerializer`.

/** What `GET /health` answers. */
@Serializable
data class SyncHealthDto(
    val ok: Boolean = false,
    val seq: Long = 0,
    val hubId: String,
    val authRequired: Boolean? = null,
)

/** One item as the hub holds it, in the list of changes and in the answer to a `PUT`. */
@Serializable
data class SyncEnvelopeDto(
    val kind: String,
    val id: String,
    @Serializable(with = WireTimeSerializer::class) val updatedAt: Long,
    val updatedBy: String,
    val deleted: Boolean = false,
    /** The item itself, kept as raw JSON until its kind is known; `{}` in a tombstone. */
    val body: JsonObject? = null,
    val seq: Long = 0,
)

/** One page of `GET /v1/changes`. */
@Serializable
data class SyncChangesDto(
    val hubId: String,
    val items: List<SyncEnvelopeDto> = emptyList(),
    /** The cursor to ask from next. */
    val next: Long,
    val hasMore: Boolean = false,
    /** How many items of the page could not be read and were left out of [items]. Counted here, not sent by the hub. */
    @Transient val unreadable: Int = 0,
)

/**
 * One page of `GET /v1/changes` as it arrives, each item still raw JSON. The items are read one at a time, so that
 * one this app cannot read, for a time in another form or a field left out, does not cost the rest of the page and
 * every page after it.
 */
@Serializable
internal data class SyncChangesPageDto(
    val hubId: String,
    val items: List<JsonElement> = emptyList(),
    val next: Long,
    val hasMore: Boolean = false,
) {
    /** The page with every item that can be read, in order, and the count of those that cannot. The cursor is the hub's. */
    fun read(): SyncChangesDto {
        val envelopes = items.mapNotNull { item ->
            try {
                SyncWire.json.decodeFromJsonElement(SyncEnvelopeDto.serializer(), item)
            } catch (failure: IllegalArgumentException) {
                // A `SerializationException` is one of these. What the item held is not kept or reported.
                null
            }
        }
        return SyncChangesDto(hubId, envelopes, next, hasMore, unreadable = items.size - envelopes.size)
    }
}

/** The body of `PUT /v1/items/<kind>/<id>`. A tombstone has no body. */
@Serializable
data class SyncPutDto(
    @Serializable(with = WireTimeSerializer::class) val updatedAt: Long,
    val updatedBy: String,
    val deleted: Boolean,
    val body: JsonObject? = null,
)

/** What the hub answered to a `PUT`: kept, refused for a newer item it holds, or refused as too large. */
sealed interface SyncPutResultDto {
    data class Accepted(val item: SyncEnvelopeDto) : SyncPutResultDto

    /** The hub holds a newer version, which the device is to take instead. */
    data class Conflict(val item: SyncEnvelopeDto) : SyncPutResultDto

    /** The item is larger than the hub takes, so it was not sent, or was refused. */
    data object TooLarge : SyncPutResultDto
}

/** The answer to a `PUT`, accepted or not. */
@Serializable
internal data class SyncPutAnswerDto(val accepted: Boolean = false, val item: SyncEnvelopeDto)

// Bodies. Optional fields are nullable here, so that a body missing them, or giving them as `null`, still reads.

/** A conversation's body, schema 1. */
@Serializable
data class ConversationBodyDto(
    val schema: Int,
    val title: String? = null,
    val modelId: String? = null,
    val isPinned: Boolean? = null,
    val projectId: String? = null,
    @Serializable(with = WireTimeSerializer::class) val createdAt: Long,
    @Serializable(with = WireTimeSerializer::class) val lastActivityAt: Long? = null,
    val messages: List<MessageDto>? = null,
    /** The other versions of the chat, set aside when a message was edited; left out of a chat that has none. */
    val branches: List<MessageBranchDto>? = null,
    /** The role the chat was given when a persona was chosen for it; left out of a chat that has none. */
    val persona: ChatPersonaDto? = null,
    /** Whether the chat was brought in from another service's export; left out of one that was not. */
    val isImported: Boolean? = null,
    /** The tags the chat carries, in the order they were added; left out of a chat that has none. */
    val tags: List<String>? = null,
)

/** The role a chat was given: a copy of a persona's name and instructions as they stood when it was chosen. */
@Serializable
data class ChatPersonaDto(val name: String? = null, val instructions: String? = null)

/** The messages that followed one point of a conversation before the first of them was edited. */
@Serializable
data class MessageBranchDto(
    val id: String,
    /** The message the branch follows; left out when it takes the place of the conversation's first message. */
    val parentId: String? = null,
    val messages: List<MessageDto>,
)

/** One message of a conversation's body. Pictures are JPEGs in standard Base64. */
@Serializable
data class MessageDto(
    val id: String,
    val role: String,
    val text: String? = null,
    val thinking: String? = null,
    val thinkingSeconds: Int? = null,
    val sources: List<SearchSourceDto>? = null,
    val images: List<String>? = null,
    val documents: List<DocumentDto>? = null,
    val otherVersions: List<ReplyVersionDto>? = null,
    val versionIndex: Int? = null,
    val isResearch: Boolean? = null,
    @Serializable(with = WireTimeSerializer::class) val createdAt: Long,
    /** A summary of the conversation before this message, on the message a long chat is now sent from; left out of every other message. */
    val contextSummary: String? = null,
    /** The model that wrote the shown attempt at a reply; left out of the user's messages and of older replies. */
    val modelId: String? = null,
    /** How fast and how long the shown attempt was, as the server reported it; left out where it reported nothing. */
    val statistics: ReplyStatisticsDto? = null,
    /** When the user bookmarked the message; left out of a message that is not bookmarked. */
    @Serializable(with = WireTimeSerializer::class) val bookmarkedAt: Long? = null,
    /** The passages of reference files the shown attempt cited; left out of a message that cited none. */
    val documentSources: List<DocumentSourceDto>? = null,
)

/** An earlier or later attempt at a reply. */
@Serializable
data class ReplyVersionDto(
    val text: String? = null,
    val thinking: String? = null,
    val thinkingSeconds: Int? = null,
    val sources: List<SearchSourceDto>? = null,
    /** The model that wrote the attempt; left out of one made before that was kept. */
    val modelId: String? = null,
    /** How fast and how long the attempt was; left out where the server reported nothing. */
    val statistics: ReplyStatisticsDto? = null,
    /** The passages of reference files the attempt cited; left out where it cited none. */
    val documentSources: List<DocumentSourceDto>? = null,
)

/**
 * A passage of a project's reference file that a reply cited. Every field may be missing in what another app wrote:
 * one without a number, a place or a file's identifier is dropped by whoever reads it.
 */
@Serializable
data class DocumentSourceDto(
    /** The number the reply cites it by. */
    val number: Int? = null,
    /** The file's identifier, a lowercase UUID. */
    val documentId: String? = null,
    val name: String? = null,
    /** The page the passage begins on; left out for a file without pages. */
    val page: Int? = null,
    /** Where the passage stands among the file's passages, counting from one. */
    val ordinal: Int? = null,
    /** The passage's first words. */
    val excerpt: String? = null,
)

/** The figures a server reported for one attempt at a reply. Every one is left out where it is not known. */
@Serializable
data class ReplyStatisticsDto(
    /** How many tokens the model wrote. */
    val outputTokens: Int? = null,
    /** How long the model took to write them, in seconds. */
    val generationSeconds: Double? = null,
    /** How many tokens the model was given to read. */
    val promptTokens: Int? = null,
    /** How long the first word took to arrive after the reply was asked for, in seconds. */
    val firstWordSeconds: Double? = null,
)

/** A web page a reply was written from. Its address is untrusted. */
@Serializable
data class SearchSourceDto(val title: String? = null, val url: String, val snippet: String? = null)

/** A file reduced to its text, attached to a message or kept by a project. */
@Serializable
data class DocumentDto(val id: String, val name: String? = null, val text: String? = null)

/** A project's body, schema 1. */
@Serializable
data class ProjectBodyDto(
    val schema: Int,
    val name: String? = null,
    val instructions: String? = null,
    val documents: List<DocumentDto>? = null,
    @Serializable(with = WireTimeSerializer::class) val createdAt: Long,
)

/** A memory's body, schema 1. */
@Serializable
data class MemoryBodyDto(
    val schema: Int,
    val text: String,
    val isFromUser: Boolean? = null,
    @Serializable(with = WireTimeSerializer::class) val createdAt: Long,
)

/**
 * A scheduled task's body: a question the hub asks a cloud model on a schedule, filing each answer as a new chat.
 * The apps write everything but `lastRunAt` and `lastRunFailed`, which the hub writes after each run. The hub reads
 * no `schema`; the apps write one all the same.
 */
@Serializable
data class TaskBodyDto(
    val schema: Int? = null,
    val title: String? = null,
    val prompt: String? = null,
    val model: String? = null,
    val schedule: TaskScheduleDto? = null,
    val isEnabled: Boolean? = null,
    val usesWebSearch: Boolean? = null,
    /** When the hub last ran it, in seconds since 1970. */
    val lastRunAt: Double? = null,
    val lastRunFailed: Boolean? = null,
    @Serializable(with = WireTimeSerializer::class) val createdAt: Long? = null,
)

/**
 * When a task runs. `kind` is `daily` (with `time` and `timeZone`), `weekly` (with `weekday` too, 1 for Monday to 7
 * for Sunday) or `once` (with `at`, in seconds since 1970). It has no `id`, so it is written whole every time.
 */
@Serializable
data class TaskScheduleDto(
    val kind: String,
    /** `HH:MM`, in 24 hours. */
    val time: String? = null,
    val weekday: Int? = null,
    /** An IANA time zone, such as `Australia/Brisbane`. */
    val timeZone: String? = null,
    val at: Double? = null,
)
