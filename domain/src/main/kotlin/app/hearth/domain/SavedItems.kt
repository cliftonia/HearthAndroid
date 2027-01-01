package app.hearth.domain

import java.util.Locale

// What the lists of things the user saves under a name have in common: the saved prompts and the personas. Each is a
// short name on one line that no other in its list has, some text, and not too many of them.

/** Something the user saved under a name, kept in a list of its kind, newest first. */
interface NamedItem<Id> {
    val id: Id

    /** What it is found by: one short line, unlike every other's in its list whatever its case. */
    val name: String

    /** When it was added or last changed; its list is ordered by it. */
    val updatedAt: Long
}

/** What a name must be, for anything saved under one. */
object SavedName {
    /** The most characters a name may hold. */
    const val MAXIMUM_LENGTH = 40

    /** The name on one line, trimmed: a line break within it becomes a space. */
    fun normalised(name: String): String = name.singleLine.trim { Character.isSpaceChar(it) || it == '\t' }

    /** Whether one of the names already held is the given one, whatever its case. */
    fun isTaken(name: String, names: List<String>): Boolean = names.any { it.lowercase(Locale.ROOT) == name.lowercase(Locale.ROOT) }
}

/** Why something saved under a name was not kept. */
enum class SavedItemRefusal {
    /** The name is empty. */
    EMPTY_NAME,

    /** The name is longer than [SavedName.MAXIMUM_LENGTH]. */
    NAME_TOO_LONG,

    /** There is no text to keep under the name. */
    EMPTY_TEXT,

    /** The text is longer than its list allows. */
    TEXT_TOO_LONG,

    /** Another in the list already has the name, whatever its case. */
    DUPLICATE_NAME,

    /** There is no room for another. */
    FULL,

    /** The change could not be written to disk. */
    NOT_STORED,
}

/** What became of asking for something to be kept under a name. */
sealed interface SavedItemOutcome<out T> {
    data class Saved<T>(val item: T) : SavedItemOutcome<T>

    data class Refused(val reason: SavedItemRefusal) : SavedItemOutcome<Nothing>
}

/** What the user wrote to be kept: a name, some text, and the one being changed, if it is a change. */
data class SavedItemEntry<Id>(
    val name: String,
    val text: String,
    /** The one being changed. `null`, or one no longer in the list, adds a new one. */
    val id: Id? = null,
)

/**
 * The rules for what may be kept in a list of named things.
 *
 * @param maximumCount The most kept at once.
 * @param maximumTextLength The most characters the text of one may hold.
 */
class SavedItemRules(val maximumCount: Int, val maximumTextLength: Int) {
    /** A list as it stands once one is added or changed, newest first, or why it cannot be kept. */
    sealed interface Change<out T> {
        /** The list afterwards; what was kept is first. */
        data class Kept<T>(val items: List<T>) : Change<T>

        data class Refused(val reason: SavedItemRefusal) : Change<Nothing>
    }

    /**
     * The items as they stand once one is added or changed, or why it cannot be.
     *
     * @param make Builds what is kept from the identifier it keeps (`null` for a new one, which is then given one),
     *   its name on one line and its text, both trimmed.
     */
    fun <Id, T : NamedItem<Id>> saving(entry: SavedItemEntry<Id>, items: List<T>, make: (Id?, String, String) -> T): Change<T> {
        val name = SavedName.normalised(entry.name)
        val text = entry.text.trim()
        val others = items.filter { it.id != entry.id }
        refusal(name, text, others.map { it.name })?.let { return Change.Refused(it) }
        // Only a new one needs room: one being changed already has its place, and keeps its identifier.
        val isChange = others.size < items.size
        if (!isChange && items.size >= maximumCount) return Change.Refused(SavedItemRefusal.FULL)
        return Change.Kept(listOf(make(entry.id.takeIf { isChange }, name, text)) + others)
    }

    /** Why a name and text cannot be kept beside the others, if they cannot. */
    private fun refusal(name: String, text: String, otherNames: List<String>): SavedItemRefusal? = when {
        name.isEmpty() -> SavedItemRefusal.EMPTY_NAME
        name.length > SavedName.MAXIMUM_LENGTH -> SavedItemRefusal.NAME_TOO_LONG
        text.isEmpty() -> SavedItemRefusal.EMPTY_TEXT
        text.length > maximumTextLength -> SavedItemRefusal.TEXT_TOO_LONG
        SavedName.isTaken(name, otherNames) -> SavedItemRefusal.DUPLICATE_NAME
        else -> null
    }
}
