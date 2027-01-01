package app.hearth.shared

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.hearth.R
import app.hearth.designsystem.HapticKind
import app.hearth.designsystem.Haptics
import app.hearth.designsystem.HearthTheme

/**
 * Asks before something is deleted for good. Agreeing closes the dialog, is felt as a warning, and then deletes;
 * a tap beside the dialog, the back button or Cancel leaves everything as it was.
 */
@Composable
fun ConfirmDeletionDialog(title: String, message: String, confirmLabel: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                Haptics.play(HapticKind.WARNING)
                onConfirm()
            }) { Text(confirmLabel, color = HearthTheme.colors.danger) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}
