package app.hearth.chat

import app.hearth.domain.MessageId
import app.hearth.domain.MessageRole
import app.hearth.domain.MessageVersions
import kotlinx.coroutines.flow.update

// Changing a message that was already sent.

/** Puts a sent message back in the composer. Sending it takes the place of that message and everything after it, which are kept as another version. */
fun ChatPresenter.editAction(id: MessageId) = state.update { current ->
    val message = current.conversation.messages.firstOrNull { it.id == id }
    if (current.isStreaming || message == null || message.role != MessageRole.USER) {
        current
    } else {
        current.copy(editingMessageId = id, draft = message.text, pendingImages = message.images, pendingDocuments = message.documents)
    }
}

/** Gives up the edit and empties the composer; the sent message stands as it was. */
fun ChatPresenter.cancelEditAction() = state.update {
    it.copy(editingMessageId = null, draft = "", pendingImages = emptyList(), pendingDocuments = emptyList())
}

/**
 * Sets aside the message being edited, and all that followed it, as another version of the chat, ahead of the edited
 * one being sent.
 */
internal fun ChatPresenter.setAsideEditedMessages() = state.update { current ->
    val id = current.editingMessageId ?: return@update current
    current.copy(editingMessageId = null, conversation = MessageVersions.settingAside(id, current.conversation))
}
