package app.hearth.domain

import java.util.Locale

// Reading notes about the user out of a model's answer: what it learned from one chat, and its tidier list.

/** One line of a model's answer, read as a note about the user. */
internal object MemoryNoteLine {
    /** The pairs of marks a model may wrap a line in. */
    private val WRAPPERS = listOf("\"" to "\"", "“" to "”", "‘" to "’", "'" to "'", "**" to "**", "*" to "*", "_" to "_")

    /** A list marker (-, *, •, 1. or 1)) with the space that must follow it. */
    private val MARKER = Regex("^([-*•]|\\d+[.)])\\s+")

    /** A bullet (-, * or •) with the space that must follow it. */
    private val BULLET = Regex("^[-*•]\\s+")

    /** The line on one run of single spaces, without a list marker (-, *, •, 1. or 1)) before it. */
    fun unmarked(line: String): String = MemoryLedger.collapsed(line).replaceFirst(MARKER, "")

    /**
     * What follows the bullet (-, * or •) a line of a list begins with; `null` for a line that begins with none,
     * which is how prose, a heading or a code fence is told from a note that was asked for as "- note".
     */
    fun bulleted(line: String): String? = BULLET.find(line)?.let { line.substring(it.range.last + 1) }

    /** The line without the quotes, asterisks or underscores wrapped around the whole of it. */
    fun unwrapped(line: String): String {
        var unwrapped = line
        while (true) {
            val wrapper = WRAPPERS.firstOrNull { (open, close) ->
                unwrapped.length > open.length + close.length && unwrapped.startsWith(open) && unwrapped.endsWith(close)
            } ?: return unwrapped
            unwrapped = unwrapped.substring(wrapper.first.length, unwrapped.length - wrapper.second.length).trim(' ', '\t')
        }
    }
}

/** Reads out of a model's answer the ways of working it learned from one conversation. */
class MemoryLessons {
    private val ledger = MemoryLedger()

    /**
     * The notes in the answer: lines beginning "How to", without list markers or wrapping quotes, each within a
     * memory's length. One that says what another does, or what is already remembered, is left out, whatever its
     * case; so is every other line, the word NONE among them. Never more than three.
     */
    fun notes(answer: String, existing: List<Memory>): List<String> {
        val notes = mutableListOf<String>()
        for (line in answer.split(TextPatterns.NEWLINES)) {
            val note = MemoryNoteLine.unwrapped(MemoryNoteLine.unmarked(line))
            val isNote = note.length > OPENING.length && note.length <= MemoryLedger.MAXIMUM_LENGTH &&
                note.take(OPENING.length).lowercase(Locale.ROOT) == OPENING.lowercase(Locale.ROOT)
            if (isNote && (existing.map { it.text } + notes).none { ledger.isSameFact(it, note) }) notes += note
        }
        return notes.take(MAXIMUM_COUNT)
    }

    companion object {
        /** How many notes are asked for, and the most that are kept. */
        const val MAXIMUM_COUNT = 3

        /** What every note begins with. */
        internal const val OPENING = "How to "
    }
}

/** What tidying the list of memories would change, for the user to approve before anything does. */
data class MemoryTidyPlan(
    /** The memories that would go: merged into another, or dropped because a later one contradicts them. */
    val removed: List<Memory>,
    /** The notes that would be added, each new or a rewording of what goes, in the order proposed. */
    val added: List<String>,
    /** How many memories stay exactly as they are. */
    val unchangedCount: Int,
)

/** Reads a tidier list of memories out of a model's answer, and works out what it would change. */
class MemoryTidy {
    private val ledger = MemoryLedger()

    /**
     * The notes in the answer: the lines that begin with a bullet, as the request asks ("- note"), without the bullet
     * or wrapping quotes, and any line that is one of the present memories word for word, which is kept exactly so.
     * Every other line is left out, so an answer in prose (a refusal, an introduction, a heading, a code fence) holds
     * no notes at all and is refused as an empty list is. So is a note that ends in a colon or repeats an earlier
     * one, whatever its case.
     *
     * `null` when any note is longer than a memory may be: the list is then not what was asked for, and cutting or
     * dropping the note would lose what it said.
     */
    fun notes(answer: String, current: List<Memory>): List<String>? {
        val kept = current.map { it.text }.toSet()
        val notes = mutableListOf<String>()
        for (line in answer.split(TextPatterns.NEWLINES)) {
            val whole = MemoryLedger.collapsed(line)
            val listed = MemoryNoteLine.bulleted(whole)
            val note = listOfNotNull(whole, listed).firstOrNull { it in kept } ?: listed?.let(MemoryNoteLine::unwrapped) ?: continue
            if (note.length > MemoryLedger.MAXIMUM_LENGTH) return null
            val isWanted = note.isNotEmpty() && !note.endsWith(":") && notes.none { ledger.isSameFact(it, note) }
            if (isWanted) notes += note
        }
        return notes
    }

    /**
     * What replacing the present memories with the proposed notes would change.
     *
     * `null` when the proposal is refused: it is empty, it has more notes than there are now, or it is the present
     * list in whatever order.
     */
    fun plan(proposed: List<String>, current: List<Memory>): MemoryTidyPlan? {
        if (proposed.isEmpty() || proposed.size > current.size) return null
        val proposedTexts = proposed.toSet()
        val currentTexts = current.map { it.text }.toSet()
        val removed = current.filter { it.text !in proposedTexts }
        val added = proposed.filter { it !in currentTexts }
        if (removed.isEmpty() && added.isEmpty()) return null
        return MemoryTidyPlan(removed, added, unchangedCount = current.size - removed.size)
    }

    companion object {
        /** The fewest memories worth tidying. */
        const val MINIMUM_COUNT = 8
    }
}
