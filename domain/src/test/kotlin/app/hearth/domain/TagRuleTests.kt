package app.hearth.domain

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** What a tag may be, and how a chat's tags are added to, taken from and counted. */
class TagRuleTests {
    /** An emoji of seven code points: four people joined by three zero-width joiners. */
    private val family = "\uD83D\uDC69\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"

    @Test
    fun `what is typed becomes tags, trimmed, on one line, without the hash, cut to length and parted at commas`() {
        val cases = listOf(
            "work" to listOf("work"),
            "  Work  " to listOf("Work"),
            "home \t  lab" to listOf("home lab"),
            "#recipes" to listOf("recipes"),
            "## # recipes" to listOf("recipes"),
            "c#" to listOf("c#"),
            "" to emptyList(),
            "   " to emptyList(),
            "#" to emptyList(),
            ",," to emptyList(),
            "a, b,c" to listOf("a", "b", "c"),
            "first\nsecond\r\nthird" to listOf("first", "second", "third"),
            "work, WORK, Work" to listOf("work"),
            "caf\u00E9, cafe" to listOf("caf\u00E9", "cafe"),
            "abcdefghijklmnopqrstuvwxyz" to listOf("abcdefghijklmnopqrstuvwx"),
            "abcdefghijklmnopqrstuvw yz" to listOf("abcdefghijklmnopqrstuvw"),
            // Seven code points each: three fit the 24 a tag may hold, and a fourth is not cut in two.
            family.repeat(26) to listOf(family.repeat(3)),
            "no\u0000pe" to listOf("nope"),
            "abc\u202Edef" to listOf("abcdef"),
            "one\u2028two" to listOf("one", "two"),
            "\u039F\u0394\u039F\u03A3, \u03BF\u03B4\u03BF\u03C2" to listOf("\u039F\u0394\u039F\u03A3", "\u03BF\u03B4\u03BF\u03C2"),
        )
        cases.forEach { (typed, tags) ->
            assertEquals(tags, TagRule.tags(typed), typed)
            // A tag that already stands to the rule is left as it is.
            assertEquals(tags, TagRule.cleaned(tags), typed)
        }
    }

    @Test
    fun `a tag is cut between whole characters, never through an accent, a skin tone or a flag`() {
        val accented = "e\u0301".repeat(13)
        val thumbs = "\uD83D\uDC4D\uD83C\uDFFD".repeat(13)
        val flags = "\uD83C\uDDF3\uD83C\uDDF1".repeat(13)

        // Decomposed letters are composed first, so all thirteen fit; the others are two code points each, and twelve fit.
        assertEquals(listOf("\u00E9".repeat(13)), TagRule.tags(accented))
        assertEquals(listOf("\uD83D\uDC4D\uD83C\uDFFD".repeat(12)), TagRule.tags(thumbs))
        assertEquals(listOf("\uD83C\uDDF3\uD83C\uDDF1".repeat(12)), TagRule.tags(flags))
        // A letter and an odd flag half before the flags: the halves still pair from the first.
        assertEquals(listOf("a" + "\uD83C\uDDF3\uD83C\uDDF1".repeat(11)), TagRule.tags("a" + flags))
        // Twenty-three letters leave room for one code point, which half an emoji with its skin tone is not.
        assertEquals(listOf("a".repeat(23)), TagRule.tags("a".repeat(23) + "\uD83D\uDC4D\uD83C\uDFFD"))
        assertEquals(listOf("a".repeat(23)), TagRule.tags("a".repeat(23) + "x\u0323\u0323"))
    }

    @Test
    fun `a tag some chat already carries is added in that chat's spelling, and one the chat has is not added again`() {
        assertEquals(listOf("garden", "Work"), TagRule.adding("WORK", listOf("garden"), inUse = listOf("garden", "Work")))
        assertEquals(listOf("garden"), TagRule.adding("Garden", listOf("garden"), inUse = listOf("garden", "Work")))
        assertEquals(listOf("garden", "new", "Other"), TagRule.adding("new, Other", listOf("garden"), inUse = listOf("garden")))
        assertEquals(listOf("Caf\u00E9"), TagRule.adding("Caf\u00E9", emptyList(), inUse = listOf("cafe")))
    }

    @Test
    fun `a chat carries at most eight tags, in the order they were added`() {
        val seven = (1..7).map { "tag$it" }

        val full = TagRule.adding("eighth, ninth", seven, inUse = emptyList())

        assertEquals(seven + "eighth", full)
        assertEquals(full, TagRule.adding("tenth", full, inUse = emptyList()))
        assertEquals(TagRule.MAXIMUM_COUNT, TagRule.cleaned((1..12).map { "t$it" }).size)
    }

    @Test
    fun `a tag is taken away and looked for whatever its case`() {
        assertEquals(listOf("garden"), TagRule.removing("WORK", listOf("garden", "Work")))
        assertEquals(listOf("garden"), TagRule.removing("boat", listOf("garden")))
        assertTrue(TagRule.holds("GARDEN", listOf("garden")))
        assertFalse(TagRule.holds("g\u00E4rden", listOf("garden")))
    }

    @Test
    fun `tags read from elsewhere are made to the rule, parted, none twice, no more than eight`() {
        assertEquals(listOf("One", "two", "three"), TagRule.cleaned(listOf("  #One ", "one", "two,three", "", "\n")))
        assertTrue(TagRule.cleaned(emptyList()).isEmpty())
    }

    @Test
    fun `the tags in use are listed in alphabetical order whatever the case, each with its chats counted`() {
        val counts = TagRule.counts(listOf(listOf("work", "Garden"), listOf("garden"), emptyList(), listOf("Work", "boat"), listOf("work")))

        assertEquals(listOf("boat", "Garden", "Work"), counts.map { it.name })
        assertEquals(listOf(1, 2, 3), counts.map { it.count })
        assertEquals(listOf("boat", "garden", "work"), counts.map { it.key })
        assertTrue(TagRule.counts(listOf(emptyList(), emptyList())).isEmpty())
    }

    @Test
    fun `what is typed is parted at the last comma or line break, what is finished and what is still being typed`() {
        assertNull(TagRule.finished("#Poetry"))
        assertNull(TagRule.finished(""))
        assertEquals("#Poetry" to " dri", TagRule.finished("#Poetry, dri"))
        assertEquals("a,b\nc" to "", TagRule.finished("a,b\nc,"))
        // A line break that is CR LF ends a tag too, and leaves nothing of itself behind.
        assertEquals("b", TagRule.finished("a\r\nb")?.second)
        assertEquals("x" to "y", TagRule.finished("x\u2029y"))
    }

    @Test
    fun `the key lowers each letter alone and leaves accents, and texts are ordered code point by code point`() {
        assertEquals("\u03BF\u03B4\u03BF\u03C3", TagRule.key("\u039F\u0394\u039F\u03A3"))
        assertEquals("\u0130", TagRule.key("\u0130"))
        assertEquals("\u00E6ble", TagRule.key("\u00C6ble"))
        assertTrue(TagRule.isOrdered("Z", "a"))
        assertTrue(TagRule.isOrdered("ab", "abc"))
        assertFalse(TagRule.isOrdered("abc", "ab"))
        assertFalse(TagRule.isOrdered("ab", "ab"))
        // By UTF-16 units the emoji, which begins with U+D83D, would come first.
        assertTrue(TagRule.isOrdered("\uFF41", "\uD83D\uDE00"))
    }
}
