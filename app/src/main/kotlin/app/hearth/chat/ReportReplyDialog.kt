package app.hearth.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import app.hearth.R
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.Message
import app.hearth.shared.ReplyReportReason
import app.hearth.shared.reportReply

/** Asks what is wrong with a reply, and hands the report to the user's e-mail app, where they see all of it before it goes. */
@Composable
internal fun ReportReplyDialog(reply: Message, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val spacing = HearthTheme.spacing
    var reason by rememberSaveable { mutableStateOf<ReplyReportReason?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    var hasFailed by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.report_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(spacing.m)) {
                Column(Modifier.selectableGroup()) {
                    ReplyReportReason.entries.forEach { choice -> ReasonRow(choice, choice == reason) { reason = choice } }
                }
                OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.report_note)) }, maxLines = 4)
                Text(stringResource(R.string.report_footer), color = HearthTheme.colors.mute, style = HearthTheme.type.footnote)
                if (hasFailed) Text(
                    stringResource(R.string.report_no_email),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = HearthTheme.colors.danger,
                    style = HearthTheme.type.footnote,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { reason?.let { if (reportReply(context, reply, it, note)) onDismiss() else hasFailed = true } },
                enabled = reason != null,
            ) { Text(stringResource(R.string.report_continue)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

@Composable
private fun ReasonRow(reason: ReplyReportReason, isChosen: Boolean, onChoose: () -> Unit) {
    val title = when (reason) {
        ReplyReportReason.HARMFUL -> R.string.report_harmful
        ReplyReportReason.HATEFUL -> R.string.report_hateful
        ReplyReportReason.SEXUAL -> R.string.report_sexual
        ReplyReportReason.FALSE -> R.string.report_false
        ReplyReportReason.OTHER -> R.string.report_other
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = HearthTheme.sizes.touchTarget).selectable(isChosen, role = Role.RadioButton, onClick = onChoose),
        horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(isChosen, onClick = null)
        Text(stringResource(title))
    }
}
