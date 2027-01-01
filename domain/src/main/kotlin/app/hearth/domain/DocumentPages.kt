package app.hearth.domain

/**
 * How a file's pages are kept in its text: each page is followed by a form feed, the character plain text has always
 * ended a page with. The pages so travel wherever the text does, a synced project included, and a text with no form
 * feed in it is a file without pages.
 */
object DocumentPages {
    /** What ends each page. */
    const val PAGE_END = '\u000C'

    /**
     * One page as it stands in the text of its file: trimmed, any form feed of its own taken out, and followed by
     * [PAGE_END], so that a page with nothing on it still counts.
     */
    fun page(text: String): String = text.replace(PAGE_END.toString(), "").trim() + PAGE_END

    /** One text of the given pages, in order, a line break between each and the next. */
    fun text(pages: List<String>): String = pages.joinToString("\n", transform = ::page)

    /** How many pages a text is divided into; `null` for a text without pages. */
    fun pageCount(text: String): Int? = text.count { it == PAGE_END }.takeIf { it > 0 }

    /**
     * The page each passage begins on, counting from one, for passages that joined give a text back; `null` for each
     * when the text has no pages. A passage begins where its first word does, so one that opens with the end of the
     * page before is on the page after. No passage is on a page past the last.
     */
    fun pages(passages: List<String>): List<Int?> {
        val total = passages.sumOf { passage -> passage.count { it == PAGE_END } }
        if (total == 0) return passages.map { null }
        var ended = 0
        return passages.map { passage ->
            val lead = passage.takeWhile { it.isWhitespace() }.count { it == PAGE_END }
            val page = ended + lead + 1
            ended += passage.count { it == PAGE_END }
            minOf(page, total)
        }
    }
}
