package app.hearth.domain

import java.text.Normalizer

/** One tag in use, and how many chats carry it, whatever case each spells it in. */
data class TagCount(
    /** The tag as it is shown. */
    val name: String,
    val count: Int,
) {
    /** What tells one tag from another: the tag without its case ([TagRule.key]). */
    val key: String = TagRule.key(name)
}

/**
 * What a tag on a chat may be, and how the tags of a chat are added to, taken from and counted.
 *
 * A tag is a short label the user makes up: one line without commas, at most [MAXIMUM_LENGTH] code points, with no
 * `#` or space before it and nothing unseen inside it. Two tags are the same whatever their case, though not
 * whatever their accents, and a tag is shown as it was first typed. A chat carries at most [MAXIMUM_COUNT], in the
 * order they were added. There is no list of tags beside the chats: a tag exists for as long as some chat carries it.
 *
 * Every step is said in Unicode code points and their properties, never in UTF-16 units or a language's own idea of
 * a letter or an order, so that it is the iPhone app's rule step for step: `Spec/vectors/tag_rule.json` holds both
 * to it.
 */
object TagRule {
    /** The most code points a tag may hold; the whole characters that fit are kept and the rest cut off. */
    const val MAXIMUM_LENGTH = 24

    /** The most tags one chat may carry. */
    const val MAXIMUM_COUNT = 8

    private const val ASCII_END = 0x80
    private const val ASCII_CASE_GAP = 'a' - 'A'

    /** Capital I with a dot, whose lowercase is two code points: it is left as it is. */
    private const val DOTTED_CAPITAL_I = 0x130
    private const val ZERO_WIDTH_NON_JOINER = 0x200C
    private const val ZERO_WIDTH_JOINER = 0x200D
    private const val SPACE = ' '

    /** Where a tag ends as it is typed: a comma or a line break (LF, CR, U+2028, U+2029). */
    private const val SEPARATORS = ",\n\r\u2028\u2029"
    private val SEPARATOR = Regex("[$SEPARATORS]")

    /**
     * What two tags are compared by: each code point of the tag replaced by its lowercase, and the whole composed
     * again (NFC), since lowering a letter can leave it beside an accent it now has a composed form with. No code
     * point is looked at with its neighbours, so a sigma at the end of a word is the same sigma as anywhere else.
     * Accents count.
     */
    fun key(tag: String): String {
        val key = StringBuilder(tag.length)
        var isPlain = true
        for (point in tag.codePoints().toArray()) {
            key.appendCodePoint(lowercase(point))
            isPlain = isPlain && point < ASCII_END
        }
        return if (isPlain) key.toString() else Normalizer.normalize(key, Normalizer.Form.NFC)
    }

    /**
     * What is typed into a field of tags, parted where the last tag typed ends: everything before the last comma or
     * line break, which is finished and can be added, and what follows it, which is still being typed. `null` while
     * nothing typed ends a tag.
     */
    fun finished(typed: String): Pair<String, String>? {
        val end = typed.indexOfLast { it in SEPARATORS }
        return if (end < 0) null else typed.substring(0, end) to typed.substring(end + 1)
    }

    /**
     * The tags in what was typed, in order: the text is cut at each comma and line break, and each part is made a
     * tag. A part with nothing left is no tag, and of two that are the same the first is kept.
     */
    fun tags(text: String): List<String> = distinct(text.split(SEPARATOR).mapNotNull(::tag))

    /**
     * The tags of a chat as they may stand, whatever was read from a file or from another device: each made to the
     * rule, none twice, and no more than [MAXIMUM_COUNT].
     */
    fun cleaned(tags: List<String>): List<String> =
        // Most chats carry none, and are passed straight through.
        if (tags.isEmpty()) tags else distinct(tags.flatMap(::tags)).take(MAXIMUM_COUNT)

    /**
     * A chat's tags with those typed added at the end. A tag the chat already carries is not added again, and one
     * that some chat already carries is spelled as it is there. Nothing is added beyond [MAXIMUM_COUNT].
     *
     * @param inUse Every tag some chat carries, as it is shown.
     */
    fun adding(text: String, tags: List<String>, inUse: List<String>): List<String> {
        val spelled = tags(text).map { typed ->
            val typedKey = key(typed)
            inUse.firstOrNull { key(it) == typedKey } ?: typed
        }
        return distinct(tags + spelled).take(MAXIMUM_COUNT)
    }

    /** A chat's tags without the given one, whatever its case. */
    fun removing(tag: String, tags: List<String>): List<String> {
        val removed = key(tag)
        return tags.filter { key(it) != removed }
    }

    /** Whether the given tag is among a chat's, whatever its case. */
    fun holds(tag: String, tags: List<String>): Boolean {
        val wanted = key(tag)
        return tags.any { key(it) == wanted }
    }

    /**
     * Every tag in use among the chats whose tags are given, each with the number of chats that carry it, in the
     * order of their keys read code point by code point: the same order on every device, whatever its language.
     * Where chats spell a tag in different cases, as two devices may before they sync, it is shown in the spelling
     * that comes first read the same way.
     */
    fun counts(lists: List<List<String>>): List<TagCount> {
        val spellings = HashMap<String, String>()
        val totals = HashMap<String, Int>()
        for (tag in lists.flatten()) {
            val key = key(tag)
            val shown = spellings[key]
            if (shown == null || isOrdered(tag, shown)) spellings[key] = tag
            totals[key] = (totals[key] ?: 0) + 1
        }
        return totals.keys.sortedWith(::compare).map { TagCount(spellings.getValue(it), totals.getValue(it)) }
    }

    /**
     * Whether one text comes before another, comparing their code points one by one by their numbers: not as a
     * language orders words, and not by UTF-16 units, which put some code points elsewhere.
     */
    fun isOrdered(first: String, second: String): Boolean = compare(first, second) < 0

    private fun compare(first: String, second: String): Int {
        var index = 0
        // Up to where they first differ the two hold the same units, so one index serves both.
        while (index < first.length && index < second.length) {
            val one = first.codePointAt(index)
            val other = second.codePointAt(index)
            if (one != other) return one.compareTo(other)
            index += Character.charCount(one)
        }
        return first.length.compareTo(second.length)
    }

    /**
     * One tag from a part of what was typed that holds no comma or line break; `null` when nothing is left of it.
     *
     * In order: every control and format code point (general category Cc or Cf) is taken out, save those that are
     * white space and the two joiners U+200C and U+200D, which emoji and some scripts need; the letters are composed
     * (NFC); each run of white space becomes one space and those before the tag go; every `#` and space before the
     * tag is dropped; the whole characters that fit [MAXIMUM_LENGTH] code points are kept ([TagCharacters]); and the
     * space the cut left at the end goes. Doing all of it again to a tag changes nothing.
     */
    private fun tag(part: String): String? {
        val seen = StringBuilder(part.length)
        for (point in part.codePoints().toArray()) if (!isUnseen(point)) seen.appendCodePoint(point)
        val words = StringBuilder(seen.length)
        var isAfterSpace = true
        // Leading white space is never taken, and a run inside is taken once, as a space.
        for (point in Normalizer.normalize(seen, Normalizer.Form.NFC).codePoints().toArray()) {
            val isSpace = isWhiteSpace(point)
            if (!isSpace) words.appendCodePoint(point) else if (!isAfterSpace) words.append(SPACE)
            isAfterSpace = isSpace
        }
        val named = words.dropWhile { it == '#' || it == SPACE }.toString()
        val kept = StringBuilder(named.length)
        var count = 0
        for (character in TagCharacters.characters(named)) {
            count += character.codePointCount(0, character.length)
            if (count > MAXIMUM_LENGTH) break
            kept.append(character)
        }
        return kept.trimEnd(SPACE).toString().ifEmpty { null }
    }

    /**
     * Whether a code point is one a tag never holds: a control or a format code point, such as NUL or one that turns
     * the writing round. White space among the controls is kept, to be made a space, and so are the two joiners.
     */
    private fun isUnseen(point: Int): Boolean {
        if (point == ZERO_WIDTH_NON_JOINER || point == ZERO_WIDTH_JOINER || isWhiteSpace(point)) return false
        val type = Character.getType(point)
        return type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()
    }

    /**
     * Whether a code point has Unicode's White_Space property, written out so that it is the same list on every
     * version of Android: `Character.isWhitespace` leaves out the no-break spaces and takes four controls that are not.
     */
    private fun isWhiteSpace(point: Int): Boolean = when (point) {
        in 0x9..0xD, 0x20, 0x85, 0xA0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
        else -> false
    }

    /**
     * A code point's lowercase. U+0130 is left as it is: its lowercase is two code points, which the iPhone app
     * cannot take for one, where `Character.toLowerCase` would make it a plain `i`.
     */
    private fun lowercase(point: Int): Int = when {
        point < ASCII_END -> if (point in 'A'.code..'Z'.code) point + ASCII_CASE_GAP else point
        point == DOTTED_CAPITAL_I -> point
        else -> Character.toLowerCase(point)
    }

    /** The tags given, each once: of two that are the same the first is kept. */
    private fun distinct(tags: List<String>): List<String> {
        val seen = HashSet<String>()
        return tags.filter { seen.add(key(it)) }
    }
}
