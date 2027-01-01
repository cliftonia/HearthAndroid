package app.hearth.settings

import app.hearth.domain.ChatModel
import app.hearth.domain.ModelId
import app.hearth.domain.PersonaDraft
import app.hearth.domain.PersonaId
import app.hearth.domain.SavedItemOutcome
import app.hearth.domain.SavedItemRefusal
import app.hearth.domain.ThinkingLevel
import app.hearth.domain.save
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The saved prompts page and the personas page of the settings, which share one set of fields over one kind of store. */
@OptIn(ExperimentalCoroutinesApi::class)
class SavedListsTests {
    private fun <T> SavedItemOutcome<T>.item(): T = (this as SavedItemOutcome.Saved).item

    // Saved prompts

    @Test
    fun `a prompt written on the page is added and the fields are emptied`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        val editor = fixture.subject.promptEditor
        assertFalse(editor.state.value.canSave)

        editor.draftAction { it.copy(name = "Summarise ", text = "Summarise this in three points.") }
        assertTrue(editor.state.value.canSave)
        editor.saveAction()

        assertEquals(listOf("Summarise"), fixture.promptStore.items.value.map { it.name })
        assertTrue(editor.state.value.name.isEmpty() && editor.state.value.text.isEmpty())
        assertNull(editor.state.value.refusal)
    }

    @Test
    fun `a tapped prompt is changed in place, and Cancel leaves it as it was`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        val editor = fixture.subject.promptEditor
        val prompt = fixture.promptStore.save("Summarise", "Summarise this.").item()

        editor.editAction(prompt.id)
        assertEquals("Summarise this.", editor.state.value.text)
        editor.draftAction { it.copy(text = "Never kept") }
        editor.cancelAction()
        assertEquals("Summarise this.", fixture.promptStore.items.value.first().text)

        editor.editAction(prompt.id)
        editor.draftAction { it.copy(text = "Summarise this in three points.") }
        editor.saveAction()

        assertEquals(listOf(prompt.id), fixture.promptStore.items.value.map { it.id })
        assertEquals("Summarise this in three points.", fixture.promptStore.items.value.first().text)
        assertNull(editor.state.value.editingId)
    }

    @Test
    fun `a name already taken is said, and what was written stays in the fields until it is changed`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        val editor = fixture.subject.promptEditor
        fixture.promptStore.save("Summarise", "Summarise this.")

        editor.draftAction { it.copy(name = "summarise", text = "Another way.") }
        editor.saveAction()

        assertEquals(SavedItemRefusal.DUPLICATE_NAME, editor.state.value.refusal)
        assertEquals("Another way.", editor.state.value.text)
        assertEquals(1, fixture.promptStore.items.value.size)

        editor.draftAction { it.copy(name = "Shorten") }
        assertNull(editor.state.value.refusal)
    }

    @Test
    fun `deleting the prompt being changed removes it and empties the fields`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        val editor = fixture.subject.promptEditor
        val prompt = fixture.promptStore.save("Summarise", "Summarise this.").item()
        editor.editAction(prompt.id)

        editor.deleteAction(prompt.id)

        assertTrue(fixture.promptStore.items.value.isEmpty())
        assertNull(editor.state.value.editingId)
        assertTrue(editor.state.value.name.isEmpty())
    }

    @Test
    fun `a prompt that cannot be written or deleted is said, and the list stays as it was`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        val editor = fixture.subject.promptEditor
        val prompt = fixture.promptStore.save("Summarise", "Summarise this.").item()
        fixture.failsSavedLists = true

        editor.draftAction { it.copy(name = "Shorten", text = "Shorten this.") }
        editor.saveAction()
        assertEquals(SavedItemRefusal.NOT_STORED, editor.state.value.refusal)
        assertEquals("Shorten", editor.state.value.name)

        editor.deleteAction(prompt.id)
        assertTrue(editor.state.value.hasDeleteFailed)
        assertNull(editor.state.value.refusal)
        assertEquals(listOf(prompt.id), fixture.promptStore.items.value.map { it.id })
    }

    // Personas

    @Test
    fun `a persona written on the page is added with the model and effort it prefers, and the fields are emptied`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        val editor = fixture.subject.personaEditor
        val model = ModelId("thinker:latest")

        editor.draftAction { it.copy(name = "Code reviewer", text = "Review code for bugs first.") }
        editor.draftAction { it.copy(extra = PersonaPreferences(model, ThinkingLevel.HIGH)) }
        editor.saveAction()

        val persona = fixture.personaStore.items.value.single()
        assertEquals("Code reviewer", persona.name)
        assertEquals(model, persona.modelId)
        assertEquals(ThinkingLevel.HIGH, persona.thinkingLevel)
        assertEquals(ListEditorState<PersonaId, PersonaPreferences>(extra = PersonaPreferences()), editor.state.value)
    }

    @Test
    fun `a tapped persona is changed in place, its preferences among the fields, and Cancel leaves it as it was`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        val editor = fixture.subject.personaEditor
        val model = ModelId("thinker:latest")
        val persona = fixture.personaStore.save(PersonaDraft("Code reviewer", "Review code.", model, ThinkingLevel.HIGH)).item()

        editor.editAction(persona.id)
        assertEquals(PersonaPreferences(model, ThinkingLevel.HIGH), editor.state.value.extra)
        editor.draftAction { it.copy(extra = PersonaPreferences()) }
        editor.cancelAction()
        assertEquals(model, fixture.personaStore.items.value.single().modelId)

        editor.editAction(persona.id)
        editor.draftAction { it.copy(extra = it.extra.copy(thinkingLevel = null)) }
        editor.saveAction()

        val changed = fixture.personaStore.items.value.single()
        assertEquals(persona.id, changed.id)
        assertEquals(model, changed.modelId)
        assertNull(changed.thinkingLevel)
    }

    @Test
    fun `a preferred model the server no longer offers stays among the choices, first and marked`() {
        val local = ChatModel(ModelId("local:latest"))
        val cloud = ChatModel(ModelId("cloud:latest"), isCloud = true)
        val gone = ModelId("gone:latest")

        // The server's own models come before the cloud's, as in the chat's model sheet.
        assertEquals(
            listOf(PersonaModelChoice(local, isOffered = true), PersonaModelChoice(cloud, isOffered = true)),
            personaModelChoices(listOf(cloud, local), cloud.id),
        )
        val choices = personaModelChoices(listOf(local), gone)
        assertEquals(listOf(gone to false, local.id to true), choices.map { it.model.id to it.isOffered })
    }

    // Pages and erasing

    @Test
    fun `the pages open from the list and go back to it`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)

        fixture.subject.promptsAction()
        assertEquals(SettingsPageKind.PROMPTS, fixture.subject.page.value)
        fixture.subject.backAction()
        fixture.subject.personasAction()
        assertEquals(SettingsPageKind.PERSONAS, fixture.subject.page.value)
        fixture.subject.backAction()

        assertEquals(SettingsPageKind.MAIN, fixture.subject.page.value)
    }

    @Test
    fun `the tour's row asks for the tour and leaves the settings where they are`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)

        fixture.subject.tourAction()

        assertEquals(listOf("asked for the tour"), fixture.events)
        assertEquals(SettingsPageKind.MAIN, fixture.subject.page.value)
    }

    @Test
    fun `erasing everything takes the saved prompts and the personas too`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        fixture.promptStore.save("Summarise", "Summarise this.")
        fixture.personaStore.save(PersonaDraft("Planner", "Plan trips."))

        fixture.subject.eraseAction()
        advanceUntilIdle()

        assertTrue(fixture.promptStore.items.value.isEmpty())
        assertTrue(fixture.personaStore.items.value.isEmpty())
    }
}
