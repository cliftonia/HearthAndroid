package app.hearth.domain

import kotlinx.serialization.Serializable

/**
 * Another version of a chat from one point on: the messages that followed that point before the user edited the
 * first of them, set aside so that they can be shown again.
 *
 * A branch is never empty, and no message is in both a branch and the thread on screen. [MessageVersions] makes
 * branches and swaps them with the thread.
 */
@Serializable
data class MessageBranch(
    val id: MessageBranchId = MessageBranchId.new(),
    /** The message the branch follows; `null` when it takes the place of the chat's very first message. */
    val parentId: MessageId? = null,
    /** The set-aside messages, in order. */
    val messages: List<Message>,
)
