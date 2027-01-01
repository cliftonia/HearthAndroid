package app.hearth.domain

import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Shows and writes a list that is kept whole, for the stores of memories, saved prompts and personas.
 *
 * The list is shown before the write is waited for, so that a change made meanwhile is made to it, not lost, and is
 * put back as it was if it cannot be written, unless it has been changed again since: the later change was made to
 * this one and writes the whole list itself, so it is not thrown away with it. Two changes can be under way at once, as when sync brings a memory in
 * while another is saved here; each writes the whole list, and the file store lands them in the order they were asked
 * for, so the last list is the one left on disk.
 */
internal class ListWriter<T>(private val state: MutableStateFlow<List<T>>, private val save: suspend (List<T>) -> Unit) {
    /** Takes the list as it now is and writes it, undoing the change and passing the failure on if it cannot be written. */
    suspend fun keep(after: List<T>) {
        val before = state.value
        state.value = after
        try {
            save(after)
        } catch (failure: IOException) {
            // Only this write's own list is undone. One set since holds a later change too, which is not this write's to undo.
            if (state.value === after) state.value = before
            throw failure
        }
    }
}
