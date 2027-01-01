package app.hearth.chat

import android.util.Log
import app.hearth.domain.ChatModel
import app.hearth.domain.ContextCheckpoint
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.MessageId
import app.hearth.domain.contextCheckpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Summarising the older turns of a long chat once a reply to it has finished.

/**
 * Has the older turns of the open chat summarised if it has grown long, without being waited for: sending goes on as
 * it would, and the summary is used from whichever request follows its arrival.
 *
 * Nothing is begun while a reply is being written, or while this chat is already being summarised; a later reply
 * tries again.
 */
internal fun ChatPresenter.summariseIfLong(model: ChatModel) {
    val conversation = state.value.conversation
    if (state.value.isStreaming || summaryJobs.containsKey(conversation.id)) return
    // The chat's own model says how long the chat may grow; the summary may be written by another.
    val writer = sideRequestModel(model) ?: return
    // Noted before it runs, so that it finds itself there when it ends.
    val job = scope.launch(start = CoroutineStart.LAZY) { summarise(conversation, model, writer) }
    summaryJobs[conversation.id] = job
    job.invokeOnCompletion { if (summaryJobs[conversation.id] === job) summaryJobs.remove(conversation.id) }
    job.start()
}

/**
 * Drops the summaries of the open chat that cover the given message, once what it says has changed, as when a reply
 * is switched to another attempt at it: those kept on any later message, and one still being asked for. The chat is
 * then sent whole from the last summary still standing, and the next reply has a fresh one made.
 */
internal fun ChatPresenter.dropSummaries(id: MessageId) {
    summaryJobs[state.value.conversation.id]?.cancel()
    state.update { current ->
        val messages = current.conversation.messages
        val index = messages.indexOfFirst { it.id == id }
        if (index < 0 || messages.drop(index + 1).none { it.contextSummary != null }) return@update current
        current.copy(
            conversation = current.conversation.copy(
                messages = messages.mapIndexed { place, message -> if (place > index) message.summarising(null) else message },
            ),
        )
    }
}

/**
 * Gives up every summary still being asked for, and waits out one being written, so that nothing is saved to a chat
 * after it has been deleted or everything has been erased.
 */
internal suspend fun ChatPresenter.settleSummaries() {
    summaryJobs.values.toList().forEach { it.cancelAndJoin() }
}

/** Asks for the summary and keeps it. A failure is logged and changes nothing. */
private suspend fun ChatPresenter.summarise(conversation: Conversation, model: ChatModel, writer: ChatModel) {
    try {
        val settings = dependencies.settingsStore.settings.value
        val checkpoint = dependencies.chat.contextCheckpoint(conversation.messages, model, settings, writer) ?: return
        keep(checkpoint, conversation.id)
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: Exception) {
        Log.e(ChatPresenter.TAG, "Summarising the chat failed: ${failure.javaClass.simpleName}")
    }
}

/**
 * Writes the summary to the message it belongs on and saves the chat. A summary whose message is no longer in the
 * chat, as when the user has since edited an earlier one, is dropped.
 */
private suspend fun ChatPresenter.keep(checkpoint: ContextCheckpoint, id: ConversationId) {
    currentCoroutineContext().ensureActive()
    if (state.value.conversation.id != id) {
        val stored = dependencies.conversationStore.conversation(id) ?: return
        val message = stored.messages.firstOrNull { it.id == checkpoint.messageId } ?: return
        saveLeft(stored.replacing(message.summarising(checkpoint.summary)))
        return
    }
    state.update { current ->
        val message = current.conversation.messages.firstOrNull { it.id == checkpoint.messageId }
        if (current.conversation.id != id || message == null) {
            current
        } else {
            current.copy(conversation = current.conversation.replacing(message.summarising(checkpoint.summary)))
        }
    }
    val open = state.value.conversation
    // A reply being written into the open chat saves the chat, summary included, when it ends.
    val holdsSummary = open.messages.any { it.id == checkpoint.messageId && it.contextSummary != null }
    if (open.id == id && !isWriting(id) && holdsSummary) save(open)
}
