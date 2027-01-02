package app.hearth.chat

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.hearth.R
import app.hearth.domain.CloudRecipientKind
import app.hearth.shared.title

/** Asks before a chat is first sent to anyone but the user's own server, saying what goes and to whom. */
@Composable
internal fun ConsentDialog(recipient: CloudRecipientKind, customProvider: String?, onAllow: () -> Unit, onRefuse: () -> Unit) {
    val name = when (recipient) {
        CloudRecipientKind.ServerCloud -> stringResource(R.string.consent_server_cloud)
        is CloudRecipientKind.Provider -> recipient.kind.title(customProvider)
    }
    AlertDialog(
        onDismissRequest = onRefuse,
        title = { Text(stringResource(R.string.consent_title, name)) },
        text = { Text(stringResource(R.string.consent_message, name), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onAllow) { Text(stringResource(R.string.consent_allow)) } },
        dismissButton = { TextButton(onClick = onRefuse) { Text(stringResource(R.string.consent_refuse)) } },
    )
}
