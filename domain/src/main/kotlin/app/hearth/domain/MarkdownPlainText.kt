package app.hearth.domain

/**
 * A message's words without the marks Markdown is written with, for showing a line of it where Markdown is not
 * drawn: beneath a chat a search found, and in the list of bookmarks.
 *
 * Unlike what is read aloud, which leaves out what a voice should not read, nothing that can be read is left out:
 * code keeps its words, and so does a name written with underscores.
 */
object MarkdownPlainText {
    /** What is taken out before a table's rules are, and what is put in its place. */
    private val blocks = listOf(
        // The line that opens or closes a block of code, with the language it names.
        Regex("```[^\\n`]*") to " ",
        // A link or a picture keeps its words and loses its address. Its words hold no open bracket and its address
        // is of bounded length, and neither is given back once taken (`*+`, `{0,2000}+`), so that a long run of
        // open brackets, or of links never closed, is not tried against all that follows it.
        Regex("!?\\[([^\\]\\[]*+)\\]\\([^)]{0,$ADDRESS_LIMIT}+\\)") to "$1",
    )

    /**
     * A line of nothing but dashes, bars, colons and spaces. With three dashes together it is the line under a
     * table's heading or a rule across the page, and is taken out. It is iOS's
     * `^[ \t]*\|?[ \t:|-]*-{3,}[ \t:|-]*$` in two steps, which finds the same lines: written as one pattern, a
     * long line of dashes that ends in a word is tried from every dash to every other, for minutes on end.
     */
    private val ruleLine = Regex("(?m)^[ \\t:|-]*+$")
    private const val RULE = "---"

    /** What is taken out after them, in order. With [blocks] and [ruleLine], the same rules in the same order as on iOS. */
    private val marks = listOf(
        // What begins a heading, an item of a list or a quotation. Spaces and tabs only: a pattern that may also
        // pass line breaks is tried from every line of a long run of empty ones to every other.
        Regex("(?m)^[ \\t]*+(#{1,6}|[-*+]|>)(?:[ \\t]++|$)") to "",
        Regex("[*`]|~~") to "",
        // An underscore that stands around words, not inside one.
        Regex("(?<![\\p{L}\\p{N}])_+|_+(?![\\p{L}\\p{N}])") to "",
        Regex("\\|") to " ",
    )

    /**
     * The most of a text that is read, in whole characters: what follows in a longer one is left out. No pattern
     * here is ever run over more. Each takes time in step with the length of what it reads, but Android's regex
     * engine goes a level deeper for every character a run such as `_+` takes, and over a million or so runs out
     * of stack. It is the most of a message a search reads ([ChatSearchIndex.MESSAGE_LIMIT]).
     */
    const val MAXIMUM_LENGTH = 20_000

    /** The longest address of a link that is taken out with it. */
    private const val ADDRESS_LIMIT = 2_000

    /**
     * The text without its marks: emphasis, headings, bullets, quotations, backticks, the addresses of links and
     * the bars of tables. Line breaks and spaces are left as they are. Only the first [MAXIMUM_LENGTH] characters
     * are read and given.
     */
    fun plain(markdown: String): String {
        val read = markdown.firstCodePoints(MAXIMUM_LENGTH)
        val unruled = ruleLine.replace(blocks.replacing(read)) { line -> if (RULE in line.value) "" else line.value }
        return marks.replacing(unruled)
    }

    private fun List<Pair<Regex, String>>.replacing(text: String): String = fold(text) { rest, (pattern, template) -> pattern.replace(rest, template) }
}
