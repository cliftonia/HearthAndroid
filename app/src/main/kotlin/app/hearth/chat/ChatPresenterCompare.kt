package app.hearth.chat

import app.hearth.domain.ChatModel
import app.hearth.domain.Message
import app.hearth.domain.MessageId
import app.hearth.domain.MessageRole
import app.hearth.domain.versionCount
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Asking another model for the last reply again, and setting two versions of a reply beside each other.

/**
 * Whether another model may be asked for the given reply: it is the chat's last, written in words by a chat model,
 * and nothing is being written, edited or drawn at this moment. A report is researched, and a picture is drawn, by
 * other means than a chat model's reply.
 */
fun ChatViewModel.canAskAnotherModel(message: Message, hasModels: Boolean): Boolean =
    !isStreaming && editingMessageId == null && !isPictureMode && hasModels &&
        message.id == conversation.messages.lastOrNull()?.id &&
        message.role == MessageRole.ASSISTANT && !message.isPicture && !message.isResearch

/** Whether two versions of the given reply can be set beside each other: it has two at least, in words, and no reply is being written. */
fun ChatViewModel.canCompare(message: Message): Boolean =
    !isStreaming && message.role == MessageRole.ASSISTANT && message.versionCount > 1 && !message.isPicture

/** The reply whose versions are being compared, as it now stands in the chat. */
val ChatViewModel.comparedMessage: Message? get() = conversation.messages.firstOrNull { it.id == comparedMessageId }

/**
 * Asks the given model the question the last reply answers. Its answer arrives as a new version of that reply, as
 * trying again does, and the chat goes on with its own model.
 */
fun ChatPresenter.askAnotherModelAction(model: ChatModel) {
    val current = state.value
    val last = current.conversation.messages.lastOrNull() ?: return
    if (!current.canAskAnotherModel(last, dependencies.modelStore.models.value.isNotEmpty())) return
    regenerateAction(model)
    // The bar asks about the plan after a reply only while the chat's own model is a cloud one.
    if (model.isCloud && current.selectedModel?.isCloud != true && cloudUsageStore.hasKey.value) {
        val turn = turnJob
        scope.launch {
            turn?.join()
            cloudUsageStore.refresh()
        }
    }
}

/** Opens the comparison of the given reply's versions. */
fun ChatPresenter.compareAction(id: MessageId) = state.update { current ->
    val message = current.conversation.messages.firstOrNull { it.id == id }
    if (message != null && current.canCompare(message)) current.copy(comparedMessageId = id) else current
}

/** Closes the comparison, leaving the chat as it was. */
fun ChatPresenter.dismissCompareAction() = state.update { it.copy(comparedMessageId = null) }

/** Shows the version at the given place in the chat, as its answer to go on from, and closes the comparison. */
fun ChatPresenter.useComparedVersionAction(index: Int) {
    val id = state.value.comparedMessageId
    state.update { it.copy(comparedMessageId = null) }
    if (id != null) selectVersionAction(index, id)
}
