package app.hearth.settings

import android.util.Log
import app.hearth.domain.ChatError
import app.hearth.domain.CloudFailureKind
import app.hearth.domain.CloudProviderError
import app.hearth.domain.CloudProviderKind
import app.hearth.domain.CloudProviderStatus
import app.hearth.domain.CloudProviderStore
import app.hearth.shared.ErrorViewConfiguration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

// The cloud providers the user reaches with keys of their own. A key is typed or pasted, sealed by the phone's
// keystore, and never read back into the page: once saved, only its last characters are shown.

/** How one provider stands, for its row to put into words. */
sealed interface CloudProviderRowStatus {
    data object NoKey : CloudProviderRowStatus

    /** The custom provider has no address yet. */
    data object NotSetUp : CloudProviderRowStatus

    /** A key is saved and the keystore would not give it up. */
    data object KeyUnreadable : CloudProviderRowStatus

    data object KeyRejected : CloudProviderRowStatus

    data object Unreachable : CloudProviderRowStatus

    /** A key is saved; [hint] is its last characters, empty for a key too short to show any of. */
    data class KeySaved(val hint: String) : CloudProviderRowStatus

    /** The custom provider is set up with an address and no key. */
    data object Keyless : CloudProviderRowStatus
}

/** How the last save, removal or test on a provider's page went, for the page to put into words. */
sealed interface CloudProviderCheck {
    data object Idle : CloudProviderCheck

    data object Checking : CloudProviderCheck

    /** The provider listed this many models. */
    data class Works(val modelCount: Int) : CloudProviderCheck

    /** The provider could not be used. */
    data class Failed(val error: ErrorViewConfiguration) : CloudProviderCheck

    /** What was typed was refused, and nothing was kept. */
    data class Refused(val kind: CloudProviderError.Kind) : CloudProviderCheck

    /** The change could not be kept on this device. */
    data object NotKept : CloudProviderCheck
}

/**
 * What only a provider's page knows: which provider it is for, what is being typed on it, and how the last save or
 * test went. The key being typed lives here alone, while the page is open: it is never written to saved state, and it
 * is emptied as the page opens and as it is left.
 */
class CloudProviderForm {
    /** The provider whose page is open, or was last. */
    val kind = MutableStateFlow(CloudProviderKind.OPENAI)
    val keyDraft = MutableStateFlow("")

    /** Whether a new key is being typed over a saved one. */
    val isReplacing = MutableStateFlow(false)
    val check = MutableStateFlow<CloudProviderCheck>(CloudProviderCheck.Idle)
    val customName = MutableStateFlow("")
    val customAddress = MutableStateFlow("")

    /** Counts the openings and leavings of the page, so that what a test finds is not said on a page opened since. */
    internal var visit = 0

    /** The save, removal or test under way, so that a second is not begun beside it. */
    internal var job: Job? = null

    /** The visit [job] was begun on: one left behind on a page since closed does not hold up the page now open. */
    internal var jobVisit = 0
}

/** How a provider stands: a key that cannot be read is said before anything else, and is never "No key". */
fun cloudProviderRowStatus(status: CloudProviderStatus, isSetUp: Boolean, isCustom: Boolean): CloudProviderRowStatus {
    val hint = status.keyHint
    return when {
        status.failure == ChatError.Cloud(CloudFailureKind.KEY_UNREADABLE) -> CloudProviderRowStatus.KeyUnreadable
        !isSetUp -> if (isCustom) CloudProviderRowStatus.NotSetUp else CloudProviderRowStatus.NoKey
        status.failure == ChatError.Cloud(CloudFailureKind.KEY_REJECTED) -> CloudProviderRowStatus.KeyRejected
        status.failure != null -> CloudProviderRowStatus.Unreachable
        hint != null -> CloudProviderRowStatus.KeySaved(hint)
        else -> CloudProviderRowStatus.Keyless
    }
}

val SettingsPresenter.cloudProviderStore: CloudProviderStore get() = dependencies.modelStore.cloud

/** Opens the page of the cloud providers, and asks each that is set up for its models afresh. */
fun SettingsPresenter.cloudProvidersAction() {
    pageState.value = SettingsPageKind.CLOUD_PROVIDERS
    scope.launch { cloudProviderStore.refresh() }
}

/** Opens one provider's page, empty: the key is never read into it, and one half typed earlier is not kept. */
fun SettingsPresenter.cloudProviderAction(kind: CloudProviderKind) {
    clearCloudProviderForm()
    val form = cloudProviderForm
    form.kind.value = kind
    if (kind == CloudProviderKind.CUSTOM) {
        form.customName.value = cloudProviderStore.custom.value?.name.orEmpty()
        form.customAddress.value = cloudProviderStore.custom.value?.address.orEmpty()
    }
    pageState.value = SettingsPageKind.CLOUD_PROVIDER
}

/** Empties what was typed on a provider's page, as it opens and as it is left: a key half typed does not outlive its page. */
internal fun SettingsPresenter.clearCloudProviderForm() {
    val form = cloudProviderForm
    form.visit += 1
    form.keyDraft.value = ""
    form.isReplacing.value = false
    form.check.value = CloudProviderCheck.Idle
    form.customName.value = ""
    form.customAddress.value = ""
}

fun SettingsPresenter.cloudProviderKeyDraftAction(text: String) {
    cloudProviderForm.keyDraft.value = text
}

fun SettingsPresenter.customProviderNameAction(text: String) {
    cloudProviderForm.customName.value = text
}

fun SettingsPresenter.customProviderAddressAction(text: String) {
    cloudProviderForm.customAddress.value = text
}

/** Shows the field for a new key over the saved one, or with `false` puts it away and empties it. */
fun SettingsPresenter.replaceCloudProviderKeyAction(isReplacing: Boolean = true) {
    cloudProviderForm.isReplacing.value = isReplacing
    if (!isReplacing) cloudProviderForm.keyDraft.value = ""
}

/**
 * Keeps what was typed on the provider's page: the key sealed by the keystore, and for the custom provider its name
 * and address, with a key only if one was typed. Nothing is kept if any of it is refused. The provider is then asked
 * for its models at once, so that a wrong key or address is told of.
 */
fun SettingsPresenter.saveCloudProviderAction() {
    val form = cloudProviderForm
    val kind = form.kind.value
    val typedKey = form.keyDraft.value
    val name = form.customName.value
    val address = form.customAddress.value
    val canSave = if (kind == CloudProviderKind.CUSTOM) address.isNotEmpty() else typedKey.isNotEmpty()
    if (!canSave) return
    runCloudProviderJob { visit ->
        val isChanged = changeCloudProvider(visit) {
            if (kind == CloudProviderKind.CUSTOM) {
                cloudProviderStore.saveCustom(name, address, key = typedKey.takeIf { it.isNotBlank() })
            } else {
                cloudProviderStore.saveKey(typedKey, kind)
            }
        }
        if (isChanged) testCloudProvider(kind, visit)
    }
}

/** Forgets the provider's key, and with it the models it listed. */
fun SettingsPresenter.removeCloudProviderKeyAction() {
    val kind = cloudProviderForm.kind.value
    runCloudProviderJob { visit -> changeCloudProvider(visit) { cloudProviderStore.removeKey(kind) } }
}

/** Forgets the custom provider altogether: its name, its address and its key. */
fun SettingsPresenter.removeCustomProviderAction() {
    runCloudProviderJob { visit ->
        if (changeCloudProvider(visit) { cloudProviderStore.removeCustom() } && visit == cloudProviderForm.visit) {
            cloudProviderForm.customName.value = ""
            cloudProviderForm.customAddress.value = ""
        }
    }
}

/** Asks the provider for its models and says how that went. */
fun SettingsPresenter.testCloudProviderAction() {
    val kind = cloudProviderForm.kind.value
    if (!cloudProviderStore.isSetUp(kind)) return
    runCloudProviderJob { visit -> testCloudProvider(kind, visit) }
}

/** Runs one save, removal or test at a time; one asked for while another is under way is not begun. */
private fun SettingsPresenter.runCloudProviderJob(work: suspend (visit: Int) -> Unit) {
    val form = cloudProviderForm
    val visit = form.visit
    if (form.job?.isActive == true && form.jobVisit == visit) return
    form.jobVisit = visit
    // Undispatched, so that the page says it is checking before this returns.
    form.job = scope.launch(start = CoroutineStart.UNDISPATCHED) { work(visit) }
}

private suspend fun SettingsPresenter.testCloudProvider(kind: CloudProviderKind, visit: Int) {
    val form = cloudProviderForm
    if (visit == form.visit) form.check.value = CloudProviderCheck.Checking
    cloudProviderStore.refresh(kind)
    // The page may have been left, or another provider's opened, while the provider was thinking.
    if (visit != form.visit) return
    val status = cloudProviderStore.status(kind)
    form.check.value = status.failure?.let { CloudProviderCheck.Failed(ErrorViewConfiguration.from(it)) } ?: CloudProviderCheck.Works(status.models.size)
}

/**
 * Makes a change to what is kept for a provider, then empties the key's field. A change that cannot be made is said
 * beneath the page's buttons. Returns whether it was made.
 */
private suspend fun SettingsPresenter.changeCloudProvider(visit: Int, change: suspend () -> Unit): Boolean {
    val form = cloudProviderForm
    val outcome = try {
        change()
        null
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: CloudProviderError) {
        CloudProviderCheck.Refused(failure.kind)
    } catch (failure: Exception) {
        // Never the key itself, nor what the keystore said about it.
        Log.e(SettingsPresenter.TAG, "Changing a cloud provider failed: ${failure.javaClass.simpleName}")
        CloudProviderCheck.NotKept
    }
    if (visit != form.visit) return outcome == null
    if (outcome == null) {
        form.keyDraft.value = ""
        form.isReplacing.value = false
    }
    form.check.value = outcome ?: CloudProviderCheck.Idle
    return outcome == null
}
