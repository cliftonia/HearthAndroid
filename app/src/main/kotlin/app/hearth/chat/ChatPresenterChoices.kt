package app.hearth.chat

import android.util.Log
import app.hearth.domain.ChatModel
import app.hearth.domain.Persona
import app.hearth.domain.PersonaId
import app.hearth.domain.ServerSettings
import app.hearth.domain.ThinkingLevel
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// What a chat is answered with: the model, how hard it thinks, and the persona a new chat is given.

/** Chooses the model for this and later chats. */
fun ChatPresenter.selectModelAction(model: ChatModel) {
    state.update { it.copy(selectedModel = model) }
    updateSettings { it.copy(defaultModelId = model.id) }
}

/** How hard models are asked to think in the chat: as its persona prefers, or else as saved in the settings. */
fun ChatViewModel.thinkingLevel(settings: ServerSettings): ThinkingLevel = chatThinkingLevel ?: settings.thinkingLevel

/** The settings a reply in the open chat is asked for with, which carry the chat's own thinking level. */
internal val ChatPresenter.turnSettings: ServerSettings
    get() = dependencies.settingsStore.settings.value.let { it.copy(thinkingLevel = state.value.thinkingLevel(it)) }

/** Sets how hard a model that reasons should think, for this and later chats. A level a persona asked for gives way. */
fun ChatPresenter.thinkingLevelAction(level: ThinkingLevel) {
    state.update { it.copy(chatThinkingLevel = null) }
    updateSettings { it.copy(thinkingLevel = level) }
}

/** Writes a change to the settings the composer can reach: the model, the thinking level, reading aloud. */
internal fun ChatPresenter.updateSettings(change: (ServerSettings) -> ServerSettings) {
    val changed = change(dependencies.settingsStore.settings.value)
    // Undispatched, so that the change is shown before this returns; only the write waits for the disk.
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            dependencies.settingsStore.update(changed)
        } catch (failure: IOException) {
            Log.e(ChatPresenter.TAG, "Saving the settings failed: ${failure.javaClass.simpleName}")
            state.update { it.copy(error = ErrorViewConfiguration(ErrorKind.SETTINGS_SAVE_FAILED)) }
        }
    }
}

// Persona

/** The personas a chat can be given, newest first. */
val ChatPresenter.personas: StateFlow<List<Persona>>
    get() = dependencies.personaStore.items

/**
 * Whether the chat's persona can still be chosen or removed: only until its first message, like the other
 * conditions a chat starts under.
 */
val ChatViewModel.canChoosePersona: Boolean
    get() = conversation.messages.isEmpty()

/** Whether choosing a persona is offered: in a new chat, with one saved to choose or one chosen to remove. */
fun ChatViewModel.offersPersonas(personas: List<Persona>): Boolean = canChoosePersona && (personas.isNotEmpty() || conversation.persona != null)

/** Whether the chat uses this persona as it now stands. */
fun ChatViewModel.isChosen(persona: Persona): Boolean = conversation.persona == persona.snapshot

/**
 * Gives the chat that has not yet begun a persona, or none with `null`. The chat takes a copy of the persona's name
 * and instructions, and switches to the model and the effort it prefers where the server offers that model and the
 * model chosen can think. Both are for this chat alone: neither the model saved for new chats nor the effort saved
 * for every chat is changed. A chat that has begun keeps what it has.
 */
fun ChatPresenter.choosePersonaAction(id: PersonaId?) {
    if (!state.value.canChoosePersona) return
    if (id == null) {
        state.update { it.copy(conversation = it.conversation.copy(persona = null)) }
        return
    }
    val persona = personas.value.firstOrNull { it.id == id } ?: return
    val preferred = dependencies.modelStore.model(persona.modelId)
    state.update { current ->
        val model = preferred ?: current.selectedModel
        val level = persona.thinkingLevel?.takeIf { model?.canThink == true }
        current.copy(
            conversation = current.conversation.copy(persona = persona.snapshot),
            selectedModel = model,
            // A persona that asks for a level of thought is not researched by a switch left on.
            isResearchMode = current.isResearchMode && level == null,
            chatThinkingLevel = level ?: current.chatThinkingLevel,
        )
    }
}
