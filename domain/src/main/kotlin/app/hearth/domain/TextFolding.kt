package app.hearth.domain

import java.text.Normalizer
import java.util.Locale

/**
 * Writes text as it is compared when case, accents and width are to make no difference: what the iPhone app's
 * `folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive])` gives, composed afterwards (NFC).
 *
 * As there, a letter of Latin, Greek or Cyrillic loses its accents, and with them everything else written over or
 * around it. A letter of any other writing keeps what belongs to it, such as the marks that voice a kana or seat a
 * hamza, and loses only an accent of those three writings set on it. Capitals and small letters become one (`ß` is
 * `ss`), and a letter of half or full width becomes the ordinary one.
 */
internal object TextFolding {
    /** Below this stand the letters of Latin, Greek and Cyrillic, and the accents written on them. */
    private const val ACCENTED_END = 0x510

    /** The first character after plain ASCII, which is folded without looking anything up. */
    private const val ASCII_END = 0x80
    private const val ASCII_CASE_GAP = 'a' - 'A'

    /** How many characters one page of [pages] holds, as a power of two. */
    private const val PAGE_BITS = 8

    /** One character as it is compared, and whether what is written on it is dropped. */
    private class Letter(val text: String, val dropsMarks: Boolean)

    /**
     * What has been worked out so far for the characters of the basic plane, a page at a time, so that a long text
     * in one writing looks each of its letters up once. Read and filled from any thread: a page or a letter worked
     * out twice is the same both times.
     */
    private val pages = arrayOfNulls<Array<Letter?>>(Char.MAX_VALUE.code + 1 shr PAGE_BITS)

    /** The text as it is compared. */
    fun folded(text: CharSequence): String = fold(text, null)

    /**
     * The text as it is compared, and for each UTF-16 unit of that the place in [text] of the character it came from.
     * It is not composed afterwards, which would move the places: give a text that is composed already.
     */
    fun foldedWithPlaces(text: CharSequence): Pair<String, IntArray> {
        val places = ArrayList<Int>(text.length)
        return fold(text, places) to places.toIntArray()
    }

    private fun fold(text: CharSequence, places: MutableList<Int>?): String {
        val folded = StringBuilder(text.length)
        var isPlain = true
        // Whether the letter before loses everything written on it.
        var dropsMarks = false
        var index = 0
        while (index < text.length) {
            val start = index
            val unit = text[index]
            if (unit.code < ASCII_END) {
                folded.append(if (unit in 'A'..'Z') unit + ASCII_CASE_GAP else unit)
                dropsMarks = true
                index += 1
            } else {
                isPlain = false
                val point = Character.codePointAt(text, index)
                index += Character.charCount(point)
                // What is written on a letter goes with it, or stays if it is neither an accent nor on such a letter.
                val letter = if (start > 0 && isMark(point)) null else letter(point)
                if (letter != null) folded.append(letter.text) else if (!dropsMarks && point >= ACCENTED_END) folded.appendCodePoint(point)
                dropsMarks = letter?.dropsMarks ?: dropsMarks
            }
            if (places != null) repeat(folded.length - places.size) { places += start }
        }
        return if (isPlain || places != null) folded.toString() else Normalizer.normalize(folded, Normalizer.Form.NFC)
    }

    private fun letter(point: Int): Letter {
        // Chinese characters and Korean syllables, of which there are many, are compared as they stand.
        if (point in 0x3400..0x9FFF || point in 0xAC00..0xD7A3) return Letter(String(Character.toChars(point)), dropsMarks = false)
        if (point > Char.MAX_VALUE.code) return work(point)
        val page = pages[point shr PAGE_BITS] ?: arrayOfNulls<Letter>(1 shl PAGE_BITS).also { pages[point shr PAGE_BITS] = it }
        val place = point and (1 shl PAGE_BITS) - 1
        return page[place] ?: work(point).also { page[place] = it }
    }

    /** Works out one character: its width first, then its accents, then its case. */
    private fun work(point: Int): Letter {
        val written = String(Character.toChars(point))
        val isWidthForm = point in 0xFF00..0xFFEF
        val parts = Normalizer.normalize(if (isWidthForm) Normalizer.normalize(written, Normalizer.Form.NFKC) else written, Normalizer.Form.NFD)
        val folded = StringBuilder()
        var dropsMarks = false
        var index = 0
        while (index < parts.length) {
            val part = parts.codePointAt(index)
            if (index > 0 && isMark(part)) {
                if (!dropsMarks) folded.appendCodePoint(part)
            } else {
                dropsMarks = part < ACCENTED_END
                folded.append(withoutCase(part))
            }
            index += Character.charCount(part)
        }
        return Letter(Normalizer.normalize(folded, Normalizer.Form.NFC), dropsMarks)
    }

    /**
     * One character as capitals and small letters are compared. Going down, up and down again is what joins `ß`,
     * `ẞ` and `SS`; the dotless `ı` is the one letter that would be lost that way, and is kept.
     */
    private fun withoutCase(point: Int): String {
        val written = String(Character.toChars(point))
        return if (point == 0x131) written else written.lowercase(Locale.ROOT).uppercase(Locale.ROOT).lowercase(Locale.ROOT)
    }

    /**
     * Whether a character is written on the one before it: an accent, a ring round a letter, the mark that keeps two
     * letters apart, or a half-width mark that voices a kana.
     */
    private fun isMark(point: Int): Boolean {
        val type = Character.getType(point)
        return type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() ||
            point == 0x200C || point == 0xFF9E || point == 0xFF9F
    }
}
