package app.hearth.project

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hearth.R
import app.hearth.designsystem.HearthCard
import app.hearth.designsystem.HearthIconButton
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.FileRefusalKind
import app.hearth.domain.MeaningIndexProgress
import app.hearth.domain.ProjectDocument
import app.hearth.integrations.FileRefusal
import java.text.NumberFormat
import java.util.Locale

// The project sheet's reference files: the card that lists them, and what is said of files that were not taken in.

/** How many files that were not taken in are named, before the rest are only counted. */
internal const val NAMED_REFUSAL_COUNT = 5

/**
 * The files, each with how much is in it and a button that takes it off, and the row that adds more. Where the files
 * are read for searching by meaning, each says how far its reading has come.
 */
@Composable
internal fun ProjectFilesCard(
    viewModel: ProjectViewModel,
    progress: Map<String, MeaningIndexProgress>,
    onAdd: () -> Unit,
    onRemove: (String) -> Unit,
) {
    val colors = HearthTheme.colors
    val documents = viewModel.documents
    val title = if (documents.isEmpty()) stringResource(R.string.project_files) else stringResource(R.string.project_files_count, documents.size)
    HearthCard(title, stringResource(R.string.project_files_footer)) {
        if (documents.isEmpty()) Text(stringResource(R.string.project_no_files), color = colors.mute, style = HearthTheme.type.callout)
        documents.forEach { document -> FileRow(document, viewModel.readingState(document, progress)) { onRemove(document.id) } }
        if (viewModel.isTooLargeToSync) {
            Text(stringResource(R.string.project_files_too_large), color = colors.mute, style = HearthTheme.type.captionSnug)
        }
        Row(
            Modifier
                .fillMaxWidth()
                .clip(HearthTheme.shapes.control)
                .clickable(role = Role.Button, onClick = onAdd)
                .heightIn(min = HearthTheme.sizes.touchTarget),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.l),
        ) {
            if (viewModel.isAddingFiles) {
                ReadingFilesSpinner()
            } else {
                Icon(Icons.Outlined.Add, null, tint = colors.pine, modifier = Modifier.size(HearthTheme.sizes.iconS))
            }
            Text(stringResource(R.string.project_add_files), color = colors.pine, style = HearthTheme.type.subhead)
        }
    }
}

/** Turns while files that were picked are being read, in place of the plus, and says so to whoever cannot see it. */
@Composable
private fun ReadingFilesSpinner() {
    val description = stringResource(R.string.project_files_reading)
    CircularProgressIndicator(
        Modifier.size(HearthTheme.sizes.iconS).semantics { contentDescription = description },
        color = HearthTheme.colors.pine,
        strokeWidth = 2.dp,
    )
}

/** One file: its name, and under it how much is in it and how its reading stands. */
@Composable
private fun FileRow(document: ProjectDocument, reading: FileReadingState?, onRemove: () -> Unit) {
    val colors = HearthTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.l)) {
        Icon(Icons.Outlined.Description, null, tint = colors.pine, modifier = Modifier.size(HearthTheme.sizes.iconS))
        Column(Modifier.weight(1f)) {
            Text(document.name, color = colors.ink, style = HearthTheme.type.subhead, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(fileDetail(document, reading), color = colors.mute, style = HearthTheme.type.captionSnug, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        HearthIconButton(Icons.Outlined.Close, stringResource(R.string.project_file_remove, document.name), tint = colors.mute, onClick = onRemove)
    }
}

/**
 * How much is in a file, in pages where it has them and words where it has not, and then how its reading stands.
 * Every number is written as the reader's country writes one: "38,838 words".
 */
@Composable
private fun fileDetail(document: ProjectDocument, reading: FileReadingState?): String {
    val locale = LocalConfiguration.current.locales[0]
    val pages = document.pageCount
    val size = if (pages != null) {
        pluralStringResource(R.plurals.project_file_pages, pages, groupedCount(pages, locale))
    } else {
        pluralStringResource(R.plurals.project_file_words, document.wordCount, groupedCount(document.wordCount, locale))
    }
    val state = when (reading) {
        null -> return size
        FileReadingState.Waiting -> stringResource(R.string.project_file_waiting)
        is FileReadingState.Reading ->
            stringResource(R.string.project_file_reading, groupedCount(reading.read, locale), groupedCount(reading.total, locale))
        FileReadingState.Ready -> stringResource(R.string.project_file_ready)
    }
    return stringResource(R.string.project_file_detail, size, state)
}

/** A count as the given country writes a number, its thousands set apart. */
internal fun groupedCount(count: Int, locale: Locale): String = NumberFormat.getIntegerInstance(locale).format(count)

/** Says which of the files just picked were not added, and why: the first few by name, the rest by their number. */
@Composable
internal fun FileRefusalDialog(refusals: List<FileRefusal>, onDismiss: () -> Unit) {
    val lines = refusals.take(NAMED_REFUSAL_COUNT).map { refusalLine(it) }
    val more = refusals.size - NAMED_REFUSAL_COUNT
    val text = if (more > 0) lines + stringResource(R.string.project_files_refused_more, more) else lines
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.project_files_refused_title)) },
        text = { Text(text.joinToString("\n")) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_ok)) } },
    )
}

@Composable
private fun refusalLine(refusal: FileRefusal): String = stringResource(
    when (refusal.kind) {
        FileRefusalKind.UNREADABLE -> R.string.project_file_refused_unreadable
        FileRefusalKind.NOT_TEXT -> R.string.project_file_refused_not_text
        FileRefusalKind.SCANNED -> R.string.project_file_refused_scanned
        FileRefusalKind.EMPTY -> R.string.project_file_refused_empty
        FileRefusalKind.TOO_LONG -> R.string.project_file_refused_too_long
    },
    refusal.name,
)
