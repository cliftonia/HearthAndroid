package app.hearth.settings

import android.util.Log
import app.hearth.domain.ChatError
import app.hearth.domain.ChatModel
import app.hearth.domain.Memory
import app.hearth.domain.MemoryStore
import app.hearth.domain.MemoryTidy
import app.hearth.domain.MemoryTidyPlan
import app.hearth.domain.ModelFallbackRule
import app.hearth.domain.ModelStore
import app.hearth.domain.ServerSettings
import app.hearth.domain.SettingsStore
import app.hearth.domain.SideRequestRule
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import app.hearth.shared.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// Tidying the memories: the chosen model proposes a shorter list, the user is shown what would change, and only
// Apply changes anything. One request at a time, and none while memory is switched off.

/** How a tidying ended well. */
enum class MemoryTidyEndKind {
    /** The model proposed nothing that would change the list. */
    NOTHING_TO_TIDY,

    /** The change the user approved was made. */
    DONE,
}

/**
 * How tidying the memories stands. It fails when the model could not be asked, or, with
 * [ErrorKind.MEMORY_TIDY_NOT_SAVED], when the change the user approved could not be written.
 */
typealias MemoryTidyStatus = Outcome<MemoryTidyEndKind, ErrorViewConfiguration>

/**
 * Runs the tidying of the memory page.
 *
 * @param propose Asks a model what it would change; `null` when it proposes nothing. It changes nothing itself.
 * @param isShowing Whether the memory page is showing: a proposal that arrives after it was left is dropped.
 */
class MemoryTidier(
    private val scope: CoroutineScope,
    private val memoryStore: MemoryStore,
    private val settingsStore: SettingsStore,
    private val modelStore: ModelStore,
    private val propose: suspend (List<Memory>, ChatModel, ServerSettings) -> MemoryTidyPlan?,
    private val isShowing: () -> Boolean,
) {
    private val statusState = MutableStateFlow<MemoryTidyStatus>(Outcome.Idle)
    private val planState = MutableStateFlow<MemoryTidyPlan?>(null)

    /** How tidying stands, said beneath the button. */
    val status: StateFlow<MemoryTidyStatus> = statusState.asStateFlow()

    /** What the model proposes, while it waits for the user to approve it. */
    val plan: StateFlow<MemoryTidyPlan?> = planState.asStateFlow()

    /** Whether there are enough memories to be worth tidying, and memory is on. */
    val canTidy: Boolean
        get() = canTidy(settingsStore.settings.value, memoryStore.memories.value.size)

    /**
     * Asks the model chosen in the chat for a tidier list and, if it proposes a change, shows it for approval.
     * Nothing is changed here.
     */
    fun tidyAction() {
        if (!canTidy || statusState.value == Outcome.Checking) return
        val settings = settingsStore.settings.value
        val isServerConfigured = settings.ollamaUrl != null
        val servers = modelStore.serverModels.value
        // The default model, and in its place only one the memories may go to; then the chat server where there is one.
        val offer = ModelFallbackRule.Offer(serverModels = servers, cloudModels = modelStore.cloud.models, isServerConfigured = isServerConfigured)
        val model = ModelFallbackRule.model(chatId = null, defaultId = settings.defaultModelId, offer = offer)
            ?.let { SideRequestRule.model(it, isServerConfigured, servers, settings.defaultModelId) }
        if (model == null) {
            statusState.value = Outcome.Failed(ErrorViewConfiguration.from(ChatError.NoModelSelected))
            return
        }
        statusState.value = Outcome.Checking
        scope.launch {
            statusState.value = try {
                val proposed = propose(memoryStore.memories.value, model, settings)
                if (proposed != null && isShowing()) planState.value = proposed
                if (proposed == null) Outcome.Succeeded(MemoryTidyEndKind.NOTHING_TO_TIDY) else Outcome.Idle
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                Log.e(SettingsPresenter.TAG, "Tidying memories failed: ${failure.javaClass.simpleName}")
                Outcome.Failed(ErrorViewConfiguration.from(failure))
            }
        }
    }

    /**
     * Makes the change the user approved, all of it or none of it: the store works out the list as it will stand and
     * writes it once, so nothing a memory said is ever held nowhere.
     */
    fun applyAction() {
        val approved = planState.value ?: return
        cancelAction()
        // Undispatched, so that a store with nothing to wait for has made the change before this returns.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val isMade = memoryStore.replace(removing = approved.removed, adding = approved.added)
            statusState.value = when {
                isMade -> Outcome.Succeeded(MemoryTidyEndKind.DONE)
                else -> Outcome.Failed(ErrorViewConfiguration(ErrorKind.MEMORY_TIDY_NOT_SAVED))
            }
        }
    }

    /** Closes the review and forgets the proposal, changing nothing. Also called when the sheet is swiped away. */
    fun cancelAction() {
        planState.value = null
    }

    /** Forgets how the last tidying went, as each time the memory page opens. A request on its way is left to finish. */
    fun reset() {
        cancelAction()
        if (statusState.value != Outcome.Checking) statusState.value = Outcome.Idle
    }

    companion object {
        /** Whether this many memories are worth tidying, with memory as the settings have it. */
        fun canTidy(settings: ServerSettings, memoryCount: Int): Boolean = settings.isMemoryEnabled && memoryCount >= MemoryTidy.MINIMUM_COUNT

        /**
         * Whether the Tidy button has its place on the page: while there is something to tidy, and while how the last
         * tidying went is still being said.
         */
        fun isOffered(settings: ServerSettings, memoryCount: Int, status: MemoryTidyStatus): Boolean =
            settings.isMemoryEnabled && (canTidy(settings, memoryCount) || status != Outcome.Idle)
    }
}
