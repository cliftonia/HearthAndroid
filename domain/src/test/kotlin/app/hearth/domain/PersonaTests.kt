package app.hearth.domain

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** What may be kept as a persona, how the list reaches the disk, and what happens when it cannot. */
class PersonaStoreTests {
    private val reviewer = Persona(name = "Code reviewer", instructions = "Review code for bugs first.")
    private val saved = mutableListOf<List<Persona>>()

    private suspend fun subject(stored: List<Persona> = emptyList()): PersonaStore =
        personaStore(PersonaDataProvider(load = { stored }, save = { saved += it }), now = { NOW }).also { it.load() }

    private fun refusal(outcome: SavedItemOutcome<*>) = (outcome as? SavedItemOutcome.Refused)?.reason

    @Test
    fun `a persona is kept trimmed, with its name on one line and what it prefers, at the top of the list and on disk`() = runTest {
        val subject = subject(listOf(reviewer))
        val model = ModelId("qwen3:latest")
        val draft = PersonaDraft(" Travel\nplanner ", "\nPlan trips day by day.\n", model, ThinkingLevel.HIGH)

        val kept = (subject.save(draft) as SavedItemOutcome.Saved).item

        assertEquals("Travel planner" to "Plan trips day by day.", kept.name to kept.instructions)
        assertEquals(Triple(model, ThinkingLevel.HIGH, NOW), Triple(kept.modelId, kept.thinkingLevel, kept.updatedAt))
        assertEquals(listOf("Travel planner", "Code reviewer"), subject.items.value.map { it.name })
        assertEquals(subject.items.value, saved.last())
        assertEquals(ChatPersona("Travel planner", "Plan trips day by day."), kept.snapshot)
    }

    @Test
    fun `a persona outside the limits, or with another's name in any case, is refused and nothing is written`() = runTest {
        val subject = subject(listOf(reviewer))
        val longName = "n".repeat(PersonaRules.MAXIMUM_NAME_LENGTH + 1)
        val longText = "t".repeat(PersonaRules.MAXIMUM_INSTRUCTIONS_LENGTH + 1)

        assertEquals(SavedItemRefusal.EMPTY_NAME, refusal(subject.save(PersonaDraft(" \n", "Text"))))
        assertEquals(SavedItemRefusal.NAME_TOO_LONG, refusal(subject.save(PersonaDraft(longName, "Text"))))
        assertEquals(SavedItemRefusal.EMPTY_TEXT, refusal(subject.save(PersonaDraft("Name", "  "))))
        assertEquals(SavedItemRefusal.TEXT_TOO_LONG, refusal(subject.save(PersonaDraft("Name", longText))))
        assertEquals(SavedItemRefusal.DUPLICATE_NAME, refusal(subject.save(PersonaDraft("code REVIEWER", "Text"))))

        assertEquals(listOf(reviewer), subject.items.value)
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `a full list takes no new persona but still lets one be changed, under its own name too`() = runTest {
        val full = (0 until PersonaRules.MAXIMUM_COUNT).map { Persona(name = "Persona $it", instructions = "Text") }
        val subject = subject(full)

        assertEquals(SavedItemRefusal.FULL, refusal(subject.save(PersonaDraft("One more", "Text"))))
        subject.save(PersonaDraft("PERSONA 3", "Changed"), full[3].id)

        assertEquals(50, PersonaRules.MAXIMUM_COUNT)
        assertEquals(PersonaRules.MAXIMUM_COUNT, subject.items.value.size)
        assertEquals(full[3].id to "Changed", subject.items.value.first().let { it.id to it.instructions })
    }

    @Test
    fun `a change that cannot be written is undone`() = runTest {
        val subject = personaStore(PersonaDataProvider(load = { listOf(reviewer) }, save = { throw IOException("disk full") })).also { it.load() }

        assertEquals(SavedItemRefusal.NOT_STORED, refusal(subject.save(PersonaDraft("Travel planner", "Plan."))))
        assertFailsWith<IOException> { subject.delete(reviewer.id) }
        assertFailsWith<IOException> { subject.eraseAll() }

        assertEquals(listOf(reviewer), subject.items.value)
    }

    @Test
    fun `deleting and erasing leave nothing in the list or on disk`() = runTest {
        val planner = Persona(name = "Travel planner", instructions = "Plan trips.")
        val subject = subject(listOf(reviewer, planner))

        subject.delete(planner.id)
        assertEquals(listOf(reviewer), saved.last())

        subject.eraseAll()
        assertTrue(subject.items.value.isEmpty())
        assertTrue(saved.last().isEmpty())
    }

    @Test
    fun `a list saved on a real disk is read back, and a file cut short is set aside`() = runTest {
        val directory = java.nio.file.Files.createTempDirectory("hearth").toFile()
        try {
            val store = personaStore(ListDataProvider.personas(directory))
            store.load()
            store.save(PersonaDraft("Travel planner", "Plan trips.", ModelId("m"), ThinkingLevel.LOW))

            val again = personaStore(ListDataProvider.personas(directory)).also { it.load() }
            assertEquals(store.items.value, again.items.value)

            java.io.File(directory, "Personas/personas.json").writeText("[{\"name\":")
            val broken = personaStore(ListDataProvider.personas(directory)).also { it.load() }
            assertTrue(broken.items.value.isEmpty())
            assertTrue(java.io.File(directory, "Personas/personas.json.corrupt").isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    private companion object {
        const val NOW = 1_800_000_000_000
    }
}
