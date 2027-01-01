package app.hearth.chat

import app.hearth.domain.ConversationId
import app.hearth.domain.MessageId
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

// Going to one message of a chat: the one request that a bookmark and a search across the chats both make, which
// the conversation carries out by scrolling to the message and marking it for a moment (`MessageJump.kt`).

/**
 * Asks the conversation to scroll to a message of the thread on screen, which it does once. A message that is not
 * in that thread, because it was deleted or belongs to a version that was set aside, is not asked for.
 */
fun ChatPresenter.jumpAction(id: MessageId) = state.update { current ->
    if (current.conversation.messages.any { it.id == id }) current.copy(scrollRequestId = id) else current
}

/** Hands the message the conversation was asked to scroll to over to it, so that it is scrolled to once only. */
fun ChatPresenter.takeScrollRequest(): MessageId? = state.getAndUpdate { it.copy(scrollRequestId = null) }.scrollRequestId

/**
 * Opens a saved chat, at one of its messages if one is given, as a search that found the message asks. A chat
 * that has gone meanwhile is not opened, and a message that has gone from it leaves the chat where it rests.
 */
fun ChatPresenter.openAction(id: ConversationId, messageId: MessageId?) {
    selectConversationAction(id)
    if (messageId != null && state.value.conversation.id == id) jumpAction(messageId)
}
