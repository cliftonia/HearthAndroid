package app.hearth.domain

/** Why a file that was picked is not taken in. */
enum class FileRefusalKind {
    /** The file could not be opened or made sense of. */
    UNREADABLE,

    /** The file is not text: a picture, an archive, a program. */
    NOT_TEXT,

    /** A PDF of pictures of pages, with no text in it to read. */
    SCANNED,

    /** The file holds nothing but blank space. */
    EMPTY,

    /** The text is longer than a file may be. */
    TOO_LONG,
}

/** What became of reading a file: its text, or why it has none to give. */
sealed interface FileText {
    data class Read(val text: String) : FileText

    data class Refused(val kind: FileRefusalKind) : FileText
}

/**
 * Reads the bytes of a file as text, and refuses bytes that are not text rather than making nonsense of them.
 *
 * Pure, so that every rule of it is tested without a file: which encoding the bytes are in, what counts as not being
 * text at all, and how long a text may be.
 */
object FileTextReader {
    /** The most characters of text one file may hold, each counted whole. */
    const val MAXIMUM_LENGTH = 5_000_000

    /** The largest file, other than a PDF, that is opened at all: more than the longest text allowed takes in any encoding. */
    const val MAXIMUM_FILE_BYTES = 32L * 1024 * 1024

    /** The largest PDF that is opened at all. One larger is refused as too long before a byte of it is read. */
    const val MAXIMUM_PDF_BYTES = 100L * 1024 * 1024

    /** Whether a PDF is refused for its size alone; one whose size is not told is opened, and weighed as it is copied. */
    fun isPdfTooLarge(size: Long?): Boolean = size != null && size > MAXIMUM_PDF_BYTES

    /**
     * The text the bytes of a file hold.
     *
     * Bytes that begin with a byte-order mark are read in the encoding it names. Bytes without one that have the
     * look of UTF-16 are read as that. Any others are refused if they hold a NUL or are more than a tenth control
     * characters, and otherwise read as UTF-8: strictly, or, where a few bytes in a hundred are not UTF-8 among
     * characters that are, with a mark in place of each; bytes with nothing of UTF-8 about them are an older text
     * file's, in Windows-1252 ([FileTextDecoder]). Every line then ends in a line feed, the blank space round the text
     * is trimmed, and a text with nothing in it, or too much, is refused.
     *
     * No more of the text is kept than a file may hold: once it is longer the rest is only gone through, so that
     * what is refused, and why, is what it would be had it all been kept.
     *
     * @param isWebPage Whether the text is a web page's markup, of which only the words are kept.
     */
    fun text(bytes: ByteArray, isWebPage: Boolean = false): FileText {
        val taken = TakenText(isWhole = isWebPage, capacity = minOf(bytes.size, MAXIMUM_LENGTH + 1))
        if (!FileTextDecoder.decode(bytes, taken)) return FileText.Refused(FileRefusalKind.NOT_TEXT)
        if (!isWebPage) return taken.checked()
        // A web page is read as its words, by the reader the app has for pages, which fetches nothing. It is given
        // room for more than a file may hold however its characters are counted, so that a page too long is refused, not cut.
        return checked(HtmlTextTransformer().text(taken.whole(), MAXIMUM_LENGTH * 2 + 2))
    }

    /**
     * A text as a file's: its line ends made line feeds, then trimmed of the blank space round it as the iPhone app
     * trims it ([isTrimmed]), and refused when nothing is left or it is longer than a file may be. What is counted,
     * fingerprinted and kept is the trimmed text.
     */
    fun checked(text: String): FileText {
        val trimmed = normalised(text).trim(::isTrimmed)
        return when {
            trimmed.isBlank() -> FileText.Refused(FileRefusalKind.EMPTY)
            isTooLong(trimmed.length.toLong()) && trimmed.codePointCount(0, trimmed.length) > MAXIMUM_LENGTH -> FileText.Refused(FileRefusalKind.TOO_LONG)
            else -> FileText.Read(trimmed)
        }
    }

    /**
     * Whether a character is among the blank space trimmed from round a text: what Foundation's
     * `whitespacesAndNewlines` holds, so that both apps keep, count and fingerprint the same text. That is the tab,
     * the line breaks from U+000A to U+000D, U+0085 and every space and line separator.
     */
    internal fun isTrimmed(character: Char): Boolean = character in '\t'..'\r' || character == '\u0085' || when (character.category) {
        CharCategory.SPACE_SEPARATOR, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR -> true
        else -> false
    }

    /** A text with every line ending in a line feed; the text itself where it holds no carriage return. */
    internal fun normalised(text: String): String = if ('\r' in text) text.replace("\r\n", "\n").replace('\r', '\n') else text

    /**
     * The text of a file of pages, such as a PDF, with its pages kept apart ([DocumentPages]) so that a passage of it
     * knows its page. The pages are asked for one at a time and no further once the text is longer than a file may
     * be. A file with no text on any page is pictures of pages, which are not read.
     *
     * @param page The text of the page at the given place, counting from zero.
     */
    fun pagedText(pageCount: Int, page: (Int) -> String): FileText {
        if (pageCount <= 0) return FileText.Refused(FileRefusalKind.UNREADABLE)
        val text = StringBuilder()
        var length = 0L
        var hasWords = false
        for (place in 0 until pageCount) {
            val kept = DocumentPages.page(normalised(page(place)))
            hasWords = hasWords || kept.length > 1
            if (place > 0) text.append('\n')
            text.append(kept)
            length += kept.codePointCount(0, kept.length) + if (place > 0) 1 else 0
            if (isTooLong(length)) return FileText.Refused(FileRefusalKind.TOO_LONG)
        }
        return if (hasWords) FileText.Read(text.toString()) else FileText.Refused(FileRefusalKind.SCANNED)
    }

    private fun isTooLong(length: Long): Boolean = length > MAXIMUM_LENGTH
}

/**
 * The text of a file as it is decoded, a character at a time, kept as a file's text is: every line ending in a line
 * feed, nothing of the blank space before it, and no more than a file may hold. Past that, blank space is passed over,
 * since it is either trimmed or followed by something that makes the text too long, and the first character that is
 * not blank space lets everything go: the text is too long, and none of it is wanted.
 *
 * @param isWhole Whether every character is kept just as it comes, as for a web page's markup, which is longer than
 *   its words and is measured once they are read from it.
 */
internal class TakenText(private val isWhole: Boolean, capacity: Int) {
    private var kept = StringBuilder(capacity)

    /** How many whole characters are kept, counted from the first that is not blank space. */
    private var count = 0
    private var followsReturn = false
    private var followsHighSurrogate = false
    private var isTooLong = false

    fun take(character: Char) {
        if (isWhole) {
            kept.append(character)
            return
        }
        if (isTooLong) return
        val completesPair = followsHighSurrogate && character.isLowSurrogate()
        val endsBreak = followsReturn && character == '\n'
        followsHighSurrogate = character.isHighSurrogate()
        followsReturn = character == '\r'
        val taken = if (character == '\r') '\n' else character
        when {
            // Counted with its first half.
            completesPair -> kept.append(taken)
            // The line feed of a carriage return and line feed, which together are the one line feed already kept.
            endsBreak -> Unit
            FileTextReader.isTrimmed(taken) -> if (count in 1 until FileTextReader.MAXIMUM_LENGTH) keep(taken)
            count >= FileTextReader.MAXIMUM_LENGTH -> {
                isTooLong = true
                kept = StringBuilder()
            }
            else -> keep(taken)
        }
    }

    private fun keep(character: Char) {
        kept.append(character)
        count += 1
    }

    /** Lets go of everything taken, for bytes that are to be read again in another encoding. */
    fun clear() {
        kept.setLength(0)
        count = 0
        followsReturn = false
        followsHighSurrogate = false
        isTooLong = false
    }

    /** Every character taken, just as it came. */
    fun whole(): String = kept.toString()

    /** What was taken as a file's text, the blank space after it trimmed; refused when nothing is left or it was too long. */
    fun checked(): FileText {
        if (isTooLong) return FileText.Refused(FileRefusalKind.TOO_LONG)
        var end = kept.length
        while (end > 0 && FileTextReader.isTrimmed(kept[end - 1])) end -= 1
        kept.setLength(end)
        return if (kept.isBlank()) FileText.Refused(FileRefusalKind.EMPTY) else FileText.Read(kept.toString())
    }
}
