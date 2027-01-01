package app.hearth.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import app.hearth.R
import app.hearth.designsystem.HearthCard
import app.hearth.designsystem.HearthIconButton
import app.hearth.designsystem.HearthPageRow
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.SavedItemRefusal
import app.hearth.domain.SavedName
import app.hearth.shared.ConfirmDeletionDialog

// The page of the settings that keeps a list of named things, drawn once for the saved prompts and the personas: the
// fields that add one or change the one tapped, and beneath them the list.

/** The words of a list page, each already in the user's language. */
internal class SavedListWords(
    val nameLabel: String,
    val namePlaceholder: String,
    val textLabel: String,
    val textPlaceholder: String,
    /** What the button that keeps a new one says; one being changed is kept with "Save changes". */
    val add: String,
    /** What is said beneath the fields. */
    val help: String,
    val none: String,
    /** What is said beneath the list. */
    val listFooter: String,
)

/** One of the list as its row shows it. */
internal class SavedListRow<Id>(
    val id: Id,
    val name: String,
    /** What it holds, of which two lines are shown. */
    val detail: String,
    /** The small print beneath; empty for none. */
    val caption: String = "",
    /** What a screen reader says after the name. */
    val spoken: String,
)

/** What a list page does: the editor's actions, handed over without its types. */
internal class SavedListActions<Id>(
    val onName: (String) -> Unit,
    val onText: (String) -> Unit,
    val onSave: () -> Unit,
    val onCancel: () -> Unit,
    val onEdit: (Id) -> Unit,
    val onDelete: (Id) -> Unit,
)

/** The actions of a list page, taken from its editor. */
internal fun <Id, Extra> SavedListEditor<Id, *, Extra>.actions() = SavedListActions<Id>(
    onName = { name -> draftAction { it.copy(name = name) } },
    onText = { text -> draftAction { it.copy(text = text) } },
    onSave = ::saveAction,
    onCancel = ::cancelAction,
    onEdit = ::editAction,
    onDelete = ::deleteAction,
)

/**
 * A list page: a card of fields with the button that keeps what they hold, and a card of what is saved, each row
 * tapped to change it and with a button that deletes it once that is confirmed.
 *
 * @param extraFields What the page asks for beside the name and the text, drawn after them.
 */
@Composable
internal fun <Id> SavedListPage(
    words: SavedListWords,
    state: ListEditorState<Id, *>,
    rows: List<SavedListRow<Id>>,
    actions: SavedListActions<Id>,
    /** What went wrong with the last keeping or deleting; `null` while nothing has. */
    problem: String? = null,
    extraFields: @Composable ColumnScope.() -> Unit = {},
) {
    var deleting by remember { mutableStateOf<SavedListRow<Id>?>(null) }
    HearthCard(footer = words.help) {
        OutlinedTextField(
            value = state.name,
            onValueChange = actions.onName,
            label = { Text(words.nameLabel) },
            placeholder = { Text(words.namePlaceholder) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = state.text,
            onValueChange = actions.onText,
            label = { Text(words.textLabel) },
            placeholder = { Text(words.textPlaceholder) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            minLines = 3,
            maxLines = 10,
            modifier = Modifier.fillMaxWidth(),
        )
        extraFields()
        problem?.let { ProblemLine(it) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = actions.onSave, enabled = state.canSave) {
                Text(if (state.editingId == null) words.add else stringResource(R.string.saved_list_save_changes))
            }
            if (state.editingId != null) TextButton(onClick = actions.onCancel) { Text(stringResource(R.string.settings_cancel)) }
        }
    }
    HearthCard(footer = words.listFooter) {
        if (rows.isEmpty()) Text(words.none, color = HearthTheme.colors.mute, style = HearthTheme.type.callout)
        rows.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider(color = HearthTheme.colors.line)
            SavedListRowView(row, onEdit = { actions.onEdit(row.id) }, onDelete = { deleting = row })
        }
    }
    deleting?.let { row ->
        ConfirmDeletionDialog(
            title = stringResource(R.string.saved_list_delete_question, row.name),
            message = stringResource(R.string.saved_list_delete_message),
            confirmLabel = stringResource(R.string.common_delete),
            onDismiss = { deleting = null },
            onConfirm = { actions.onDelete(row.id) },
        )
    }
}

/** One saved thing: tapped to put it in the fields, with the button that deletes it at its end. */
@Composable
private fun <Id> SavedListRowView(row: SavedListRow<Id>, onEdit: () -> Unit, onDelete: () -> Unit) {
    val colors = HearthTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            HearthPageRow(description = stringResource(R.string.saved_list_row, row.name, row.spoken), onClick = onEdit) {
                Column(Modifier.weight(1f).padding(vertical = HearthTheme.spacing.xs)) {
                    Text(row.name, color = colors.ink, style = HearthTheme.type.subhead)
                    Text(row.detail, color = colors.mute, style = HearthTheme.type.footnoteSnug, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (row.caption.isNotEmpty()) {
                        Text(row.caption, color = colors.mute, style = HearthTheme.type.caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        HearthIconButton(Icons.Outlined.DeleteOutline, stringResource(R.string.saved_list_delete, row.name), tint = colors.mute, onClick = onDelete)
    }
}

/** The words for why something was not kept, from the strings its page has for each reason. */
internal class RefusalWords(
    val emptyName: Int,
    val emptyText: Int,
    /** Takes the most characters the text may hold. */
    val textTooLong: Int,
    val duplicateName: Int,
    /** Takes the most the list may hold. */
    val full: Int,
    val notStored: Int,
    val notDeleted: Int,
)

/** What went wrong on a list page, in the user's language; `null` while nothing has. */
@Composable
internal fun ListEditorState<*, *>.problem(words: RefusalWords, maximumCount: Int, maximumTextLength: Int): String? = when (refusal) {
    SavedItemRefusal.EMPTY_NAME -> stringResource(words.emptyName)
    SavedItemRefusal.NAME_TOO_LONG -> pluralStringResource(R.plurals.saved_list_name_too_long, SavedName.MAXIMUM_LENGTH, SavedName.MAXIMUM_LENGTH)
    SavedItemRefusal.EMPTY_TEXT -> stringResource(words.emptyText)
    SavedItemRefusal.TEXT_TOO_LONG -> pluralStringResource(words.textTooLong, maximumTextLength, maximumTextLength)
    SavedItemRefusal.DUPLICATE_NAME -> stringResource(words.duplicateName)
    SavedItemRefusal.FULL -> pluralStringResource(words.full, maximumCount, maximumCount)
    SavedItemRefusal.NOT_STORED -> stringResource(words.notStored)
    null -> if (hasDeleteFailed) stringResource(words.notDeleted) else null
}
