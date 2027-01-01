package app.hearth.domain

import java.io.IOException
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Which saved prompts the composer offers for what is being written. */
class PromptMatcherTests {
    private val prompts = listOf(
        SavedPrompt(name = "Summarise", text = "Summarise this in three points."),
        SavedPrompt(name = "Code review", text = "Review this code for bugs."),
        SavedPrompt(name = "Translate", text = "Translate this into French."),
    )

    private fun names(draft: String) = PromptMatcher.matches(draft, prompts).map { it.name }

    @Test
    fun `a slash alone offers every prompt, in the order they are kept`() {
        assertEquals(listOf("Summarise", "Code review", "Translate"), names("/"))
    }

    @Test
    fun `what follows the slash is looked for anywhere in a name, whatever its case`() {
        assertEquals(listOf("Summarise"), names("/SUM"))
        assertEquals(listOf("Code review"), names("/re"))
        assertEquals(listOf("Summarise", "Translate"), names("/a"))
    }

    @Test
    fun `a draft that is not a slash and part of a name offers nothing`() {
        listOf("", "sum", "hello /sum", " /sum", "/sum ", "/code review", "/sum\n", "/nothing").forEach { draft ->
            assertTrue(names(draft).isEmpty(), "for \"$draft\"")
        }
    }
}

/** The blanks of a saved prompt: which are asked for, and how the text reads once they are filled. */
class PromptBlanksTests {
    private val builtIns = PromptBlanks.BuiltIns(date = "30 December 2026", time = "14:05", clipboard = "copied words")

    private fun filled(text: String, values: Map<String, String> = emptyMap()) = PromptBlanks.filling(text, values, builtIns)

    @Test
    fun `text with no blanks asks for nothing and is left as it is`() {
        val text = "Summarise this in three points."
        assertTrue(PromptBlanks.names(text).isEmpty())
        assertEquals(text, filled(text))
    }

    @Test
    fun `a blank used again, in whatever case, is asked for once and filled everywhere`() {
        val text = "Compare {{ Topic }} with {{other-thing}}, then explain {{topic}} to {{TOPIC}} fans."
        assertEquals(listOf("Topic", "other-thing"), PromptBlanks.names(text))
        assertEquals("Compare tea with coffee, then explain tea to tea fans.", filled(text, mapOf("topic" to "tea", "Other-Thing" to "coffee")))
    }

    @Test
    fun `the date, time and clipboard are filled in and never asked for`() {
        val text = "On {{date}} at {{ Time }}: {{CLIPBOARD}} for {{audience}}"
        assertEquals(listOf("audience"), PromptBlanks.names(text))
        assertEquals("On 30 December 2026 at 14:05: copied words for children", filled(text, mapOf("date" to "never", "audience" to "children")))
    }

    @Test
    fun `the clipboard is wanted only by text that has its blank`() {
        assertTrue(PromptBlanks.usesClipboard("Tidy this: {{ Clipboard }}"))
        assertFalse(PromptBlanks.usesClipboard("Tidy the clipboard on {{date}}"))
    }

    @Test
    fun `a moment is written as the locale writes it`() {
        val builtIns = PromptBlanks.BuiltIns.at(now = 1_798_639_500_000, clipboard = "", locale = Locale.UK, zone = ZoneOffset.UTC)
        assertEquals("30 December 2026", builtIns.date)
        assertEquals("14:05", builtIns.time)
    }

    @Test
    fun `a blank with no value is filled with nothing`() {
        assertEquals("Write to .", filled("Write to {{name}}."))
    }

    @Test
    fun `braces that hold no name are plain text`() {
        listOf("{{}}", "{{   }}", "{{ a{b }}", "{{name", "{name}", "{{a.b}}", "{{two\nlines}}").forEach { text ->
            assertTrue(PromptBlanks.names(text).isEmpty(), "for \"$text\"")
            assertEquals(text, filled(text, mapOf("name" to "x", "a" to "x", "b" to "x")))
        }
    }

    @Test
    fun `a name is a blank up to its longest length and plain text beyond it`() {
        val longest = "n".repeat(PromptBlanks.MAXIMUM_NAME_LENGTH)
        assertEquals(listOf(longest), PromptBlanks.names("{{$longest}}"))
        assertEquals("{{${longest}n}}", filled("{{${longest}n}}"))
    }

    @Test
    fun `a value that holds a blank of its own is written as it is`() {
        assertEquals("{{second}} {{date}}", filled("{{first}} {{second}}", mapOf("first" to "{{second}}", "second" to "{{date}}")))
    }
}

/** What may be kept as a saved prompt, how the list reaches the disk, and what happens when it cannot. */
class PromptStoreTests {
    private val saved = mutableListOf<List<SavedPrompt>>()

    private suspend fun subject(stored: List<SavedPrompt> = emptyList()): PromptStore =
        promptStore(PromptDataProvider(load = { stored }, save = { saved += it }), now = { NOW }).also { it.load() }

    private fun refusal(outcome: SavedItemOutcome<*>) = (outcome as? SavedItemOutcome.Refused)?.reason

    @Test
    fun `a prompt is kept trimmed, with its name on one line, at the top of the list and on disk`() = runTest {
        val subject = subject(listOf(SavedPrompt(name = "Translate", text = "Translate this.")))

        val kept = (subject.save("  Code\nreview ", "\nReview this code.\n\nBe brief.\n") as SavedItemOutcome.Saved).item

        assertEquals("Code review", kept.name)
        assertEquals("Review this code.\n\nBe brief.", kept.text)
        assertEquals(NOW, kept.updatedAt)
        assertEquals(listOf("Code review", "Translate"), subject.items.value.map { it.name })
        assertEquals(subject.items.value, saved.last())
    }

    @Test
    fun `the list is read newest first`() = runTest {
        val subject = subject(listOf(SavedPrompt(name = "Old", text = "Text", updatedAt = 1), SavedPrompt(name = "New", text = "Text", updatedAt = 2)))
        assertEquals(listOf("New", "Old"), subject.items.value.map { it.name })
    }

    @Test
    fun `a changed prompt keeps its identifier and moves to the top`() = runTest {
        val old = SavedPrompt(name = "Summarise", text = "Summarise this.", updatedAt = 1)
        val newer = SavedPrompt(name = "Translate", text = "Translate this.", updatedAt = 2)
        val subject = subject(listOf(old, newer))

        // Its own name, in another case, is not taken for another prompt's.
        subject.save("SUMMARISE", "Summarise this in three points.", old.id)

        assertEquals(listOf(old.id, newer.id), subject.items.value.map { it.id })
        assertEquals("Summarise this in three points.", subject.items.value.first().text)
    }

    @Test
    fun `a prompt outside the limits is refused and nothing is written`() = runTest {
        val subject = subject(listOf(SavedPrompt(name = "Summarise", text = "Summarise this.")))
        val longName = "n".repeat(PromptRules.MAXIMUM_NAME_LENGTH + 1)
        val longText = "t".repeat(PromptRules.MAXIMUM_TEXT_LENGTH + 1)

        assertEquals(SavedItemRefusal.EMPTY_NAME, refusal(subject.save(" \n", "Text")))
        assertEquals(SavedItemRefusal.NAME_TOO_LONG, refusal(subject.save(longName, "Text")))
        assertEquals(SavedItemRefusal.EMPTY_TEXT, refusal(subject.save("Name", "  ")))
        assertEquals(SavedItemRefusal.TEXT_TOO_LONG, refusal(subject.save("Name", longText)))
        assertEquals(SavedItemRefusal.DUPLICATE_NAME, refusal(subject.save("summarise", "Text")))

        assertEquals(listOf("Summarise"), subject.items.value.map { it.name })
        assertTrue(saved.isEmpty())
        assertEquals(40, PromptRules.MAXIMUM_NAME_LENGTH)
        assertEquals(4000, PromptRules.MAXIMUM_TEXT_LENGTH)
    }

    @Test
    fun `a full list takes no new prompt but still lets one be changed`() = runTest {
        val full = (0 until PromptRules.MAXIMUM_COUNT).map { SavedPrompt(name = "Prompt $it", text = "Text") }
        val subject = subject(full)

        assertEquals(SavedItemRefusal.FULL, refusal(subject.save("One more", "Text")))
        subject.save("Renamed", "Text", full[3].id)

        assertEquals(100, PromptRules.MAXIMUM_COUNT)
        assertEquals(PromptRules.MAXIMUM_COUNT, subject.items.value.size)
        assertEquals("Renamed", subject.items.value.first().name)
    }

    @Test
    fun `a change that cannot be written is undone`() = runTest {
        val held = SavedPrompt(name = "Summarise", text = "Summarise this.")
        val subject = promptStore(PromptDataProvider(load = { listOf(held) }, save = { throw IOException("disk full") })).also { it.load() }

        assertEquals(SavedItemRefusal.NOT_STORED, refusal(subject.save("Translate", "Translate this.")))
        assertFailsWith<IOException> { subject.delete(held.id) }
        assertFailsWith<IOException> { subject.eraseAll() }

        assertEquals(listOf(held), subject.items.value)
    }

    @Test
    fun `nothing is kept or removed until the list has been read, so that what was saved is not written over`() = runTest {
        val held = SavedPrompt(name = "Summarise", text = "Summarise this.")
        var isReadable = false
        val subject = promptStore(PromptDataProvider(load = { if (isReadable) listOf(held) else throw IOException("unreadable") }, save = { saved += it }))

        assertEquals(SavedItemRefusal.NOT_STORED, refusal(subject.save("Translate", "Translate this.")))
        subject.delete(held.id)
        assertFailsWith<IOException> { subject.load() }
        // A reading that failed leaves it as it was before.
        assertEquals(SavedItemRefusal.NOT_STORED, refusal(subject.save("Translate", "Translate this.")))
        subject.delete(held.id)
        assertTrue(saved.isEmpty())
        assertTrue(subject.items.value.isEmpty())

        isReadable = true
        subject.load()
        subject.save("Translate", "Translate this.")
        assertEquals(listOf("Translate", "Summarise"), saved.single().map { it.name })
    }

    @Test
    fun `everything can be erased though the list could not be read, and the list is then kept again`() = runTest {
        val subject = promptStore(PromptDataProvider(load = { throw IOException("unreadable") }, save = { saved += it }))
        assertFailsWith<IOException> { subject.load() }

        subject.eraseAll()
        subject.save("Translate", "Translate this.")

        assertEquals(listOf(0, 1), saved.map { it.size })
    }

    @Test
    fun `deleting and erasing leave nothing in the list or on disk`() = runTest {
        val first = SavedPrompt(name = "Summarise", text = "Summarise this.")
        val second = SavedPrompt(name = "Translate", text = "Translate this.")
        val subject = subject(listOf(first, second))

        subject.delete(first.id)
        assertEquals(listOf(second), subject.items.value)
        assertEquals(listOf(second), saved.last())

        subject.eraseAll()
        assertTrue(subject.items.value.isEmpty())
        assertTrue(saved.last().isEmpty())
    }

    private companion object {
        const val NOW = 1_800_000_000_000
    }
}
