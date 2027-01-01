package app.hearth.domain

/**
 * Writes a reply's Markdown out as HTML, for a chat shared as a web page: the blocks [MarkdownTransformer] reads and
 * the inline styling [InlineMarkdownTransformer] reads, with every word from the reply escaped.
 *
 * Nothing a reply holds is passed through as markup: HTML written in a reply comes out as the text it was written as,
 * and a link is a link only when it leads to a web page.
 *
 * @param pause Called before each piece of the reply is read. It may throw to give the work up, as when the chat
 * the page is made for has been left.
 */
class MarkdownHtmlTransformer(private val pause: () -> Unit = {}) {

    /** The reply as HTML, one element to a block. */
    fun html(markdown: String): String = buildString { write(markdown, this) }

    /** Writes the reply as HTML, one element to a block, onto the end of what is given. */
    fun write(markdown: String, into: Appendable) {
        MarkdownTransformer().blocks(markdown).forEachIndexed { index, block ->
            pause()
            if (index > 0) into.append('\n')
            into.append(html(block))
        }
    }

    /** Plain text as HTML: escaped, with each line break kept. */
    fun htmlFromPlainText(text: String): String = text.htmlEscaped.replace("\n", "<br>\n")

    // Blocks

    private fun html(block: MarkdownBlock): String = when (block) {
        is MarkdownBlock.Heading -> {
            val tag = "h${minOf(block.level + HEADING_SHIFT, 6)}"
            "<$tag>${inline(block.text)}</$tag>"
        }
        is MarkdownBlock.Paragraph -> "<p>${inline(block.text)}</p>"
        is MarkdownBlock.Code -> {
            val attribute = block.language?.let { " class=\"language-${it.htmlEscaped}\"" }.orEmpty()
            "<pre><code$attribute>${block.text.htmlEscaped}</code></pre>"
        }
        is MarkdownBlock.ItemList -> {
            val tag = if (block.isOrdered) "ol" else "ul"
            "<$tag>\n" + block.items.joinToString("\n") { "<li>${inline(it)}</li>" } + "\n</$tag>"
        }
        is MarkdownBlock.Quote -> "<blockquote><p>${inline(block.text)}</p></blockquote>"
        is MarkdownBlock.Table -> table(block)
        is MarkdownBlock.Math -> "<p class=\"math\">${MathTransformer().readable(block.text).htmlEscaped}</p>"
        MarkdownBlock.Rule -> "<hr>"
    }

    private fun table(table: MarkdownBlock.Table): String {
        fun row(cells: List<String>, tag: String) = "<tr>" + cells.joinToString("") { "<$tag>${inline(it)}</$tag>" } + "</tr>"
        val body = table.rows.joinToString("\n") { row(it, "td") }
        return "<div class=\"table\"><table>\n<thead>${row(table.header, "th")}</thead>\n<tbody>\n$body\n</tbody>\n</table></div>"
    }

    // Inline

    /**
     * Bold, italic and struck-through text, inline code and links; anything else is written out as it stands.
     *
     * A line longer than [MAXIMUM_STYLED_LINE] is written out as it stands too, with no styling read: reading the
     * styling of a line takes time that grows with the square of its length, and a reply is untrusted.
     */
    private fun inline(text: String): String {
        pause()
        if (text.length <= MAXIMUM_STYLED_LINE || text.lineSequence().none { it.length > MAXIMUM_STYLED_LINE }) return styled(text)
        // No styling runs from one line into the next, so each line is read on its own.
        return text.split('\n').joinToString("<br>\n") {
            if (it.length > MAXIMUM_STYLED_LINE) it.replace(OBJECT_MARK, "").htmlEscaped else styled(it)
        }
    }

    private fun styled(text: String): String = InlineMarkdownTransformer(isForPage = true).spans(text).joinToString("") { span ->
        // A picture in a reply is not fetched or shown, and a mark standing in for one is dropped.
        val words = span.text.replace(OBJECT_MARK, "")
        if (words.isEmpty()) return@joinToString ""
        var html = when {
            span.isCode -> "<code>${words.htmlEscaped}</code>"
            span.link == null -> withAddressesLinked(words)
            else -> htmlFromPlainText(words)
        }
        if (span.isBold) html = "<strong>$html</strong>"
        if (span.isItalic) html = "<em>$html</em>"
        if (span.isStruck) html = "<del>$html</del>"
        linked(html, span.link)
    }

    /** Plain words as HTML, with each web address written among them made a link to itself. */
    private fun withAddressesLinked(words: String): String {
        val html = StringBuilder()
        var position = 0
        for (match in ADDRESS.findAll(words)) {
            // What ends a sentence or closes a bracket after an address is not part of it.
            val address = withoutTrailingPunctuation(match.value)
            if (!SearchSource.isWebLink(address)) continue
            html.append(htmlFromPlainText(words.substring(position, match.range.first)))
            html.append(linked(address.htmlEscaped, address))
            position = match.range.first + address.length
        }
        return html.append(htmlFromPlainText(words.substring(position))).toString()
    }

    /** The address without what follows it in its sentence. A bracket that closes one opened inside the address is part of it. */
    private fun withoutTrailingPunctuation(address: String): String {
        // Counted once, and kept in step as the end moves back: how many brackets open and close before the end.
        var opened = address.count { it == '(' }
        var closed = address.count { it == ')' }
        var end = address.length
        while (end > 0) {
            val last = address[end - 1]
            val isOutside = if (last == ')') closed > opened else last in TRAILING_PUNCTUATION
            if (!isOutside) break
            if (last == ')') closed -= 1
            if (last == '(') opened -= 1
            end -= 1
        }
        return address.take(end)
    }

    /**
     * The words as a link when it leads to a web page. A link to anything else is left as its words alone, since a
     * reply is untrusted and any other scheme could run a script or open another app.
     */
    private fun linked(html: String, address: String?): String {
        if (address == null || !SearchSource.isWebLink(address)) return html
        return "<a href=\"${address.htmlEscaped}\" rel=\"noopener noreferrer\">$html</a>"
    }

    private companion object {
        /** How far a reply's headings are moved down, so that they sit beneath the page's title and the speaker's name. */
        const val HEADING_SHIFT = 2

        /** The longest line whose styling is read, in characters. */
        const val MAXIMUM_STYLED_LINE = 20_000

        /** The mark that stands where an object, such as a picture, was taken out of text. */
        const val OBJECT_MARK = "\uFFFC"

        /** A web address written out among other words. Whether it is one is still asked of [SearchSource.isWebLink]. */
        val ADDRESS = Regex("\\bhttps?://[^\\s<>\"]+", RegexOption.IGNORE_CASE)
        const val TRAILING_PUNCTUATION = ".,:;!?*_~'([]"
    }
}

/**
 * The text with the five characters that mean something to HTML written as entities, so that it is safe both
 * between tags and inside a quoted attribute.
 *
 * It is read a code unit at a time, never a whole character as a reader sees one: a `<` that follows a joining mark
 * is one character with it to the eye, and a browser still reads it as a `<`. All five are plain ASCII, which is
 * never half of a pair, so none can hide inside a character beyond the basic plane either.
 */
internal val String.htmlEscaped: String
    get() = buildString(length) {
        for (unit in this@htmlEscaped) {
            when (unit) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(unit)
            }
        }
    }
