package app.hearth.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.domain.PromptRules

private val promptRefusalWords = RefusalWords(
    emptyName = R.string.prompts_name_missing,
    emptyText = R.string.prompts_text_missing,
    textTooLong = R.plurals.prompts_text_too_long,
    duplicateName = R.string.prompts_name_taken,
    full = R.plurals.prompts_full,
    notStored = R.string.prompts_not_saved,
    notDeleted = R.string.prompts_not_deleted,
)

/** The saved prompts: two fields that add one or change the one tapped, and the list of them. */
@Composable
internal fun PromptsPage(editor: PromptEditor) {
    val state by editor.state.collectAsStateWithLifecycle()
    val prompts by editor.items.collectAsStateWithLifecycle()
    val words = SavedListWords(
        nameLabel = stringResource(R.string.saved_list_name),
        namePlaceholder = stringResource(R.string.prompts_name_placeholder),
        textLabel = stringResource(R.string.prompts_text),
        textPlaceholder = stringResource(R.string.prompts_text_placeholder),
        add = stringResource(R.string.prompts_add),
        help = stringResource(R.string.prompts_footer) + " " + stringResource(R.string.prompts_blanks_help),
        none = stringResource(R.string.prompts_empty),
        listFooter = pluralStringResource(R.plurals.prompts_list_footer, PromptRules.MAXIMUM_COUNT, PromptRules.MAXIMUM_COUNT),
    )
    val problem = state.problem(promptRefusalWords, PromptRules.MAXIMUM_COUNT, PromptRules.MAXIMUM_TEXT_LENGTH)
    val rows = prompts.map { SavedListRow(it.id, it.name, detail = it.text, spoken = it.firstLine) }
    SavedListPage(words, state, rows, editor.actions(), problem)
}
