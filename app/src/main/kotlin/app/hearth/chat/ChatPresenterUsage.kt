package app.hearth.chat

import app.hearth.domain.ChatModel
import app.hearth.domain.CloudUsageStore
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// How much of the cloud plan is used, shown in the chat's bar while a cloud model is chosen and a key for asking is
// saved on this device.

internal val ChatPresenter.cloudUsageStore: CloudUsageStore get() = dependencies.cloudUsageStore

/** Whether the ring is shown: only a cloud model draws on the plan, and only a key lets the plan be asked about. */
fun showsCloudUsage(selectedModel: ChatModel?, hasKey: Boolean): Boolean = selectedModel?.isCloud == true && hasKey

/** Whether the ring is shown at this moment. */
val ChatPresenter.showsCloudUsage: Boolean get() = showsCloudUsage(state.value.selectedModel, cloudUsageStore.hasKey.value)

/** Opens the usage sheet and asks the service afresh, if it was not asked just now. */
fun ChatPresenter.usageAction() {
    state.update { it.copy(isUsagePresented = true) }
    scope.launch { refreshUsageAction() }
}

/** Puts the usage sheet away. */
fun ChatPresenter.dismissUsageAction() = state.update { it.copy(isUsagePresented = false) }

/**
 * Asks the service how much is used. Nothing is asked while the ring is not shown.
 *
 * @param byUser Whether the user asked for it themselves, as with the sheet's refresh button, which may be done sooner
 *   after the last asking.
 */
suspend fun ChatPresenter.refreshUsageAction(byUser: Boolean = false) {
    if (!showsCloudUsage) return
    cloudUsageStore.refresh(byUser)
}
