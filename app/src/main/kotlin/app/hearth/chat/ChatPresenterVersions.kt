package app.hearth.chat

import app.hearth.domain.MessageId
import app.hearth.domain.MessageVersions
import app.hearth.domain.VersionPlace
import app.hearth.domain.showingVersion
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Stepping between versions: of a reply that was asked for more than once, and of the chat that editing a message
// leaves behind.

/** Whether another version may be shown at this moment: not while a reply is being written, nor while a sent message is back in the composer. */
val ChatViewModel.canSwitchVersion: Boolean get() = !isStreaming && editingMessageId == null

/** Where a message stands among the versions at its point, counting from zero; `null` when it is the only one. */
fun ChatViewModel.versionPlace(id: MessageId): VersionPlace? = MessageVersions.versions(id, conversation)?.takeIf { it.count > 1 }

/**
 * Shows the version before or after the one the message belongs to, and saves the chat as it now stands. The version
 * left is kept, to be stepped back to.
 *
 * @param offset How many versions on: one for the next, minus one for the one before.
 */
fun ChatPresenter.switchVersionAction(id: MessageId, offset: Int) {
    val current = state.value
    if (!current.canSwitchVersion) return
    val switched = MessageVersions.switching(id, offset, current.conversation)
    if (switched == current.conversation) return
    // The suggestions and the notice belonged to the messages that have left, and so may the reply being read.
    state.update { it.copy(followUps = emptyList(), memoryNotice = null, conversation = switched) }
    if (current.speakingMessageId != null && switched.messages.none { it.id == current.speakingMessageId }) stopSpeaking()
    scope.launch { save(switched) }
}

/**
 * Shows another version of a reply that was asked for more than once, as stepping between its versions and "Use this
 * answer" in the comparison both do. A summary that covered the reply is dropped with it.
 */
fun ChatPresenter.selectVersionAction(index: Int, id: MessageId) {
    val current = state.value
    val message = current.conversation.messages.firstOrNull { it.id == id }
    if (current.isStreaming || message == null) return
    stopSpeaking()
    dropSummaries(id)
    state.update { it.copy(followUps = emptyList(), conversation = it.conversation.replacing(message.showingVersion(index))) }
    scope.launch { save(state.value.conversation) }
}
