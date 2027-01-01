package app.hearth.domain

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/**
 * The tag rule's vectors in the shared `Spec` folder, which the iOS app's tests read too.
 *
 * Texts are compared code point by code point, so that a tag that was not composed, or a key lowered otherwise,
 * does not pass for the one expected.
 */
class SpecTagRuleTests {
    /** The code points of each text, by which two lists of texts are compared exactly. */
    private fun points(texts: List<String>): List<List<Int>> = texts.map { it.codePoints().toArray().toList() }

    @Test
    fun `what is typed becomes the tags and keys the vectors say, and cleaning them again changes nothing`() {
        val cases = Spec.cases("tag_rule.json")
        assertTrue(cases.size > 40)
        cases.forEach { vector ->
            val note = vector.text("note")
            val input = vector.text("input").orEmpty()
            val expected = points(vector.texts("tags").orEmpty())
            val tags = TagRule.tags(input)

            assertEquals(expected, points(tags.take(TagRule.MAXIMUM_COUNT)), note)
            assertEquals(expected, points(TagRule.cleaned(listOf(input))), note)
            assertEquals(points(vector.texts("keys").orEmpty()), points(vector.texts("tags").orEmpty().map(TagRule::key)), note)
            // A chat saved with these tags reads them back as they are.
            assertEquals(expected, points(TagRule.cleaned(vector.texts("tags").orEmpty())), note)
            assertEquals(expected, points(vector.texts("tags").orEmpty().flatMap(TagRule::tags)), note)
        }
    }

    @Test
    fun `the tags in use are counted, spelled and ordered as the vectors say`() {
        val vectors = Spec.load("vectors/tag_rule.json").getValue("inUse").objects()
        assertTrue(vectors.isNotEmpty())
        vectors.forEach { vector ->
            val note = vector.text("note")
            val chats = vector.getValue("chats").jsonArray.map { chat -> chat.jsonArray.map { it.jsonPrimitive.content } }
            val expected = vector.getValue("expected").objects()

            val counts = TagRule.counts(chats)

            assertEquals(points(expected.map { it.text("name").orEmpty() }), points(counts.map { it.name }), note)
            assertEquals(points(expected.map { it.text("key").orEmpty() }), points(counts.map { it.key }), note)
            assertEquals(expected.map { it.number("count")?.toInt() }, counts.map { it.count }, note)
        }
    }
}
