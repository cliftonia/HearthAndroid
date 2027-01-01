package app.hearth.domain

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/** One chat from first message to last, as it is shown and as it is kept on the device. */
// Leaving a value out of what is written when it is the default (`EncodeDefault`) is still marked experimental by the library.
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Conversation(
    val id: ConversationId = ConversationId.new(),
    val title: String = "",
    /** The model last used here, chosen again when the conversation is reopened. */
    val modelId: ModelId? = null,
    val messages: List<Message> = emptyList(),
    val isPinned: Boolean = false,
    /** A private conversation is given no memories and writes none. */
    val isPrivate: Boolean = false,
    /** The project the conversation belongs to; `null` when it is in none. One saved before projects existed is in none. */
    val projectId: ProjectId? = null,
    val createdAt: Long = System.currentTimeMillis(),
    /** When a reply last finished here; the chat list is ordered and grouped by it. On the wire it is `lastActivityAt`. */
    val updatedAt: Long = System.currentTimeMillis(),
    /**
     * When anything about the conversation last changed, a rename or a pin included. It is what sync compares to
     * decide which of two copies is newer, and is stamped by [ConversationStore], never by the screens. A
     * conversation saved before sync takes it from when it was last active.
     */
    val modifiedAt: Long = maxOf(createdAt, updatedAt),
    /** The scheduled task that filed this chat on the hub; `null` for a chat begun by the user. */
    val taskId: String? = null,
    /**
     * The other versions of the chat: what followed a message before it was edited, set aside so that it can be shown
     * again ([MessageVersions]). Empty for a chat in which nothing was ever edited, and then left out of what is saved.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val branches: List<MessageBranch> = emptyList(),
    /** The role the conversation was given when a persona was chosen for it, as the persona then stood; `null` for a chat with none. */
    val persona: ChatPersona? = null,
    /**
     * Whether the conversation was brought in from another service's export. Its replies were written elsewhere, from
     * whatever that service read, so memory is closed to it. Left out of what is saved unless it is so.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val isImported: Boolean = false,
    /**
     * The tags the chat carries, in the order they were added ([TagRule]); a private chat has none. Left out of what
     * is saved when there are none, and whatever is read from a file is made to the rule ([TagListSerializer]).
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @Serializable(with = TagListSerializer::class) val tags: List<String> = emptyList(),
) {
    /** A copy whose message with the same identifier is swapped for the given one. */
    fun replacing(message: Message): Conversation = copy(messages = messages.map { if (it.id == message.id) message else it })

    /**
     * A copy whose message with the same identifier is swapped for the given one as the turn that is writing it holds
     * it. A bookmark is the user's to set and not the turn's, so the message keeps the one it has here, which may
     * have been set or taken away since the turn began.
     */
    fun replacingWritten(message: Message): Conversation =
        copy(messages = messages.map { if (it.id == message.id) message.bookmarked(it.bookmarkedAt) else it })
}
