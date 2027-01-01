package app.hearth.chat

import android.content.res.Resources
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.hearth.R
import app.hearth.designsystem.HearthSheetHeader
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.CitedPassage
import app.hearth.domain.DocumentSource
import app.hearth.domain.DocumentSourceWording
import app.hearth.domain.singleLine

// The passages of the project's reference files a reply cited, under its words, and a passage opened from them.

/**
 * Finds the passage a reply cited, whole, in its file as the file stands now, or says why it cannot: the file has gone
 * from its project, or no longer has that passage at that place. Finds no file by default.
 */
val LocalCitedPassages = staticCompositionLocalOf<suspend (DocumentSource) -> CitedPassage> { { CitedPassage.FileGone } }

/** The app's words for listing cited passages in a shared chat. */
internal fun fileSourceWording(resources: Resources) = DocumentSourceWording(
    heading = resources.getString(R.string.file_sources_heading_plain),
    place = { source ->
        source.page?.let { resources.getString(R.string.file_source_page, it) } ?: resources.getString(R.string.file_source_passage, source.ordinal)
    },
)

/** Where in its file a cited passage is, as "p. 12" or "passage 3". */
@Composable
private fun place(source: DocumentSource): String =
    source.page?.let { stringResource(R.string.file_source_page, it) } ?: stringResource(R.string.file_source_passage, source.ordinal)

/** The passages of files a reply cited: a heading, and each as its file's name and its place there, which opens it. */
@Composable
internal fun ReplyFilesSection(sources: List<DocumentSource>, modifier: Modifier = Modifier) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    var opened by remember { mutableStateOf<DocumentSource?>(null) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing.s)) {
        Text(stringResource(R.string.file_sources_heading), color = colors.ink, style = HearthTheme.type.reply, modifier = Modifier.semantics { heading() })
        sources.forEach { source ->
            val place = place(source)
            val title = stringResource(R.string.file_source_item, source.name.singleLine, place)
            val label = stringResource(R.string.file_source_spoken, source.number, source.name.singleLine, place)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(HearthTheme.shapes.tile)
                    .clickable(role = Role.Button) { opened = source }
                    .clearAndSetSemantics {
                        contentDescription = label
                        role = Role.Button
                    }
                    .padding(start = spacing.m, top = spacing.xs, bottom = spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(spacing.m),
            ) {
                Text("•", color = colors.ink, style = HearthTheme.type.reply)
                Text(title, color = colors.ink, style = HearthTheme.type.reply.copy(textDecoration = TextDecoration.Underline), modifier = Modifier.weight(1f))
            }
        }
    }
    opened?.let { source -> CitedPassageSheet(source) { opened = null } }
}

/**
 * One cited passage, under its file's name and its place there: the passage cut again from the file as it is kept
 * now, or the words it began with as they were kept with the reply. Those are shown with why: the file has gone from
 * the project, or it is still there and the passage is not found at that place, which is not said to be a file gone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CitedPassageSheet(source: DocumentSource, onDismiss: () -> Unit) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    val find = LocalCitedPassages.current
    // Nothing is shown until the file has been looked in.
    val passage by produceState<CitedPassage?>(null, source) { value = find(source) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
        containerColor = colors.paper,
        // No tint from elevation: the sheet is the same paper as the screen it rises over.
        tonalElevation = 0.dp,
    ) {
        HearthSheetHeader(stringResource(R.string.file_source_item, source.name.singleLine, place(source)))
        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = spacing.screen, end = spacing.screen, bottom = spacing.screen),
            verticalArrangement = Arrangement.spacedBy(spacing.l),
        ) {
            when (val shown = passage) {
                null -> Unit
                is CitedPassage.Whole -> SelectionContainer { Text(shown.text, color = colors.ink, style = HearthTheme.type.reply) }
                CitedPassage.Elsewhere, CitedPassage.FileGone -> {
                    val note = if (shown == CitedPassage.FileGone) R.string.file_source_gone else R.string.file_source_elsewhere
                    Text(source.excerpt, color = colors.ink, style = HearthTheme.type.reply)
                    Text(stringResource(note), color = colors.mute, style = HearthTheme.type.footnote)
                }
            }
        }
    }
}
