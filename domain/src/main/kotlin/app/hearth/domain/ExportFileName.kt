package app.hearth.domain

/** The name a shared chat's file is given, made from the chat's title so that it is safe wherever the file ends up. */
object ExportFileName {
    /** The most characters of the title a file name keeps, counted as [clipped] counts them. */
    const val MAXIMUM_LENGTH = 60

    /**
     * The most bytes of the title a file name keeps. A file system allows a name 255. Sixty characters as this
     * platform counts them never come to more, so this only holds the name should the count above ever be raised.
     */
    const val MAXIMUM_BYTES = 200

    /**
     * The title as a file name without its extension: letters, their marks and digits of any script, hyphens and
     * underscores are kept, and everything else (slashes, dots, colons, emoji, marks that turn the direction of
     * text) becomes a space. Runs of spaces are made one, and the name is cut to [MAXIMUM_LENGTH] characters and then
     * to [MAXIMUM_BYTES] bytes.
     *
     * The title is read a code point at a time: a slash joined to a letter before it is one character to a reader,
     * and would be kept with the letter if whole characters were what was asked.
     *
     * A name is not left beginning with a hyphen, which a command reads as an option. One that is a name Windows
     * keeps for a device (`CON`, `NUL`, `COM1`) is given an underscore before it, since a file of that name cannot
     * be opened there.
     *
     * @param fallback The name used when nothing of the title is left, or nothing that is a letter or a digit.
     */
    fun stem(title: String, fallback: String): String {
        val kept = StringBuilder(title.length)
        title.codePoints().forEach { kept.appendCodePoint(if (isKept(it)) it else SPACE.code) }
        var stem = kept.split(SPACE).filter { it.isNotEmpty() }.joinToString(SPACE.toString()).trimStart('-', SPACE).clipped(MAXIMUM_LENGTH)
        while (stem.toByteArray().size > MAXIMUM_BYTES) stem = stem.substring(0, stem.offsetByCodePoints(stem.length, -1))
        stem = stem.trim(SPACE)
        if (stem.codePoints().noneMatch(Character::isLetterOrDigit)) return fallback
        return if (RESERVED.matches(stem)) "_$stem" else stem
    }

    private fun isKept(codePoint: Int): Boolean =
        codePoint == '-'.code || codePoint == '_'.code || Character.getType(codePoint).toByte() in KEPT_KINDS

    private const val SPACE = ' '

    /** The names Windows keeps for its devices, however they are capitalised. */
    private val RESERVED = Regex("(?i)CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")

    /** Letters, the marks that join them, and digits. */
    private val KEPT_KINDS = setOf(
        Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER, Character.OTHER_LETTER,
        Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK,
        Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER,
    )
}
