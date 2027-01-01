package app.hearth.domain

/**
 * Patterns that more than one piece of text work needs. Each is written so that Android's own regex engine (ICU)
 * reads it exactly as Java's does: no Java-only flags such as `(?U)`, which ICU refuses.
 */
object TextPatterns {
    /** One or more line breaks of any kind, the Unicode ones among them. */
    val NEWLINES = Regex("[\\n\\r\\u000B\\u000C\\u0085\\u2028\\u2029]+")

    /** A bullet or a number that begins a line of a list, with the space after it. */
    val LIST_MARKER = Regex("^([-*•]|\\d+[.)])\\s*")

    /** A run of white space. */
    val WHITESPACE = Regex("\\s+")
}

/** The text on one line: each line break, and any run of them, becomes a single space. */
val String.singleLine: String get() = split(TextPatterns.NEWLINES).filter { it.isNotEmpty() }.joinToString(" ")

/** The first line that holds anything; empty for a text with none. */
val String.firstLine: String get() = split(TextPatterns.NEWLINES).firstOrNull { it.isNotEmpty() }.orEmpty()

/**
 * The text with every run of white space, line breaks and spaces that do not break among them, made a single space,
 * and none left at either end.
 */
val String.collapsingWhitespace: String
    get() {
        val collapsed = StringBuilder(length)
        var isAfterWord = false
        for (character in this) {
            if (character.isWhitespace() || character == '\u0085') {
                isAfterWord = collapsed.isNotEmpty()
            } else {
                if (isAfterWord) collapsed.append(' ')
                isAfterWord = false
                collapsed.append(character)
            }
        }
        return collapsed.toString()
    }
