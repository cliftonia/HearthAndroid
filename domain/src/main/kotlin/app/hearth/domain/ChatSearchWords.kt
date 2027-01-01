package app.hearth.domain

/**
 * Cuts text into the words a search across chats goes by, the same way for what is typed and for what is searched.
 *
 * A word is a run of letters and digits, compared without regard to case, accents or width, so `Cafe` finds
 * `café`. Chinese and Japanese are written without spaces, so there each character is a word of its own.
 *
 * Text is read a whole character at a time, never half of one that takes two UTF-16 units; places in it are counted
 * in those units, as a `String` counts them.
 */
internal object ChatSearchWords {
    /**
     * Chinese and Japanese writing, which runs on without spaces: kana, whole and half width, and the blocks of
     * Chinese characters. The whole-width marks that voice the kana before them (U+3099 to U+309C) are left out, and
     * are no words. The half-width ones (U+FF9E, U+FF9F) are not: they stand in the half-width block, [TextFolding]
     * leaves them after their kana, and each is a word of its own.
     */
    private val unspacedBlocks = listOf(
        0x3040..0x3098, 0x309D..0x30FF, 0x3400..0x4DBF, 0x4E00..0x9FFF, 0xF900..0xFAFF, 0xFF66..0xFF9F, 0x20000..0x2FA1F,
    )

    /** What a character is to a word. */
    private enum class CharacterKind {
        /** A letter or a digit, which begins a word or carries one on. */
        LETTER,

        /** An accent, which carries a word on but begins none. */
        MARK,

        /** A character that is a word by itself. */
        ALONE,

        /** Anything else, which ends a word. */
        OTHER,
    }

    /** The text as it is compared: without case, accents or width, and with each letter written one way. */
    fun folded(text: CharSequence): String = TextFolding.folded(text)

    /** The words of a text as it is compared, in order, repeats included. */
    fun words(text: CharSequence): List<String> {
        val folded = folded(text)
        return ranges(folded).map { folded.substring(it.first, it.last + 1) }
    }

    /**
     * The words a search goes by: those typed, each once and in the order typed, and no more than [limit] of them.
     * A single plain letter or digit is left out when anything else was typed, as the letter a word is begun
     * with, or the `s` after an apostrophe, says nothing. Of the rest the commonest words are left out, unless
     * they are all there is.
     */
    fun terms(query: String, limit: Int): List<String> {
        val typed = words(query).distinct()
        val whole = typed.filterNot { it.length == 1 && it[0].code < 0x80 }
        val telling = whole.filterNot { it in PassageFinder.commonWords }
        return telling.ifEmpty { whole.ifEmpty { typed } }.take(limit)
    }

    /**
     * The runs of two or more characters of Chinese or Japanese in what was typed, as they are compared. Each is
     * a word or a phrase, which a chat must hold whole to be found: its characters apart would be other words.
     */
    fun unspacedRuns(query: String): List<String> {
        val runs = mutableListOf<String>()
        val run = StringBuilder()
        var count = 0
        // A space after the last character ends a run that the text ends with.
        (folded(query) + " ").codePoints().forEach { point ->
            if (kind(point) == CharacterKind.ALONE) {
                run.appendCodePoint(point)
                count += 1
            } else {
                if (count > 1) runs += run.toString()
                run.clear()
                count = 0
            }
        }
        return runs
    }

    /**
     * Whether a word of a text answers a word of the search: it begins with it, so that a search finds a word
     * while it is still being typed. A search word of one character must be the whole word.
     */
    fun matches(word: String, term: String): Boolean = if (isWhole(term)) word == term else word.startsWith(term)

    /** Whether a search word is matched only by itself, as a single character is. */
    fun isWhole(term: String): Boolean = term.codePointCount(0, term.length) == 1

    /**
     * Where the words stand in a text, in order. A word begins at a letter or a digit and runs on through the
     * letters, digits and accents that follow it.
     */
    fun ranges(text: CharSequence): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var start = -1
        var index = 0
        while (index < text.length) {
            val point = Character.codePointAt(text, index)
            val next = index + Character.charCount(point)
            val kind = kind(point)
            if (start >= 0 && kind != CharacterKind.MARK && kind != CharacterKind.LETTER) {
                ranges += start until index
                start = -1
            }
            if (kind == CharacterKind.LETTER) {
                if (start < 0) start = index
            } else if (kind == CharacterKind.ALONE) {
                ranges += index until next
            }
            index = next
        }
        if (start >= 0) ranges += start until text.length
        return ranges
    }

    private fun kind(point: Int): CharacterKind {
        // Plain letters and digits, which most text is made of, are told apart without looking anything up.
        if (point < 0x80) {
            val isLetter = point in 'a'.code..'z'.code || point in '0'.code..'9'.code || point in 'A'.code..'Z'.code
            return if (isLetter) CharacterKind.LETTER else CharacterKind.OTHER
        }
        if (unspacedBlocks.any { point in it }) return CharacterKind.ALONE
        return when (Character.getType(point).toByte()) {
            Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER,
            Character.OTHER_LETTER, Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER,
            -> CharacterKind.LETTER
            Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> CharacterKind.MARK
            else -> CharacterKind.OTHER
        }
    }
}
