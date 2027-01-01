package app.hearth.domain

import java.util.UUID
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/** Who wrote a message: the user, or the model in reply. */
@Serializable
enum class MessageRole { USER, ASSISTANT }

/** A file attached to a message, reduced to the text read from it. */
@Serializable
data class AttachedDocument(val id: String = UUID.randomUUID().toString(), val name: String, val text: String)

/** One message of a conversation, as it is shown and as it is kept on the device. */
// Leaving a value out of what is written when it is the default (`EncodeDefault`) is still marked experimental by the library.
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Message(
    val id: MessageId = MessageId.new(),
    val role: MessageRole,
    val text: String,
    /** The model's reasoning before its reply, for models that show it. */
    val thinking: String = "",
    /** How long the model reasoned for. `null` until its reply begins, and for replies with no reasoning. */
    val thinkingSeconds: Int? = null,
    /** The web pages the reply was written from, in the order they are cited. */
    val sources: List<SearchSource> = emptyList(),
    /** Attached photos, each a JPEG in Base64, as the model server takes them. On a reply: the picture the app made. */
    val images: List<String> = emptyList(),
    val documents: List<AttachedDocument> = emptyList(),
    /** The other attempts at this reply, in the order they were made, without the one that is shown. */
    val otherVersions: List<ReplyVersion> = emptyList(),
    /** Where the shown attempt stands among them all, counting from zero. */
    val versionIndex: Int = 0,
    /**
     * Whether the reply is a research report, written from pages the app searched for and read. Asking for it
     * again researches again. A reply saved before there was research is not one.
     */
    val isResearch: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    /**
     * A summary of everything in the conversation before this message, written by the model once the chat had grown
     * long. A request then carries it and the messages from this one on, in place of the whole chat. It is never shown
     * as the message's text; `null` on every message that is not such a checkpoint.
     */
    val contextSummary: String? = null,
    /** The model that wrote the shown attempt at a reply; `null` for the user's messages, and for a reply saved before that was kept. */
    val modelId: ModelId? = null,
    /**
     * How fast and how long the shown attempt at a reply was, from the server's own figures; `null` for the user's
     * messages, for a reply the server reported nothing for, and for one that was stopped or failed.
     */
    val statistics: ReplyStatistics? = null,
    /**
     * When the user bookmarked the message, to find it again; `null` for a message that is not bookmarked. It belongs
     * to the message whichever of its attempts is shown, and goes wherever the message goes.
     */
    val bookmarkedAt: Long? = null,
    /**
     * The passages of the project's reference files the shown attempt cited, in the order of their numbers; kept
     * apart from [sources], which are web pages. Left out of what is written when there are none.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val documentSources: List<DocumentSource> = emptyList(),
) {
    /** Whether there is nothing in the message to send or show. */
    val isEmpty: Boolean get() = text.isEmpty() && images.isEmpty() && documents.isEmpty()

    /** Whether this is a reply that carries a picture the app made. */
    val isPicture: Boolean get() = role == MessageRole.ASSISTANT && images.isNotEmpty()

    /** The same message as the checkpoint of the given summary of everything before it, or as no checkpoint for `null`. */
    fun summarising(summary: String?): Message = copy(contextSummary = summary)

    /** Whether the user bookmarked the message. */
    val isBookmarked: Boolean get() = bookmarkedAt != null

    /** The same message bookmarked at the given moment, or with `null` not bookmarked. */
    fun bookmarked(at: Long?): Message = copy(bookmarkedAt = at)
}
