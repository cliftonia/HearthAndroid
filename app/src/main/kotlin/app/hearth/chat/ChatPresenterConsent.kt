package app.hearth.chat

import app.hearth.domain.ChatModel
import app.hearth.domain.ServerReachability
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import kotlinx.coroutines.flow.update

// What is settled before anything is sent: that there is a model, and that the user agrees to where it is.

/**
 * Whether the model may be sent something now. With no model the reason is shown. Where the chat would leave the
 * user's own server for the first time they are asked, and [action] is done once they agree. Nothing has been sent or
 * cleared by then, so refusing loses nothing.
 */
internal fun ChatPresenter.canReach(model: ChatModel?, action: () -> Unit): Boolean {
    if (model == null) {
        showNoModelError()
        return false
    }
    val recipient = cloudProviders.consentNeeded(model) ?: return true
    actionAwaitingConsent = action
    state.update { it.copy(consentRecipient = recipient) }
    return false
}

/** Whether the last message may be asked again, of the chat's own model or of [other] in its place. */
internal fun ChatPresenter.canAskAgain(model: ChatModel, other: ChatModel?): Boolean =
    canReach(model) { if (other == null) regenerateAction() else askAnotherModelAction(other) }

/** The user agrees: it is remembered for every chat with the same recipient, and what was waiting goes on. */
fun ChatPresenter.giveConsentAction() {
    val recipient = state.value.consentRecipient ?: return
    val action = actionAwaitingConsent
    refuseConsentAction()
    cloudProviders.allow(recipient)
    action?.invoke()
}

/**
 * The user does not agree: what was waiting is given up, and the message is still in the composer. So it is when the
 * chat or the message changes while the question stands: only what was seen may be sent.
 */
fun ChatPresenter.refuseConsentAction() {
    actionAwaitingConsent = null
    state.update { it.copy(consentRecipient = null) }
}

/** Says why there is no model to send to: none is chosen, or the server was reached and has none. */
internal fun ChatPresenter.showNoModelError() = state.update { it.copy(error = noModelsError() ?: ErrorViewConfiguration(ErrorKind.NO_MODEL)) }

/** What to say when the server was reached and has no models, and no provider has any either; `null` when that is not so. */
internal fun ChatPresenter.noModelsError(): ErrorViewConfiguration? {
    val store = dependencies.modelStore
    val isServerEmpty = store.models.value.isEmpty() && store.reachability.value == ServerReachability.REACHABLE
    return if (isServerEmpty) ErrorViewConfiguration(ErrorKind.NO_MODELS_ON_SERVER) else null
}

/**
 * Whether a voice conversation may begin. What is said is sent as messages are, and it has no place to ask, so the
 * user is asked before it opens; [action] is done once they agree. With no model it opens as it always has.
 */
internal fun ChatPresenter.canBeginVoice(action: () -> Unit): Boolean = state.value.selectedModel?.let { canReach(it, action) } ?: true

/** Opens the settings at the cloud providers. */
fun ChatPresenter.cloudProvidersAction() {
    delegate?.chatPresenterDidRequestCloudProviders()
}
