package app.hearth.domain

/** One run of text within a line, with the styling Markdown gave it. */
data class InlineSpan(
    val text: String,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isCode: Boolean = false,
    /** Whether the run is struck through. Only a page shared outside the app is read for it. */
    val isStruck: Boolean = false,
    /** Where the run leads when tapped. Only ever a web address. */
    val link: String? = null,
)

/**
 * Reads the styling inside a line of Markdown: bold, italic, code and links. Maths is made readable first.
 *
 * @param isForPage Whether the line is read for a page shared outside the app. Such a page also strikes text
 * through, and leaves a picture as the words that describe it, with no link to where it is kept. The chat reads
 * neither, and shows both as they were written.
 */
class InlineMarkdownTransformer(private val isForPage: Boolean = false) {

    /** The runs of the line in order, each with the styling that applies to it. */
    fun spans(text: String): List<InlineSpan> {
        val spans = mutableListOf<InlineSpan>()
        parse(MathTransformer().readableInline(text), InlineSpan(""), spans, depth = 0)
        return spans
    }

    /** Adds the runs of the text, styled as given, reading styling nested inside styling down to a fixed depth. */
    private fun parse(text: String, style: InlineSpan, into: MutableList<InlineSpan>, depth: Int) {
        var position = 0
        while (position < text.length) {
            val match = if (depth < MAXIMUM_DEPTH) (if (isForPage) PAGE_TOKEN else TOKEN).find(text, position) else null
            if (match == null) {
                into += style.copy(text = text.substring(position))
                return
            }
            if (match.range.first > position) into += style.copy(text = text.substring(position, match.range.first))
            val groups = match.groups
            when {
                groups[1] != null -> into += style.copy(text = groups[1]!!.value, isCode = true)
                groups[2] != null -> {
                    // A link that is not a web address is shown as its text and leads nowhere.
                    val address = groups[3]!!.value.trim()
                    parse(groups[2]!!.value, style.copy(link = address.takeIf(SearchSource::isWebLink) ?: style.link), into, depth + 1)
                }
                groups[4] != null -> parse(groups[4]!!.value, style.copy(isBold = true), into, depth + 1)
                groups[5] != null -> parse(groups[5]!!.value, style.copy(isBold = true), into, depth + 1)
                groups[6] != null -> parse(groups[6]!!.value, style.copy(isItalic = true), into, depth + 1)
                groups[7] != null -> parse(groups[7]!!.value, style.copy(isItalic = true), into, depth + 1)
                else -> parsePageToken(match, style, into, depth)
            }
            position = match.range.last + 1
        }
    }

    /** What only a shared page is read for: a picture, left as its words, and text struck through. */
    private fun parsePageToken(match: MatchResult, style: InlineSpan, into: MutableList<InlineSpan>, depth: Int) {
        val picture = if (isForPage) match.groups[8] else null
        val struck = if (isForPage) match.groups[9] else null
        when {
            picture != null -> into += style.copy(text = picture.value)
            struck != null -> parse(struck.value, style.copy(isStruck = true), into, depth + 1)
            else -> into += style.copy(text = match.value)
        }
    }

    private companion object {
        /** Styling nested deeper than this is shown as written, so no text can make the reading run away. */
        const val MAXIMUM_DEPTH = 4

        /** Code, a link, bold in either spelling, then italic in either spelling. */
        val TOKEN = Regex(token(address = "[^)\\s]+"))

        /**
         * An address as a shared page reads one: it may hold brackets of its own, as long as each that opens is
         * closed, and no more than [PAGE_ADDRESS_BRACKETS] pairs of them. It is read straight through and never
         * gone back over, so an address of any length is read in the same small room.
         */
        const val PAGE_ADDRESS_BRACKETS = 32
        const val PAGE_ADDRESS = "(?=[^\\s)])[^()\\s]*+(?:\\([^()\\s]*+\\)[^()\\s]*+){0,$PAGE_ADDRESS_BRACKETS}"

        /** The same, then a picture and text struck through. Neither begins as any of the others does, so their order is no matter. */
        val PAGE_TOKEN = Regex(token(PAGE_ADDRESS) + "|!\\[([^\\]\\n]*)\\]\\($PAGE_ADDRESS\\)" + "|~~(?=\\S)(.+?)(?<=\\S)~~")

        /** The pattern of the styling the chat reads, given the pattern of what a link may lead to. */
        fun token(address: String): String =
            "`([^`\\n]+)`" +
                "|\\[([^\\]\\n]+)\\]\\(($address)\\)" +
                "|\\*\\*(?=\\S)(.+?)(?<=\\S)\\*\\*(?!\\*)" +
                "|__(?=\\S)(.+?)(?<=\\S)__" +
                "|(?<![\\w*])\\*(?=[^\\s*])(.+?)(?<=[^\\s*])\\*(?![\\w*])" +
                "|(?<![\\w_])_(?=[^\\s_])(.+?)(?<=[^\\s_])_(?![\\w_])"
    }
}
