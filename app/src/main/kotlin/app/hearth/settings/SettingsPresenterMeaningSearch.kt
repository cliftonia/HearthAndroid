package app.hearth.settings

import app.hearth.domain.MeaningIndexProgress
import app.hearth.domain.ServerSettings
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

// Searching the chats by what they mean: the switch, the embedding model it is made with, how much of the chats
// has been read, and clearing what was read.

/** Why there is no model to choose, said in place of the choice: the server has none, or did not answer. */
enum class EmbeddingModelsNote { NO_MODELS, NO_ANSWER }

/** What the search by meaning page shows beside its switch, worked out from plain values so that it can be tested without drawing it. */
data class MeaningSearchPageState(
    /** The embedding models to choose from: those the chat server has, and before them the one chosen, if the server no longer lists it. */
    val models: List<String>,
    /** Whether the switch can be thrown: it can always be switched off, and on only with a model to read with. */
    val canSwitch: Boolean,
    /**
     * Whether the choice of model shows: only while searching by meaning is on and a model is chosen, as it is from
     * the moment it is switched on. Switched off with none chosen, a menu would have nothing to show.
     */
    val showsModelMenu: Boolean,
    /** What is said in place of the choice while there is no model to choose; `null` while there is one. */
    val note: EmbeddingModelsNote?,
)

/**
 * The page as it stands for these settings and what the chat server listed.
 *
 * @param listed The embedding models the server has; `null` until it has answered, and when it last did not.
 */
fun meaningSearchPageState(settings: ServerSettings, listed: List<String>?): MeaningSearchPageState {
    val chosen = settings.embeddingModel
    val known = listed.orEmpty()
    val models = if (chosen.isEmpty() || chosen in known) known else listOf(chosen) + known
    return MeaningSearchPageState(
        models = models,
        canSwitch = settings.isMeaningSearchEnabled || models.isNotEmpty(),
        showsModelMenu = models.isNotEmpty() && settings.isMeaningSearchEnabled && chosen.isNotEmpty(),
        note = when {
            models.isNotEmpty() -> null
            listed == null -> EmbeddingModelsNote.NO_ANSWER
            else -> EmbeddingModelsNote.NO_MODELS
        },
    )
}

/** The embedding models the chat server has; `null` until it has answered, and when it last did not. */
val SettingsPresenter.embeddingModels: StateFlow<List<String>?> get() = dependencies.meaningSearch.models

/** How much of the chats has been read for searching by meaning; `null` until a reading has begun, and once the index is cleared. */
val SettingsPresenter.meaningIndexProgress: StateFlow<MeaningIndexProgress?> get() = dependencies.meaningSearch.progress

/** Opens the search by meaning page. */
fun SettingsPresenter.meaningSearchAction() {
    pageState.value = SettingsPageKind.MEANING_SEARCH
}

/** Asks the chat server which embedding models it has, as the page opens and when the server's address changes. */
fun SettingsPresenter.loadEmbeddingModelsAction() {
    scope.launch { dependencies.meaningSearch.loadModels() }
}

/**
 * The switch was thrown. Switched on with no model chosen, the first the server has is taken. The choice is kept at
 * once; switched off, the index is deleted, and otherwise the chats are read.
 */
fun SettingsPresenter.meaningSearchSwitchAction(isOn: Boolean) {
    val current = settings.value
    val model = current.embeddingModel.ifEmpty { if (isOn) meaningSearchPageState(current, embeddingModels.value).models.firstOrNull().orEmpty() else "" }
    updateAction { it.copy(isMeaningSearchEnabled = isOn, embeddingModel = model) }
    scope.launch { dependencies.meaningSearch.settingsChanged() }
}

/** Another embedding model was chosen: it is kept at once, what the last one read is thrown away, and the chats are read again. */
fun SettingsPresenter.embeddingModelAction(model: String) {
    if (model == settings.value.embeddingModel) return
    updateAction { it.copy(embeddingModel = model) }
    scope.launch { dependencies.meaningSearch.settingsChanged() }
}

/** Deletes the index. While searching by meaning is on, it is made again in the background. */
fun SettingsPresenter.clearMeaningIndexAction() {
    scope.launch { dependencies.meaningSearch.clear() }
}

/**
 * Acts on the chat server's address as it now stands, once it is no longer being typed: the servers page was left,
 * or the app went out of sight with the page open. What was read for searching by meaning was read by the other
 * server's model, which may be another under the same name: it is deleted, and read again by this one while the
 * search is on. Nothing happens while the address leads where it did.
 */
fun SettingsPresenter.chatServerEditedAction() {
    if (pageState.value != SettingsPageKind.SERVERS) return
    val before = serversActedOn ?: return
    val address = settings.value.ollamaUrl.orEmpty()
    if (address == before) return
    serversActedOn = address
    scope.launch {
        dependencies.meaningSearch.clear()
        dependencies.meaningSearch.loadModels()
    }
}
