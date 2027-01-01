package app.hearth.chat

import app.hearth.domain.ChatModel
import app.hearth.domain.ChatPersona
import app.hearth.domain.EffortChoiceKind
import app.hearth.domain.ModelId
import app.hearth.domain.Persona
import app.hearth.domain.PersonaDraft
import app.hearth.domain.SavedItemOutcome
import app.hearth.domain.ServerSettings
import app.hearth.domain.ThinkingLevel
import app.hearth.domain.save
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The persona of a chat: chosen before its first message, kept as a copy, and its model and effort for that chat alone. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatPersonaTests {
    private val plain = ChatModel(ModelId("plain:latest"))
    private val thinker = ChatModel(ModelId("thinker:latest"), canThink = true)
    private val settings = ServerSettings(ollamaAddress = "chat.example", isFollowUpsEnabled = false)

    /** The chat on a new chat, over a server that offers two models, with two personas saved. */
    private class Opened(val fixture: ChatPresenterFixture, val reviewer: Persona, val planner: Persona) {
        val subject get() = fixture.subject
        val state get() = fixture.subject.viewModel.value
    }

    private suspend fun TestScope.opened(): Opened {
        val fixture = ChatPresenterFixture(this, settings, model = plain, models = listOf(plain, thinker))
        fixture.load()
        val reviewer = fixture.personaStore.save(PersonaDraft("Code reviewer", "Review code for bugs first.", thinker.id, ThinkingLevel.HIGH))
        // Its model is one the server does not offer.
        val planner = fixture.personaStore.save(PersonaDraft("Travel planner", "Plan trips day by day.", ModelId("gone:latest"), ThinkingLevel.LOW))
        return Opened(fixture, (reviewer as SavedItemOutcome.Saved).item, (planner as SavedItemOutcome.Saved).item)
    }

    @Test
    fun `choosing a persona in a new chat gives it the copy, the model and the effort`() = runTest {
        val chat = opened()
        assertTrue(chat.state.offersPersonas(chat.fixture.personaStore.items.value))

        chat.subject.choosePersonaAction(chat.reviewer.id)

        assertEquals(ChatPersona("Code reviewer", "Review code for bugs first."), chat.state.conversation.persona)
        assertTrue(chat.state.isChosen(chat.reviewer) && !chat.state.isChosen(chat.planner))
        assertEquals(thinker, chat.state.selectedModel)
        assertEquals(ThinkingLevel.HIGH, chat.state.thinkingLevel(chat.fixture.settingsStore.settings.value))
        assertEquals(ThinkingLevel.HIGH, chat.subject.turnSettings.thinkingLevel)
    }

    @Test
    fun `a persona's model and effort are for its chat alone, and what is saved for other chats is unchanged`() = runTest {
        val chat = opened()
        val saved = chat.fixture.settingsStore.settings.value

        chat.subject.choosePersonaAction(chat.reviewer.id)
        advanceUntilIdle()
        assertEquals(saved, chat.fixture.settingsStore.settings.value)
        assertTrue(saved.defaultModelId != thinker.id && saved.thinkingLevel == ThinkingLevel.MEDIUM)

        chat.subject.newChatAction()
        assertEquals(ThinkingLevel.MEDIUM, chat.state.thinkingLevel(chat.fixture.settingsStore.settings.value))
    }

    @Test
    fun `a preferred model the server does not offer leaves the model as it was, and the effort with it when it cannot think`() = runTest {
        val chat = opened()

        chat.subject.choosePersonaAction(chat.planner.id)

        assertEquals("Travel planner", chat.state.conversation.persona?.name)
        assertEquals(plain, chat.state.selectedModel)
        assertEquals(ThinkingLevel.MEDIUM, chat.state.thinkingLevel(chat.fixture.settingsStore.settings.value))
    }

    @Test
    fun `choosing a level of thought by hand takes the place of the persona's, for this and later chats`() = runTest {
        val chat = opened()
        chat.subject.choosePersonaAction(chat.reviewer.id)

        chat.subject.selectEffortAction(EffortChoiceKind.Thinking(ThinkingLevel.LOW))

        assertNull(chat.state.chatThinkingLevel)
        assertEquals(ThinkingLevel.LOW, chat.fixture.settingsStore.settings.value.thinkingLevel)
        assertEquals(ThinkingLevel.LOW, chat.subject.turnSettings.thinkingLevel)
    }

    @Test
    fun `before the first message the persona can be changed and removed`() = runTest {
        val chat = opened()

        chat.subject.choosePersonaAction(chat.reviewer.id)
        chat.subject.choosePersonaAction(chat.planner.id)
        assertEquals("Travel planner", chat.state.conversation.persona?.name)

        chat.subject.choosePersonaAction(null)
        assertNull(chat.state.conversation.persona)
    }

    @Test
    fun `the chat sends its persona, keeps it once saved, and cannot change it after the first message`() = runTest {
        val chat = opened()
        chat.subject.choosePersonaAction(chat.planner.id)
        chat.subject.draftAction("Three days in Hobart?")

        chat.subject.sendAction()
        advanceUntilIdle()
        chat.subject.choosePersonaAction(chat.reviewer.id)
        chat.subject.choosePersonaAction(null)
        // Changing or deleting the persona afterwards leaves the chat's copy as it was.
        chat.fixture.personaStore.delete(chat.planner.id)
        chat.subject.regenerateAction()
        advanceUntilIdle()

        val block = "For this conversation, take on this role the user has set up, named \"Travel planner\":\nPlan trips day by day."
        val asked = chat.fixture.requests.map { it.messages.first().text }
        assertEquals(2, asked.size)
        assertTrue(asked.all { block in it })
        assertFalse(chat.state.canChoosePersona)
        assertFalse(chat.state.offersPersonas(chat.fixture.personaStore.items.value))
        assertEquals(chat.planner.snapshot, chat.state.conversation.persona)
        assertEquals(chat.planner.snapshot, chat.fixture.conversationStore.conversation(chat.state.conversation.id)?.persona)
    }

    @Test
    fun `a reply in a persona's chat is asked for at the persona's effort`() = runTest {
        val chat = opened()
        chat.subject.choosePersonaAction(chat.reviewer.id)
        chat.subject.draftAction("Review this.")

        chat.subject.sendAction()
        advanceUntilIdle()

        assertEquals(ThinkingLevel.HIGH, chat.fixture.requests.single().thinking)
        assertEquals(thinker, chat.fixture.requests.single().model)
    }

    @Test
    fun `a new chat begins without the last chat's persona`() = runTest {
        val chat = opened()
        chat.subject.choosePersonaAction(chat.reviewer.id)

        chat.subject.newChatAction()

        assertNull(chat.state.conversation.persona)
    }

    @Test
    fun `with no persona saved and none chosen, none is offered`() = runTest {
        val fixture = ChatPresenterFixture(this, settings)

        assertFalse(fixture.subject.viewModel.value.offersPersonas(emptyList()))
    }
}
