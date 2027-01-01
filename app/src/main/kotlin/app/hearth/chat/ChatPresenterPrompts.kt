package app.hearth.chat

import app.hearth.domain.PromptBlanks
import app.hearth.domain.PromptId
import app.hearth.domain.PromptMatcher
import app.hearth.domain.SavedPrompt
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

// Saved prompts in the composer: the menu a slash opens, and the blanks a chosen prompt asks for.

/** A chosen prompt that has blanks to ask for before it is written into the composer. */
data class PromptBlanksRequest(
    /** The prompt's text, its blanks still in it. */
    val text: String,
    /** The blanks to ask for, in the order they first appear. */
    val names: List<String>,
)

/** The saved prompts, newest first. */
val ChatPresenter.prompts: StateFlow<List<SavedPrompt>>
    get() = dependencies.promptStore.items

/**
 * The prompts the composer offers for what is written in it: those a draft that begins with a slash asks for, and
 * none while the blanks of one already chosen are being asked for.
 */
fun ChatViewModel.promptMatches(prompts: List<SavedPrompt>): List<SavedPrompt> =
    if (promptBlanks == null) PromptMatcher.matches(draft, prompts) else emptyList()

/**
 * Whether the composer says there are no saved prompts yet: only for a slash alone, so that a slash typed for another
 * reason is left in peace once a second letter follows it.
 */
fun ChatViewModel.isPromptHintShown(prompts: List<SavedPrompt>): Boolean = draft == PromptMatcher.TRIGGER.toString() && prompts.isEmpty()

/** Enter on a keyboard plugged into the phone: takes the first prompt on offer while there is one, and otherwise sends. */
fun ChatPresenter.returnAction() {
    val first = state.value.promptMatches(prompts.value).firstOrNull()
    if (first != null) choosePromptAction(first.id) else sendAction()
}

/**
 * Chooses a saved prompt. One with no blanks to ask for takes the place of what was written at once; one with blanks
 * asks for them first, and what was written stays until they are filled in.
 */
fun ChatPresenter.choosePromptAction(id: PromptId) {
    val prompt = prompts.value.firstOrNull { it.id == id } ?: return
    val names = PromptBlanks.names(prompt.text)
    if (names.isEmpty()) write(prompt.text, emptyMap()) else state.update { it.copy(promptBlanks = PromptBlanksRequest(prompt.text, names)) }
}

/** Writes the prompt whose blanks were asked for into the composer, each blank filled with what was typed for it, trimmed. */
fun ChatPresenter.insertPromptBlanksAction(values: Map<String, String>) {
    val request = state.value.promptBlanks ?: return
    write(request.text, values.mapValues { it.value.trim() })
}

/** Closes the sheet that asks for the blanks, leaving what was written as it was. */
fun ChatPresenter.cancelPromptBlanksAction() = state.update { it.copy(promptBlanks = null) }

/**
 * Puts a prompt in the composer with its blanks filled. The date and the time are the moment's own; the clipboard is
 * read only for a prompt that asks for it.
 */
private fun ChatPresenter.write(text: String, values: Map<String, String>) {
    val clipboard = if (PromptBlanks.usesClipboard(text)) dependencies.readClipboard() else ""
    val filled = PromptBlanks.filling(text, values, PromptBlanks.BuiltIns.at(now(), clipboard))
    state.update { it.copy(draft = filled, promptBlanks = null, insertedDraftCount = it.insertedDraftCount + 1) }
}
