package app.hearth.domain

import java.text.BreakIterator
import java.util.Locale

/**
 * A text cut into whole characters as a reader sees them (extended grapheme clusters), so that a tag is never cut
 * through an emoji made of several code points or between a letter and its accent.
 *
 * The cutting is `java.text.BreakIterator`'s, which follows the Unicode tables of whatever runs it: the phone's, or
 * the computer's where the tests run. An older one parts what a newer one keeps whole, so four joins are made here
 * wherever it left a break: before a mark that belongs to the character before it (a nonspacing or enclosing mark, a
 * joiner, a skin tone), between two emoji a zero-width joiner joins, and between the two halves of a flag. Anything
 * else it parts stays parted: a writing whose characters a newer table joins may so be cut a code point earlier on
 * an older phone than on the iPhone.
 */
internal object TagCharacters {
    private const val ZERO_WIDTH_NON_JOINER = 0x200C
    private const val ZERO_WIDTH_JOINER = 0x200D
    private val SKIN_TONES = 0x1F3FB..0x1F3FF
    private val REGIONAL_INDICATORS = 0x1F1E6..0x1F1FF

    /** The code points Unicode calls Extended_Pictographic: emoji, and the places kept for those to come. */
    private val PICTOGRAPHS: List<IntRange> = listOf(
        0xA9..0xA9, 0xAE..0xAE, 0x203C..0x203C, 0x2049..0x2049, 0x2122..0x2122, 0x2139..0x2139, 0x2194..0x2199,
        0x21A9..0x21AA, 0x231A..0x231B, 0x2328..0x2328, 0x2388..0x2388, 0x23CF..0x23CF, 0x23E9..0x23F3, 0x23F8..0x23FA,
        0x24C2..0x24C2, 0x25AA..0x25AB, 0x25B6..0x25B6, 0x25C0..0x25C0, 0x25FB..0x25FE, 0x2600..0x2605, 0x2607..0x2612,
        0x2614..0x2685, 0x2690..0x2705, 0x2708..0x2712, 0x2714..0x2714, 0x2716..0x2716, 0x271D..0x271D, 0x2721..0x2721,
        0x2728..0x2728, 0x2733..0x2734, 0x2744..0x2744, 0x2747..0x2747, 0x274C..0x274C, 0x274E..0x274E, 0x2753..0x2755,
        0x2757..0x2757, 0x2763..0x2767, 0x2795..0x2797, 0x27A1..0x27A1, 0x27B0..0x27B0, 0x27BF..0x27BF, 0x2934..0x2935,
        0x2B05..0x2B07, 0x2B1B..0x2B1C, 0x2B50..0x2B50, 0x2B55..0x2B55, 0x3030..0x3030, 0x303D..0x303D, 0x3297..0x3297,
        0x3299..0x3299, 0x1F000..0x1F0FF, 0x1F10D..0x1F10F, 0x1F12F..0x1F12F, 0x1F16C..0x1F171, 0x1F17E..0x1F17F,
        0x1F18E..0x1F18E, 0x1F191..0x1F19A, 0x1F1AD..0x1F1E5, 0x1F201..0x1F20F, 0x1F21A..0x1F21A, 0x1F22F..0x1F22F,
        0x1F232..0x1F23A, 0x1F23C..0x1F23F, 0x1F249..0x1F3FA, 0x1F400..0x1F53D, 0x1F546..0x1F64F, 0x1F680..0x1F6FF,
        0x1F774..0x1F77F, 0x1F7D5..0x1F7FF, 0x1F80C..0x1F80F, 0x1F848..0x1F84F, 0x1F85A..0x1F85F, 0x1F888..0x1F88F,
        0x1F8AE..0x1F8FF, 0x1F90C..0x1F93A, 0x1F93C..0x1F945, 0x1F947..0x1FAFF, 0x1FC00..0x1FFFD,
    )

    /** The text's characters, in order. */
    fun characters(text: String): List<String> {
        val breaks = BreakIterator.getCharacterInstance(Locale.ROOT)
        breaks.setText(text)
        val characters = ArrayList<String>()
        var start = 0
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            if (end == text.length || !isJoined(text, end)) {
                characters += text.substring(start, end)
                start = end
            }
            end = breaks.next()
        }
        return characters
    }

    /** Whether the code points on either side of a place inside the text belong to one character. */
    private fun isJoined(text: String, place: Int): Boolean {
        val next = text.codePointAt(place)
        val previous = text.codePointBefore(place)
        return when {
            isMark(next) || next == ZERO_WIDTH_JOINER -> true
            previous == ZERO_WIDTH_JOINER -> isPictograph(next) && followsPictograph(text, place - 1)
            next in REGIONAL_INDICATORS && previous in REGIONAL_INDICATORS -> flagHalvesBefore(text, place) % 2 == 1
            else -> false
        }
    }

    /** Whether a code point is written on or with the character before it, and never begins one. */
    private fun isMark(point: Int): Boolean {
        val type = Character.getType(point)
        return type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() ||
            point == ZERO_WIDTH_NON_JOINER || point in SKIN_TONES
    }

    private fun isPictograph(point: Int): Boolean = PICTOGRAPHS.any { point in it }

    /** Whether the joiner at [joiner] follows an emoji, with nothing between them but that emoji's marks. */
    private fun followsPictograph(text: String, joiner: Int): Boolean {
        var index = joiner
        while (index > 0) {
            val point = text.codePointBefore(index)
            if (!isMark(point)) return isPictograph(point)
            index -= Character.charCount(point)
        }
        return false
    }

    /** How many halves of flags stand in a row just before a place. */
    private fun flagHalvesBefore(text: String, place: Int): Int {
        var count = 0
        var index = place
        while (index > 0 && text.codePointBefore(index) in REGIONAL_INDICATORS) {
            count += 1
            index -= Character.charCount(text.codePointBefore(index))
        }
        return count
    }
}
