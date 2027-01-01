package app.hearth.domain

import java.text.Normalizer
import java.util.Locale

/** The rules for what may be remembered: short, few, and never the same thing twice. */
class MemoryLedger {

    /** The memories as they stand after a request, and what became of it. */
    data class Result(val memories: List<Memory>, val outcome: MemoryOutcome)

    /** Applies one change and returns the memories as they then stand, with what became of the request. */
    fun applying(request: MemoryRequest, memories: List<Memory>, isFromUser: Boolean, now: Long): Result = when (request) {
        is MemoryRequest.Save -> saving(request, memories, isFromUser, now)
        is MemoryRequest.Update -> updating(request, memories, isFromUser, now)
        is MemoryRequest.Delete -> deleting(request, memories, isFromUser)
    }

    private fun refused(memories: List<Memory>, reason: MemoryRefusal) = Result(memories, MemoryOutcome.Refused(reason))

    private fun saving(request: MemoryRequest.Save, memories: List<Memory>, isFromUser: Boolean, now: Long): Result {
        val fact = normalised(request.text)
        refusal(fact, memories)?.let { return refused(memories, it) }
        if (memories.size >= MAXIMUM_COUNT) return refused(memories, MemoryRefusal.FULL)
        val memory = Memory(nextId(memories), fact, isFromUser, createdAt = now, updatedAt = now)
        return Result(memories + memory, MemoryOutcome.Saved(memory))
    }

    private fun updating(request: MemoryRequest.Update, memories: List<Memory>, isFromUser: Boolean, now: Long): Result {
        val existing = memories.firstOrNull { it.id == request.id } ?: return refused(memories, MemoryRefusal.NOT_FOUND)
        // A model may not change or forget a memory the user wrote.
        if (!isFromUser && existing.isFromUser) return refused(memories, MemoryRefusal.WRITTEN_BY_USER)
        val fact = normalised(request.text)
        refusal(fact, memories.filter { it.id != request.id })?.let { return refused(memories, it) }
        val memory = existing.copy(text = fact, isFromUser = isFromUser, updatedAt = now)
        return Result(memories.map { if (it.id == request.id) memory else it }, MemoryOutcome.Updated(memory))
    }

    private fun deleting(request: MemoryRequest.Delete, memories: List<Memory>, isFromUser: Boolean): Result {
        val existing = memories.firstOrNull { it.id == request.id } ?: return refused(memories, MemoryRefusal.NOT_FOUND)
        if (!isFromUser && existing.isFromUser) return refused(memories, MemoryRefusal.WRITTEN_BY_USER)
        return Result(memories.filter { it.id != request.id }, MemoryOutcome.Deleted(existing))
    }

    /**
     * The memories as they stand once a tidying is made of them: the ones marked are gone and each note is there,
     * as the user's own. `null` when it cannot be made, and then nothing is to change.
     *
     * A memory that has changed or gone since it was marked is left alone. A note that only rewords a marked memory,
     * in its case or accents, takes that memory's place, as the list will not hold the same thing twice; one that
     * says what an unmarked memory already says is as good as added. An empty note cannot be kept. The list may not
     * end longer than its limit, nor, where other devices have filled it past that, longer than it began.
     */
    fun replacing(removed: List<Memory>, notes: List<String>, memories: List<Memory>, now: Long): List<Memory>? {
        val marked = removed.filter { it in memories }.toMutableList()
        var after = memories
        for (note in notes) {
            val fact = normalised(note)
            if (fact.isEmpty()) return null
            val old = marked.firstOrNull { isSameFact(it.text, fact) }
            if (old != null) {
                marked -= old
                if (after.any { it.id != old.id && isSameFact(it.text, fact) }) continue
                val reworded = old.copy(text = fact, isFromUser = true, updatedAt = now)
                after = after.map { if (it.id == old.id) reworded else it }
            } else if (after.none { isSameFact(it.text, fact) }) {
                after = after + Memory(nextId(after), fact, isFromUser = true, createdAt = now, updatedAt = now)
            }
        }
        after = after.filter { it !in marked }
        return after.takeIf { it.size <= maxOf(memories.size, MAXIMUM_COUNT) }
    }

    /** One line, trimmed and cut to length. */
    private fun normalised(text: String): String = collapsed(text).clipped(MAXIMUM_LENGTH)

    /**
     * Why the fact may not be kept alongside the given memories; `null` when it may. It may not when it is empty, or
     * when it is already remembered, whatever its case or accents.
     */
    private fun refusal(fact: String, memories: List<Memory>): MemoryRefusal? {
        if (fact.isEmpty()) return MemoryRefusal.EMPTY
        return if (memories.any { isSameFact(it.text, fact) }) MemoryRefusal.ALREADY_SAVED else null
    }

    /** Whether two memories say the same thing, whatever their case or accents. */
    internal fun isSameFact(first: String, second: String): Boolean = comparable(first) == comparable(second)

    /** The text with its accents taken off and in lower case, so that "Café" and "cafe" are the same fact. */
    private fun comparable(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(COMBINING_MARKS, "").lowercase(Locale.ROOT)

    /** Handles count upwards and are never reused, so a stale handle cannot point at a newer memory. */
    internal fun nextId(memories: List<Memory>): MemoryId {
        val highest = memories.mapNotNull { it.id.raw.drop(1).toIntOrNull() }.maxOrNull() ?: 0
        return MemoryId("m${highest + 1}")
    }

    companion object {
        /** How many facts may be remembered at once. */
        const val MAXIMUM_COUNT = 50

        /** The most characters one fact may run to. */
        const val MAXIMUM_LENGTH = 200

        /** The text on one line, each run of white space in it a single space, with none at either end. */
        internal fun collapsed(text: String): String = text.split(WHITESPACE).filter { it.isNotEmpty() }.joinToString(" ")

        /** Any run of white space, in any script. Android's regex engine has no `(?U)` flag, so the separators are named. */
        private val WHITESPACE = Regex("[\\s\\p{Z}]+")

        /** The marks Unicode puts on a letter, such as an accent, once the letter is taken apart. */
        private val COMBINING_MARKS = Regex("\\p{M}+")
    }
}
