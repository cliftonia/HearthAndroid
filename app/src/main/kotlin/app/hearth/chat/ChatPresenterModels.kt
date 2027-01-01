package app.hearth.chat

import app.hearth.domain.ChatModel
import app.hearth.domain.CloudProviderStore
import app.hearth.domain.ModelFallbackRule
import app.hearth.domain.ModelId
import app.hearth.domain.SideRequestRule
import kotlinx.coroutines.flow.update

// Which model a chat is held with when the one it wants is not listed, which model the short requests beside a chat
// go to, and the cloud providers' keys, read again as the app comes to the front.

/** The cloud providers the user has set up, whose models are listed after the server's. */
val ChatPresenter.cloudProviders: CloudProviderStore get() = dependencies.modelStore.cloud

/**
 * The model a short request beside a chat is sent to: the chat's own, unless that is a cloud provider's and there is
 * a chat server, which then answers instead. `null` when the request is not to be made.
 */
internal fun ChatPresenter.sideRequestModel(model: ChatModel): ChatModel? {
    val settings = dependencies.settingsStore.settings.value
    return SideRequestRule.model(
        chatModel = model,
        isServerConfigured = settings.ollamaUrl != null,
        serverModels = dependencies.modelStore.serverModels.value,
        defaultId = settings.defaultModelId,
    )
}

/**
 * Keeps the chosen model if it is still listed; otherwise settles on the one [ModelFallbackRule] allows: the chat's
 * own, or for a chat without one the default, and in place of either that is gone only a model on the user's own
 * server. With none it may use, no model is chosen, and sending says so.
 */
internal fun ChatPresenter.selectAvailableModel() {
    val selected = state.value.selectedModel
    if (selected != null && dependencies.modelStore.models.value.any { it.id == selected.id }) return
    val model = fallbackModel(state.value.conversation.modelId)
    state.update { it.copy(selectedModel = model) }
}

/**
 * The model [ModelFallbackRule] gives for the open chat, last held with the given model, from the models now listed.
 * A chat that has been held and names no model is given one of the server's alone, never a cloud provider's.
 */
internal fun ChatPresenter.fallbackModel(chatId: ModelId?): ChatModel? {
    val settings = dependencies.settingsStore.settings.value
    val current = state.value.selectedModel
    val offer = ModelFallbackRule.Offer(
        serverModels = dependencies.modelStore.serverModels.value,
        cloudModels = cloudProviders.models,
        isServerConfigured = settings.ollamaUrl != null,
    )
    val isHeldWithoutModel = chatId == null && state.value.conversation.messages.isNotEmpty()
    if (isHeldWithoutModel) return ModelFallbackRule.serverModel(settings.defaultModelId, current, offer)
    return ModelFallbackRule.model(chatId = chatId, defaultId = settings.defaultModelId, current = current, offer = offer)
}

/**
 * Follows the list of models for as long as the chat lives, so that a model is chosen as soon as one is listed: the
 * server's are not kept waiting for a cloud provider that is slow to answer. A model still listed stays chosen.
 */
suspend fun ChatPresenter.followModels() {
    dependencies.modelStore.models.collect { selectAvailableModel() }
}

/**
 * Looks again which cloud providers' keys can be read, as the app comes back to the front: one the keystore would not
 * give up before may be there now. If anything changed, the providers not yet heard from are asked for their models.
 */
suspend fun ChatPresenter.rereadCloudKeysAction() {
    if (!cloudProviders.rereadKeys()) return
    cloudProviders.refresh(onlyMissing = true)
    selectAvailableModel()
}
