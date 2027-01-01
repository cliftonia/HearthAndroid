package app.hearth.domain

import kotlin.math.max

/**
 * Finds the passages of long texts that bear on a question, so that files too long to give a model whole are
 * given as the parts worth reading rather than as their first pages.
 *
 * Each text is cut into passages of a few paragraphs, and every passage is scored by the words it shares with the
 * question: a word counts for more the rarer it is among the passages, and a passage that says it often for more
 * than one that says it once, with long passages given no advantage for their length (the scoring known as BM25,
 * which is [WordRanking]).
 * It matches words, not meanings, so a question must use some of the words the text does; in return it needs no
 * model, no server and nothing stored, and gives the same answer on every device.
 */
class PassageFinder(
    /** The most characters in a passage. */
    private val passageLength: Int = PASSAGE_LENGTH,
) {
    /**
     * One excerpt for each text, in the same order: its passages that best match the question, as many as the
     * allowance holds, in the order they stand in the text, with [GAP] wherever something was left out. A text
     * none of whose passages was chosen has an empty excerpt.
     *
     * `null` when there is nothing to choose by: the texts fit the allowance whole, the question has no words to
     * search for, or none of its words is in any text.
     */
    fun excerpts(texts: List<String>, question: String, allowance: Int): List<String>? {
        if (texts.sumOf { it.length } <= allowance) return null
        val wanted = terms(question).toSet()
        val passages = texts.map { passages(it) }
        val chosen = choose(passages, wanted, allowance)
        if (chosen.isEmpty()) return null
        return passages.mapIndexed { text, parts ->
            excerpt(parts, chosen.filter { it.text == text }.map { it.passage }.sorted())
        }
    }

    // Cutting

    /**
     * The text cut into passages, which joined give the text back. A passage ends at the end of a line wherever
     * it can; only a line longer than a passage is cut through, and never between the two halves of a character.
     */
    internal fun passages(text: String): List<String> {
        val passages = mutableListOf<String>()
        val current = StringBuilder()
        // Each line but the first carries the line break before it, so that nothing of the text is lost. A line is
        // gone through by its places in the text, never copied, so that one very long line is cut as fast as many.
        var start = 0
        var isFirstLine = true
        while (start <= text.length) {
            val end = lineEnd(text, if (isFirstLine) start else start + 1)
            isFirstLine = false
            var place = start
            while (place < end) {
                val room = passageLength - current.length
                if (end - place <= room) {
                    current.append(text, place, end)
                    place = end
                } else if (current.isNotEmpty()) {
                    passages += current.toString()
                    current.clear()
                } else {
                    val cut = cutEnd(text, place, end)
                    passages += text.substring(place, cut)
                    place = cut
                }
            }
            if (end >= text.length) break
            start = end
        }
        if (current.isNotEmpty()) passages += current.toString()
        return passages
    }

    /**
     * Where a line ends, looked for from [from] on, which is past the line break the line itself begins with: before
     * the next line break that does not follow a carriage return (such a break is left inside its line, as it is on
     * iOS, where the two are read as one character), or at the end of the text.
     */
    private fun lineEnd(text: String, from: Int): Int {
        var place = from
        while (place < text.length) {
            if (text[place] == '\n' && (place == 0 || text[place - 1] != '\r')) return place
            place += 1
        }
        return text.length
    }

    /**
     * Where a passage cut from a line too long for one ends: a passage's length on from [place], or one short of
     * that where the cut would fall between the two halves of a character. A passage too short to hold a character
     * of two halves takes it all the same, so that the cutting ends.
     */
    private fun cutEnd(text: String, place: Int, end: Int): Int {
        val limit = place + passageLength
        val cut = if (limit > place && text[limit - 1].isHighSurrogate() && text[limit].isLowSurrogate()) limit - 1 else limit
        return if (cut > place) cut else minOf(place + 2, end)
    }

    /**
     * The words of a text to search by: in lower case, without the commonest words, and without a plural's
     * ending, so that `beds` finds `bed`.
     */
    internal fun terms(text: String): List<String> {
        val words = mutableListOf<String>()
        val word = StringBuilder()
        for (character in text.lowercase() + " ") {
            if (character.isLetterOrDigit()) {
                word.append(character)
            } else if (word.isNotEmpty()) {
                words += word.toString()
                word.clear()
            }
        }
        return words
            .filter { it.length > 1 && it !in commonWords }
            .map { if (it.length > 3 && it.endsWith("s") && !it.endsWith("ss")) it.dropLast(1) else it }
    }

    // Choosing

    private data class Place(val text: Int, val passage: Int)

    /** What one passage holds: how many words in all, and how often each word of the question. */
    private class Count(val place: Place, val length: Int, val found: Map<String, Int>)

    private class Scored(val place: Place, val score: Double)

    /**
     * The best-matching passages that fit the allowance together, best first. A passage too long for the room
     * left is passed over for a shorter one that fits.
     */
    private fun choose(passages: List<List<String>>, wanted: Set<String>, allowance: Int): List<Place> {
        val scored = scores(passages, wanted)
            .filter { it.score > 0 }
            // Equal scores are settled by place, so that every device chooses alike.
            .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.place.text }.thenBy { it.place.passage })
        val chosen = mutableListOf<Place>()
        var room = allowance
        for (candidate in scored) {
            val length = passages[candidate.place.text][candidate.place.passage].length
            if (length <= room) {
                chosen += candidate.place
                room -= length
            }
        }
        return chosen
    }

    private fun scores(passages: List<List<String>>, wanted: Set<String>): List<Scored> {
        val counts = mutableListOf<Count>()
        val holders = mutableMapOf<String, Int>()
        passages.forEachIndexed { text, parts ->
            parts.forEachIndexed { index, part ->
                val words = terms(part)
                val found = words.filter { it in wanted }.groupingBy { it }.eachCount()
                found.keys.forEach { holders[it] = (holders[it] ?: 0) + 1 }
                counts += Count(Place(text, index), words.size, found)
            }
        }
        val total = counts.size.toDouble()
        val averageLength = max(counts.sumOf { it.length }.toDouble() / max(total, 1.0), 1.0)
        return counts.map { entry ->
            // Summed in the order of the words, so that the sum is the same wherever it is worked out.
            val score = entry.found.keys.sorted().fold(0.0) { sum, word ->
                val rarity = WordRanking.rarity(holders[word] ?: 0, counts.size)
                sum + WordRanking.score(entry.found[word] ?: 0, entry.length, averageLength, rarity)
            }
            Scored(entry.place, score)
        }
    }

    // Putting together

    /**
     * The kept passages of one text in order: neighbours run on as they did in the text, and [GAP] stands on a
     * line of its own wherever passages between, before or after them were left out.
     */
    private fun excerpt(passages: List<String>, kept: List<Int>): String {
        val first = kept.firstOrNull() ?: return ""
        val last = kept.last()
        val runs = mutableListOf<String>()
        val run = StringBuilder()
        kept.forEachIndexed { position, index ->
            if (position > 0 && index != kept[position - 1] + 1) {
                runs += run.toString()
                run.clear()
            }
            run.append(passages[index])
        }
        runs += run.toString()
        val body = runs.joinToString("\n$GAP\n") { it.trim() }
        return (if (first > 0) "$GAP\n" else "") + body + (if (last < passages.size - 1) "\n$GAP" else "")
    }

    companion object {
        /** Stands where text was left out of an excerpt. */
        const val GAP = "[…]"

        /** The most characters in a passage, unless a finder is made with another length. */
        const val PASSAGE_LENGTH = 1200

        /** Words too common to tell one passage from another. */
        internal val commonWords = setOf(
            "a", "about", "an", "and", "are", "as", "at", "be", "but", "by", "can", "do", "does", "for", "from", "had", "has", "have",
            "how", "i", "if", "in", "is", "it", "its", "me", "my", "no", "not", "of", "on", "or", "our", "so", "than", "that", "the",
            "their", "them", "then", "there", "these", "they", "this", "to", "was", "we", "were", "what", "when", "where", "which",
            "who", "why", "will", "with", "would", "you", "your",
        )
    }
}
