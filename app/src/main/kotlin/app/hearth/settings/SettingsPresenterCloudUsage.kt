package app.hearth.settings

import android.util.Log
import app.hearth.domain.CloudUsage
import app.hearth.domain.CloudUsageFailureKind
import app.hearth.domain.CloudUsageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

// The key that lets the app ask how much of the cloud plan is used. It is typed or pasted by the user, sealed by the
// phone's keystore, and never read back into the page.

/** What is said beneath the key, for the page to put into words. */
sealed interface CloudKeyStatusKind {
    /** Nothing to say: no key is saved, or the service has not been asked with it yet. */
    data object Idle : CloudKeyStatusKind

    data object Checking : CloudKeyStatusKind

    /** The service answered, so the key works. */
    data object Works : CloudKeyStatusKind

    /** The key could not be kept or forgotten on this device. */
    data object SaveFailed : CloudKeyStatusKind

    /** The service was asked with the key and did not answer as hoped. */
    data class Failed(val failure: CloudUsageFailureKind) : CloudKeyStatusKind
}

/** What is said beneath the key: that saving failed, that the service refused the key, or that it works. */
fun cloudKeyStatus(
    hasSaveFailed: Boolean,
    hasKey: Boolean,
    isLoading: Boolean,
    failure: CloudUsageFailureKind?,
    usage: CloudUsage?,
): CloudKeyStatusKind = when {
    hasSaveFailed -> CloudKeyStatusKind.SaveFailed
    !hasKey -> CloudKeyStatusKind.Idle
    isLoading -> CloudKeyStatusKind.Checking
    failure != null -> CloudKeyStatusKind.Failed(failure)
    usage != null -> CloudKeyStatusKind.Works
    else -> CloudKeyStatusKind.Idle
}

internal val SettingsPresenter.cloudUsageStore: CloudUsageStore get() = dependencies.cloudUsageStore

/** A new key being typed. The saved one is never put back in the field. */
val SettingsPresenter.cloudKeyDraft: StateFlow<String> get() = cloudKeyDraftState

/** Whether the key could not be kept or forgotten when that was last tried. */
val SettingsPresenter.hasCloudKeySaveFailed: StateFlow<Boolean> get() = cloudKeySaveFailedState

fun SettingsPresenter.cloudKeyDraftAction(text: String) {
    cloudKeyDraftState.value = text
}

/** Seals the typed key, empties the field, and asks the service with it at once so that a wrong key is told of. */
fun SettingsPresenter.saveCloudKeyAction() {
    val typed = cloudKeyDraftState.value
    if (typed.isBlank()) return
    scope.launch {
        if (keepCloudKey { cloudUsageStore.saveKey(typed) }) cloudUsageStore.refresh(byUser = true)
    }
}

/** Forgets the saved key and what was learned with it. */
fun SettingsPresenter.removeCloudKeyAction() {
    scope.launch { keepCloudKey { cloudUsageStore.removeKey() } }
}

/** Keeps or forgets the key through [change], then empties the field. Returns whether that was done. */
private suspend fun SettingsPresenter.keepCloudKey(change: suspend () -> Unit): Boolean = try {
    change()
    cloudKeyDraftState.value = ""
    cloudKeySaveFailedState.value = false
    true
} catch (failure: CancellationException) {
    throw failure
} catch (failure: Exception) {
    // Never the key itself, nor what the keystore said about it.
    Log.e(SettingsPresenter.TAG, "Keeping the cloud usage key failed: ${failure.javaClass.simpleName}")
    cloudKeySaveFailedState.value = true
    false
}
