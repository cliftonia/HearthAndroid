package app.hearth.settings

import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.chat.title
import app.hearth.designsystem.HearthDropdownField
import app.hearth.domain.ChatModel
import app.hearth.domain.ModelGrouper
import app.hearth.domain.ModelId
import app.hearth.domain.Persona
import app.hearth.domain.PersonaRules
import app.hearth.domain.ThinkingLevel
import app.hearth.shared.customProviderName
import app.hearth.shared.modelLabels

private val personaRefusalWords = RefusalWords(
    emptyName = R.string.personas_name_missing,
    emptyText = R.string.personas_instructions_missing,
    textTooLong = R.plurals.personas_instructions_too_long,
    duplicateName = R.string.personas_name_taken,
    full = R.plurals.personas_full,
    notStored = R.string.personas_not_saved,
    notDeleted = R.string.personas_not_deleted,
)

/** A model a persona may prefer, and whether the server still offers it. */
internal data class PersonaModelChoice(val model: ChatModel, val isOffered: Boolean)

/**
 * The models a persona may prefer: those the server offers, its own first and then the cloud's, then each cloud provider's. A preferred model the
 * server no longer offers is kept before them, so that opening a persona does not quietly drop what it prefers.
 */
internal fun personaModelChoices(models: List<ChatModel>, preferred: ModelId?): List<PersonaModelChoice> {
    val offered = ModelGrouper.groups(models).flatMap { it.models }.map { PersonaModelChoice(it, isOffered = true) }
    val missing = preferred?.takeIf { id -> models.none { it.id == id } }?.let { PersonaModelChoice(ChatModel(id = it), isOffered = false) }
    return listOfNotNull(missing) + offered
}

/** The personas: fields that add one or change the one tapped, the model and effort it prefers, and the list of them. */
@Composable
internal fun PersonasPage(presenter: SettingsPresenter) {
    val editor = presenter.personaEditor
    val state by editor.state.collectAsStateWithLifecycle()
    val personas by editor.items.collectAsStateWithLifecycle()
    val models by presenter.models.collectAsStateWithLifecycle()
    val words = SavedListWords(
        nameLabel = stringResource(R.string.saved_list_name),
        namePlaceholder = stringResource(R.string.personas_name_placeholder),
        textLabel = stringResource(R.string.personas_instructions),
        textPlaceholder = stringResource(R.string.personas_instructions_placeholder),
        add = stringResource(R.string.personas_add),
        help = stringResource(R.string.personas_footer),
        none = stringResource(R.string.personas_empty),
        listFooter = pluralStringResource(R.plurals.personas_list_footer, PersonaRules.MAXIMUM_COUNT, PersonaRules.MAXIMUM_COUNT),
    )
    val problem = state.problem(personaRefusalWords, PersonaRules.MAXIMUM_COUNT, PersonaRules.MAXIMUM_INSTRUCTIONS_LENGTH)
    val rows = personas.map { persona ->
        val preferences = persona.preferencesWords()
        SavedListRow(
            persona.id,
            persona.name,
            detail = persona.instructions,
            caption = preferences,
            spoken = listOf(persona.firstLine, preferences).filter { it.isNotEmpty() }.joinToString(", "),
        )
    }
    SavedListPage(words, state, rows, editor.actions(), problem) {
        val labels = modelLabels(models, customProviderName(presenter.cloudProviderStore))
        ModelPreferenceField(personaModelChoices(models, state.extra.modelId), state.extra.modelId, labels) { id ->
            editor.draftAction { it.copy(extra = it.extra.copy(modelId = id)) }
        }
        EffortPreferenceField(state.extra.thinkingLevel) { level ->
            editor.draftAction { it.copy(extra = it.extra.copy(thinkingLevel = level)) }
        }
    }
}

/** The model and the effort a persona prefers, as its row says them: "Name · High", either alone, or nothing. */
@Composable
private fun Persona.preferencesWords(): String =
    listOfNotNull(modelId?.let { ChatModel(id = it).displayName }, thinkingLevel?.title()).joinToString(" · ")

/** What a model the persona may prefer is called; one the server no longer offers says so. */
@Composable
private fun PersonaModelChoice.title(labels: Map<ModelId, String>): String =
    if (isOffered) labels[model.id] ?: model.displayName else stringResource(R.string.personas_model_unavailable, model.displayName)

/** The model a chat is switched to when the persona is chosen, or no preference. */
@Composable
private fun ModelPreferenceField(choices: List<PersonaModelChoice>, chosen: ModelId?, labels: Map<ModelId, String>, onChoose: (ModelId?) -> Unit) {
    val none = stringResource(R.string.personas_no_preference)
    val value = choices.firstOrNull { it.model.id == chosen }?.title(labels) ?: none
    HearthDropdownField(label = stringResource(R.string.personas_model), value = value) { close ->
        PreferenceItem(none) {
            onChoose(null)
            close()
        }
        choices.forEach { choice ->
            PreferenceItem(choice.title(labels)) {
                onChoose(choice.model.id)
                close()
            }
        }
    }
}

/** How hard the model is to think in a chat that uses the persona, or no preference. */
@Composable
private fun EffortPreferenceField(chosen: ThinkingLevel?, onChoose: (ThinkingLevel?) -> Unit) {
    val none = stringResource(R.string.personas_no_preference)
    HearthDropdownField(label = stringResource(R.string.personas_effort), value = chosen?.title() ?: none) { close ->
        PreferenceItem(none) {
            onChoose(null)
            close()
        }
        ThinkingLevel.entries.forEach { level ->
            PreferenceItem(level.title()) {
                onChoose(level)
                close()
            }
        }
    }
}

@Composable
private fun PreferenceItem(title: String, onClick: () -> Unit) = DropdownMenuItem(text = { Text(title) }, onClick = onClick)
