package app.hearth.domain

import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A list of things the user saved under a name, newest first: the saved prompts, or the personas. They stay on this
 * device and are never synced.
 *
 * Like every store, it is changed from the main thread only; its state is read anywhere through the flow.
 *
 * The list is one file, written whole, so nothing is added or removed until it has been read: a change made to a
 * list that only looks empty, before the reading or after one that failed, would write over everything saved.
 *
 * @param rules What may be kept.
 * @param now The time changes are stamped with.
 */
class SavedListStore<Id, T : NamedItem<Id>>(
    private val provider: ListDataProvider<T>,
    val rules: SavedItemRules,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val state = MutableStateFlow<List<T>>(emptyList())
    private val writer = ListWriter(state, provider.save)
    val items: StateFlow<List<T>> = state.asStateFlow()

    /** Whether the list shown is the one on disk: it has been read, or erased. */
    private var isLoaded = false

    /** Reads the list from disk, newest first. Until it has been, and after a reading that failed, nothing is kept or removed. */
    suspend fun load() {
        state.value = provider.load().sortedByDescending { it.updatedAt }
        isLoaded = true
    }

    /**
     * Adds one, or changes the one the entry names, puts it at the top of the list and writes the list to disk. One
     * the rules turn down changes nothing; one that cannot be written is undone and refused as not stored, and so is
     * one asked for before the list has been read, when nothing is written at all.
     *
     * @param make Builds what is kept from its identifier (`null` for a new one), its name, its text and the time.
     */
    suspend fun save(entry: SavedItemEntry<Id>, make: (Id?, String, String, Long) -> T): SavedItemOutcome<T> {
        if (!isLoaded) return SavedItemOutcome.Refused(SavedItemRefusal.NOT_STORED)
        val stamp = now()
        return when (val change = rules.saving(entry, state.value) { id, name, text -> make(id, name, text, stamp) }) {
            is SavedItemRules.Change.Refused -> SavedItemOutcome.Refused(change.reason)
            is SavedItemRules.Change.Kept -> try {
                writer.keep(change.items)
                // The rules put what they keep first.
                SavedItemOutcome.Saved(change.items.first())
            } catch (failure: IOException) {
                SavedItemOutcome.Refused(SavedItemRefusal.NOT_STORED)
            }
        }
    }

    /**
     * Removes one from the list and from disk. One not held is no change, and before the list has been read none is
     * held and nothing is written. If that cannot be written it is put back and the failure passed on.
     */
    suspend fun delete(id: Id) {
        if (!isLoaded || state.value.none { it.id == id }) return
        writer.keep(state.value.filter { it.id != id })
    }

    /**
     * Removes every one, as when the user erases everything on the device, whether or not the list was read: what
     * could not be read goes too. If that cannot be written they are put back and the failure passed on.
     */
    suspend fun eraseAll() {
        writer.keep(emptyList())
        isLoaded = true
    }
}
