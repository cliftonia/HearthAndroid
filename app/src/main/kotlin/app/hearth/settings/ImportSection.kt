package app.hearth.settings

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HearthCard
import app.hearth.designsystem.HearthPageRow
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.ChatGptImport
import app.hearth.domain.ChatImportErrorKind
import app.hearth.domain.ChatImportOutcome
import app.hearth.integrations.ChatImportFiles
import app.hearth.shared.Outcome

/**
 * Bringing chats in from a ChatGPT data export, just above erasing: the row puts up the phone's file picker, and how
 * the import went is said beneath it. While a file is being read the row shows a spinner and cannot be used.
 */
@Composable
internal fun ImportSection(importer: ChatImporter) {
    val status by importer.status.collectAsStateWithLifecycle()
    val isChecking = status == Outcome.Checking
    val colors = HearthTheme.colors
    // Closing the picker without choosing gives no file, and nothing is done.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { importer.importAction(it.toString()) } }
    val title = stringResource(R.string.import_chatgpt)
    val detail = stringResource(R.string.import_chatgpt_detail)
    val description = listOfNotNull(title, stringResource(R.string.import_working).takeIf { isChecking }, detail).joinToString(", ")
    HearthCard(footer = stringResource(R.string.import_footer)) {
        HearthPageRow(
            description,
            onClick = {
                try {
                    picker.launch(ChatImportFiles.TYPES)
                } catch (_: ActivityNotFoundException) {
                    importer.pickerUnavailableAction()
                }
            },
            enabled = !isChecking,
        ) {
            Column(Modifier.weight(1f).padding(vertical = HearthTheme.spacing.xs)) {
                Text(title, color = if (isChecking) colors.mute else colors.ink, style = HearthTheme.type.subhead)
                Text(detail, color = colors.mute, style = HearthTheme.type.footnoteSnug)
            }
            RowSpinner(isChecking)
        }
        OutcomeLine(status, succeeded = { importSummary(it) }, failed = { importProblem(it) })
    }
}

/**
 * How an import went, in a sentence for each thing worth saying: how many chats came in, and, only where there were
 * any, how many were already here, how many could not be read, and that more are left in the file.
 */
@Composable
private fun importSummary(outcome: ChatImportOutcome): String = listOfNotNull(
    pluralStringResource(R.plurals.import_imported, outcome.importedCount, outcome.importedCount),
    outcome.alreadyHereCount.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.import_already_here, it, it) },
    outcome.unreadableCount.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.import_unreadable, it, it) },
    ChatGptImport.MAXIMUM_CONVERSATIONS.takeIf { outcome.isCapped }?.let { pluralStringResource(R.plurals.import_capped, it, it) },
).joinToString(" ")

/** Why an import failed, in plain words. */
@Composable
private fun importProblem(kind: ChatImportErrorKind): String = stringResource(
    when (kind) {
        ChatImportErrorKind.UNREADABLE_FILE -> R.string.import_unreadable_file
        ChatImportErrorKind.FILE_TOO_LARGE -> R.string.import_file_too_large
        ChatImportErrorKind.NOT_AN_EXPORT -> R.string.import_not_an_export
        ChatImportErrorKind.SAVE_FAILED -> R.string.import_save_failed
    },
)
