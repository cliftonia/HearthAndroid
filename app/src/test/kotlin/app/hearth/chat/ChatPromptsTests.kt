package app.hearth.chat

import app.hearth.domain.PromptBlanks
import app.hearth.domain.SavedItemOutcome
import app.hearth.domain.SavedPrompt
import app.hearth.domain.save
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Saved prompts in the composer: the menu a slash opens, and the blanks a chosen prompt asks for. */
class ChatPromptsTests {
    private suspend fun ChatPresenterFixture.saved(name: String, text: String): SavedPrompt =
        (promptStore.save(name, text) as SavedItemOutcome.Saved).item

    /** The chat over three saved prompts: one plain, one to narrow the list against, one with blanks. */
    private suspend fun TestScope.chat(): ChatPresenterFixture {
        val fixture = ChatPresenterFixture(this)
        fixture.saved("Summarise", "Summarise this in three points.")
        fixture.saved("Translate", "Translate this into French.")
        fixture.saved("Explain", "Explain {{topic}} to {{audience}}, and {{ Topic }} only.")
        return fixture
    }

    private fun ChatPresenterFixture.matches() = subject.viewModel.value.promptMatches(promptStore.items.value).map { it.name }

    private fun ChatPresenterFixture.id(name: String) = promptStore.items.value.first { it.name == name }.id

    @Test
    fun `typing a slash offers the prompts that match, and a space offers none`() = runTest {
        val fixture = chat()

        fixture.subject.draftAction("/tr")
        assertEquals(listOf("Translate"), fixture.matches())

        fixture.subject.draftAction("/tr ")
        assertTrue(fixture.matches().isEmpty())
    }

    @Test
    fun `a slash alone with nothing saved says so, and a second letter stops saying it`() = runTest {
        val fixture = ChatPresenterFixture(this)

        fixture.subject.draftAction("/")
        assertTrue(fixture.subject.viewModel.value.isPromptHintShown(emptyList()))

        fixture.subject.draftAction("/s")
        assertFalse(fixture.subject.viewModel.value.isPromptHintShown(emptyList()))
    }

    @Test
    fun `a slash alone with prompts saved offers them and not the line that says there are none`() = runTest {
        val fixture = chat()

        fixture.subject.draftAction("/")

        assertFalse(fixture.subject.viewModel.value.isPromptHintShown(fixture.promptStore.items.value))
        assertEquals(3, fixture.matches().size)
    }

    @Test
    fun `choosing a prompt replaces what was written with its text and offers nothing more`() = runTest {
        val fixture = chat()
        fixture.subject.draftAction("/sum")

        fixture.subject.choosePromptAction(fixture.id("Summarise"))

        val state = fixture.subject.viewModel.value
        assertEquals("Summarise this in three points.", state.draft)
        assertTrue(fixture.matches().isEmpty())
        // The screen is told that words it did not type are in the field, so that the cursor goes after them.
        assertEquals(1, state.insertedDraftCount)
    }

    @Test
    fun `Enter takes the first prompt on offer, and sends when none is`() = runTest {
        val fixture = chat()
        fixture.subject.draftAction("/sum")

        fixture.subject.returnAction()
        assertEquals("Summarise this in three points.", fixture.subject.viewModel.value.draft)
        assertTrue(fixture.subject.viewModel.value.conversation.messages.isEmpty())
    }

    @Test
    fun `choosing a prompt with blanks asks for them and leaves what was written`() = runTest {
        val fixture = chat()
        fixture.subject.draftAction("/ex")

        fixture.subject.choosePromptAction(fixture.id("Explain"))

        val state = fixture.subject.viewModel.value
        assertEquals(listOf("topic", "audience"), state.promptBlanks?.names)
        assertEquals("/ex", state.draft)
        // The list gives way to the sheet that asks.
        assertTrue(fixture.matches().isEmpty())
    }

    @Test
    fun `Insert writes the prompt with its blanks filled and trimmed, an empty one with nothing`() = runTest {
        val fixture = chat()
        fixture.subject.choosePromptAction(fixture.id("Explain"))

        fixture.subject.insertPromptBlanksAction(mapOf("topic" to "  tides "))

        assertEquals("Explain tides to , and tides only.", fixture.subject.viewModel.value.draft)
        assertNull(fixture.subject.viewModel.value.promptBlanks)
    }

    @Test
    fun `Cancel closes the sheet and leaves what was written`() = runTest {
        val fixture = chat()
        fixture.subject.draftAction("/ex")
        fixture.subject.choosePromptAction(fixture.id("Explain"))

        fixture.subject.cancelPromptBlanksAction()

        assertEquals("/ex", fixture.subject.viewModel.value.draft)
        assertNull(fixture.subject.viewModel.value.promptBlanks)
    }

    @Test
    fun `the date and time are filled in without asking, and the clipboard is not read`() = runTest {
        val fixture = ChatPresenterFixture(this)
        fixture.clipboard = "copied"
        val diary = fixture.saved("Diary", "Diary for {{date}}, {{time}}")
        // The fixture's clock stands at nothing.
        val moment = PromptBlanks.BuiltIns.at(0, clipboard = "")

        fixture.subject.choosePromptAction(diary.id)

        assertNull(fixture.subject.viewModel.value.promptBlanks)
        assertEquals("Diary for ${moment.date}, ${moment.time}", fixture.subject.viewModel.value.draft)
        assertEquals(0, fixture.clipboardReadCount)
    }

    @Test
    fun `the clipboard is read for a prompt that asks for it`() = runTest {
        val fixture = ChatPresenterFixture(this)
        fixture.clipboard = "copied words"
        val tidy = fixture.saved("Tidy", "Tidy this: {{clipboard}}")

        fixture.subject.choosePromptAction(tidy.id)

        assertEquals("Tidy this: copied words", fixture.subject.viewModel.value.draft)
        assertEquals(1, fixture.clipboardReadCount)
    }

    @Test
    fun `another chat does not open on the last chat's unanswered blanks`() = runTest {
        val fixture = chat()
        fixture.subject.choosePromptAction(fixture.id("Explain"))

        fixture.subject.newChatAction()

        assertNull(fixture.subject.viewModel.value.promptBlanks)
    }
}
