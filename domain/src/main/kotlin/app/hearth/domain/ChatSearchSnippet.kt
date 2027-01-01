package app.hearth.domain

import java.text.BreakIterator
import java.text.Normalizer

/**
 * A line of a message to show beneath a chat found by a search: the part of the message from just before the
 * first place that answers the search, with every such place in it, for showing them stronger.
 *
 * The message is shown without Markdown's marks ([MarkdownPlainText]), its words a single space apart. The line
 * begins at most [LEAD] characters before the first match, at the beginning of a word, so that the match shows
 * however narrow the row. It is at most [LENGTH] characters long and ends between words where it can, with
 * [ELLIPSIS] at each end where something was left out.
 *
 * [LEAD] and [LENGTH] count characters as a reader sees them, as they do on iOS, so the line never ends inside an
 * emoji or between a letter and its accent. The places in [emphasis] count UTF-16 units, which is what a `String`
 * here and Compose's `AnnotatedString` go by, and none of them falls inside a character.
 */
data class ChatSearchSnippet(
    /** The line: a part of the message's words. */
    val text: String,
    /** Where the matches stand in [text], in order, each from its first UTF-16 unit to its last. */
    val emphasis: List<IntRange>,
) {
    companion object {
        /** Stands at an end of the line where the message runs on. */
        const val ELLIPSIS = "…"

        /** The most characters of the message in the line, not counting [ELLIPSIS]. */
        internal const val LENGTH = 120

        /** How many characters before the first match the line begins, at most. */
        internal const val LEAD = 12

        /**
         * The line around the first word that begins with one of the words searched for, with every such word marked.
         * [terms] are the words searched for, as [ChatSearchWords.terms] gives them. With none of them in the
         * message, the line is the message's beginning.
         */
        fun matching(message: String, terms: List<String>): ChatSearchSnippet {
            val line = line(message)
            val words = ChatSearchWords.ranges(line)
            val isMatch = { word: IntRange ->
                val folded = ChatSearchWords.folded(line.subSequence(word.first, word.last + 1))
                terms.any { ChatSearchWords.matches(folded, it) }
            }
            val window = window(line, words.firstOrNull(isMatch), words)
            // Only the words in the line are looked at again, however long the message is.
            return snippet(line, window, words.filter { it.overlaps(window) && isMatch(it) })
        }

        /**
         * The line around the first place the message holds the given text, whatever the case or accents, with every
         * such place marked: for a search that goes by what was typed as it stands, not by its words.
         */
        fun containing(message: String, needle: String): ChatSearchSnippet {
            val line = line(message)
            val (folded, places) = TextFolding.foldedWithPlaces(line)
            val wanted = ChatSearchWords.folded(needle)
            // Where a stretch of the text as it is compared stands in the line: from the character its first unit
            // came from to the end of the one its last did, with whatever was written on that.
            val place = { from: Int, to: Int ->
                val end = (to until places.size).firstOrNull { places[it] != places[to - 1] }?.let { places[it] } ?: line.length
                places[from] until end
            }
            val first = folded.indexOf(wanted).takeIf { it >= 0 && wanted.isNotEmpty() }?.let { place(it, it + wanted.length) }
            val window = window(line, first, ChatSearchWords.ranges(line))
            val marks = mutableListOf<IntRange>()
            // The first unit that came from the part of the line shown, or from after it.
            var from = places.indexOfFirst { it >= window.first }
            while (first != null && from >= 0) {
                val found = folded.indexOf(wanted, from)
                val mark = if (found < 0) null else place(found, found + wanted.length)
                if (mark == null || mark.last > window.last) break
                // One letter may be compared as two (`ß` as `ss`), and be found once for each: it is marked once.
                if (mark != marks.lastOrNull()) marks += mark
                from = found + wanted.length
            }
            return snippet(line, window, marks)
        }

        /** The message as one line of words, each letter with its accent written as one, so that it is found as one. */
        private fun line(message: String): String {
            val line = MarkdownPlainText.plain(message).collapsingWhitespace
            return if (Normalizer.isNormalized(line, Normalizer.Form.NFC)) line else Normalizer.normalize(line, Normalizer.Form.NFC)
        }

        /** The given part of a line, and where the given places stand in it. */
        private fun snippet(line: String, window: IntRange, marks: List<IntRange>): ChatSearchSnippet {
            val hasLead = window.first > 0
            // Only a space at the end is dropped: anything dropped from the beginning would move every place after it.
            val piece = line.substring(window.first, window.last + 1).trimEnd(' ')
            val end = window.first + piece.length
            val lead = if (hasLead) ELLIPSIS else ""
            val emphasis = marks.map { mark ->
                val start = mark.first.coerceIn(window.first, end)
                val stop = (mark.last + 1).coerceIn(start, end)
                start - window.first + lead.length until stop - window.first + lead.length
            }
            return ChatSearchSnippet(lead + piece + (if (window.last + 1 < line.length) ELLIPSIS else ""), emphasis)
        }

        /**
         * The part of the line to show: from the beginning of the first word that begins within [LEAD] characters
         * before the match, or from the match itself if no word begins there, for [LENGTH] characters. It ends before
         * a word it would cut through, unless that word holds the match. With no match it is the line's beginning.
         */
        private fun window(line: String, first: IntRange?, words: List<IntRange>): IntRange {
            val characters = BreakIterator.getCharacterInstance().apply { setText(line) }
            var start = 0
            val led = first?.let { characters.moved(from = it.first, by = -LEAD) }
            if (first != null && led != null && led > 0) {
                start = minOf(words.firstOrNull { it.first >= led }?.first ?: first.first, first.first)
            }
            val end = characters.moved(from = start, by = LENGTH)
            if (end == null || end >= line.length) return start until line.length
            val cut = words.firstOrNull { it.first < end && end <= it.last }
            val isKept = cut == null || cut.first <= start || (first != null && cut.overlaps(first))
            return start until if (isKept) end else checkNotNull(cut).first
        }

        /** The place the given number of characters on from one, or back from it; `null` if the text ends before that. */
        private fun BreakIterator.moved(from: Int, by: Int): Int? {
            // A place inside a character counts from that character's beginning.
            var place = if (isBoundary(from)) from else preceding(from)
            repeat(kotlin.math.abs(by)) {
                place = if (by > 0) following(place) else preceding(place)
                if (place == BreakIterator.DONE) return null
            }
            return place
        }

        private fun IntRange.overlaps(other: IntRange): Boolean = first <= other.last && other.first <= last
    }
}
