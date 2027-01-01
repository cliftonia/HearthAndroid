package app.hearth.settings

import android.util.Log
import app.hearth.domain.ModelId
import app.hearth.domain.NamedItem
import app.hearth.domain.Persona
import app.hearth.domain.PersonaDraft
import app.hearth.domain.PersonaId
import app.hearth.domain.PersonaStore
import app.hearth.domain.PromptId
import app.hearth.domain.PromptStore
import app.hearth.domain.SavedItemEntry
import app.hearth.domain.SavedItemOutcome
import app.hearth.domain.SavedItemRefusal
import app.hearth.domain.SavedListStore
import app.hearth.domain.SavedPrompt
import app.hearth.domain.ThinkingLevel
import app.hearth.domain.save
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

// The fields of a settings page that keeps a list of named things, the saved prompts or the personas: one set of
// fields that adds to the list, or changes the one that was tapped.

/** What the fields of a list page hold, and what last went wrong with keeping or deleting. */
data class ListEditorState<Id, Extra>(
    val name: String = "",
    val text: String = "",
    /** What the page keeps beside the name and the text: nothing for a prompt, a persona's preferences. */
    val extra: Extra,
    /** The one being changed; `null` while the fields would add a new one. */
    val editingId: Id? = null,
    /** Why what the fields hold was not kept, until something is changed or tried again. */
    val refusal: SavedItemRefusal? = null,
    /** Whether the last deleting could not be written. */
    val hasDeleteFailed: Boolean = false,
) {
    /** Whether both fields hold something, so that there is something to keep. */
    val canSave: Boolean get() = name.isNotBlank() && text.isNotBlank()
}

/**
 * Runs the fields of a list page over the store that keeps the list.
 *
 * @param noExtra What the fields hold beside the name and the text while they are empty.
 * @param text The text of a saved one, and [extra] what it keeps beside it, to put in the fields when it is tapped.
 * @param keep Asks the store to keep what the fields hold.
 */
class SavedListEditor<Id, T : NamedItem<Id>, Extra>(
    private val scope: CoroutineScope,
    private val store: SavedListStore<Id, T>,
    private val noExtra: Extra,
    private val text: (T) -> String,
    private val extra: (T) -> Extra,
    private val keep: suspend (SavedItemEntry<Id>, Extra) -> SavedItemOutcome<T>,
) {
    private val editorState = MutableStateFlow(ListEditorState<Id, Extra>(extra = noExtra))
    val state: StateFlow<ListEditorState<Id, Extra>> = editorState.asStateFlow()

    /** The list itself, newest first. */
    val items: StateFlow<List<T>> = store.items

    /** Changes what the fields hold. What went wrong before is no longer said. */
    fun draftAction(change: (ListEditorState<Id, Extra>) -> ListEditorState<Id, Extra>) =
        editorState.update { change(it).copy(refusal = null, hasDeleteFailed = false) }

    /** Puts a saved one in the fields, to be changed. */
    fun editAction(id: Id) {
        val item = items.value.firstOrNull { it.id == id } ?: return
        editorState.value = ListEditorState(item.name, text(item), extra(item), editingId = id)
    }

    /** Empties the fields, leaving one that was being changed as it was. */
    fun cancelAction() {
        editorState.value = ListEditorState(extra = noExtra)
    }

    /**
     * Keeps what the fields hold, as a new one or as the one being changed, and empties them. What cannot be kept
     * stays in the fields, with the reason beneath them.
     */
    fun saveAction() {
        val draft = editorState.value
        // Undispatched, so that what a store with nothing to wait for answers is shown before this returns.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            when (val outcome = keep(SavedItemEntry(draft.name, draft.text, draft.editingId), draft.extra)) {
                is SavedItemOutcome.Saved -> cancelAction()
                is SavedItemOutcome.Refused -> editorState.update { it.copy(refusal = outcome.reason, hasDeleteFailed = false) }
            }
        }
    }

    /** Deletes a saved one. If it was the one being changed, the fields are emptied. */
    fun deleteAction(id: Id) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                store.delete(id)
                if (editorState.value.editingId == id) cancelAction()
            } catch (failure: IOException) {
                Log.e(SettingsPresenter.TAG, "Deleting from a saved list failed: ${failure.javaClass.simpleName}")
                editorState.update { it.copy(refusal = null, hasDeleteFailed = true) }
            }
        }
    }
}

/** The model and the effort a persona prefers; `null` for no preference. */
data class PersonaPreferences(val modelId: ModelId? = null, val thinkingLevel: ThinkingLevel? = null)

typealias PromptEditor = SavedListEditor<PromptId, SavedPrompt, Unit>
typealias PersonaEditor = SavedListEditor<PersonaId, Persona, PersonaPreferences>

/** The fields of the saved prompts page. */
fun promptEditor(scope: CoroutineScope, store: PromptStore): PromptEditor = SavedListEditor(
    scope,
    store,
    noExtra = Unit,
    text = { it.text },
    extra = { },
    keep = { entry, _ -> store.save(entry.name, entry.text, entry.id) },
)

/** The fields of the personas page. */
fun personaEditor(scope: CoroutineScope, store: PersonaStore): PersonaEditor = SavedListEditor(
    scope,
    store,
    noExtra = PersonaPreferences(),
    text = { it.instructions },
    extra = { PersonaPreferences(it.modelId, it.thinkingLevel) },
    keep = { entry, preferences ->
        store.save(PersonaDraft(entry.name, entry.text, preferences.modelId, preferences.thinkingLevel), entry.id)
    },
)
