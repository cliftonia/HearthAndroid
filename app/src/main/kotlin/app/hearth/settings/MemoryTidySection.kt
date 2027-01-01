package app.hearth.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HearthCard
import app.hearth.designsystem.HearthSheetHeader
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.MemoryTidyPlan
import app.hearth.domain.ServerSettings
import app.hearth.shared.Outcome
import app.hearth.shared.errorMessage

/**
 * The Tidy button of the memory page, with how the last tidying went said beneath it, and the sheet that shows what
 * the model proposes. While the model is being asked the button shows a spinner and cannot be used.
 */
@Composable
internal fun MemoryTidySection(settings: ServerSettings, memoryCount: Int, tidier: MemoryTidier) {
    val status by tidier.status.collectAsStateWithLifecycle()
    val plan by tidier.plan.collectAsStateWithLifecycle()
    if (MemoryTidier.isOffered(settings, memoryCount, status)) {
        val isChecking = status == Outcome.Checking
        val working = stringResource(R.string.memory_tidy_working)
        HearthCard(footer = stringResource(R.string.memory_tidy_footer)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.m)) {
                TextButton(
                    onClick = tidier::tidyAction,
                    enabled = MemoryTidier.canTidy(settings, memoryCount) && !isChecking,
                    modifier = Modifier.semantics { if (isChecking) stateDescription = working },
                ) { Text(stringResource(R.string.memory_tidy)) }
                RowSpinner(isChecking)
            }
            // Only how it ended is said here: while the model is asked, the spinner beside the button says so.
            OutcomeLine(status, succeeded = { tidyEndWords(it) }, failed = { errorMessage(it) })
        }
    }
    plan?.let { MemoryTidySheet(it, onApply = tidier::applyAction, onCancel = tidier::cancelAction) }
}

/** How a tidying that went well ended, in the user's language. */
@Composable
private fun tidyEndWords(end: MemoryTidyEndKind): String = stringResource(
    when (end) {
        MemoryTidyEndKind.NOTHING_TO_TIDY -> R.string.memory_tidy_nothing
        MemoryTidyEndKind.DONE -> R.string.memory_tidy_done
    },
)

/**
 * Shows what tidying would change, for the user to approve: the memories that would go, struck through and marked
 * Removed, the notes that would be added, marked New, and how many stay as they are. Apply makes the change; Cancel,
 * or swiping the sheet away, changes nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MemoryTidySheet(plan: MemoryTidyPlan, onApply: () -> Unit, onCancel: () -> Unit) {
    val spacing = HearthTheme.spacing
    val colors = HearthTheme.colors
    ModalBottomSheet(
        onDismissRequest = onCancel,
        sheetState = rememberModalBottomSheetState(),
        containerColor = colors.paper,
        // No tint from elevation: the sheet is the same paper as the screen it rises over.
        tonalElevation = 0.dp,
    ) {
        HearthSheetHeader(stringResource(R.string.memory_tidy))
        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.screen),
            verticalArrangement = Arrangement.spacedBy(spacing.xl),
        ) {
            plan.removed.forEach { TidyNoteRow(it.text, isRemoved = true) }
            plan.added.forEach { TidyNoteRow(it, isRemoved = false) }
            val unchanged = pluralStringResource(R.plurals.memory_tidy_unchanged, plan.unchangedCount, plan.unchangedCount)
            Text(unchanged, color = colors.mute, style = HearthTheme.type.subhead)
            Text(stringResource(R.string.memory_tidy_review_footer), color = colors.mute, style = HearthTheme.type.footnoteSnug)
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = spacing.screen, vertical = spacing.xl),
            horizontalArrangement = Arrangement.spacedBy(spacing.m, Alignment.End),
        ) {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.settings_cancel)) }
            Button(onClick = onApply) { Text(stringResource(R.string.memory_tidy_apply)) }
        }
    }
}

/**
 * One note under its mark: Removed over a memory that would go, New over one that would be added. A screen reader
 * hears the two as one.
 */
@Composable
private fun TidyNoteRow(text: String, isRemoved: Boolean) {
    val colors = HearthTheme.colors
    val label = stringResource(if (isRemoved) R.string.memory_tidy_removed_label else R.string.memory_tidy_new_label, text)
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = label }) {
        Text(
            stringResource(if (isRemoved) R.string.memory_tidy_removed else R.string.memory_tidy_new),
            color = if (isRemoved) colors.danger else colors.pine,
            style = HearthTheme.type.footnoteStrong,
        )
        Text(
            text,
            color = if (isRemoved) colors.mute else colors.ink,
            style = HearthTheme.type.subhead,
            textDecoration = if (isRemoved) TextDecoration.LineThrough else null,
        )
    }
}
