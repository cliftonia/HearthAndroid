package app.hearth.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.chat.usageFailureWords
import app.hearth.designsystem.HearthCard
import app.hearth.designsystem.HearthIconButton
import app.hearth.designsystem.HearthTheme

/** Where a key is made, on the service's own site. */
private const val KEYS_ADDRESS = "https://ollama.com/settings/keys"

/**
 * The key that lets the app ask how much of the cloud plan is used: a field for it, the buttons that keep or forget
 * it, the way to the page where a key is made, and how the last asking with it went.
 */
@Composable
internal fun CloudUsageCard(presenter: SettingsPresenter) {
    val store = presenter.cloudUsageStore
    val draft by presenter.cloudKeyDraft.collectAsStateWithLifecycle()
    val hasSaveFailed by presenter.hasCloudKeySaveFailed.collectAsStateWithLifecycle()
    val hasKey by store.hasKey.collectAsStateWithLifecycle()
    val isLoading by store.isLoading.collectAsStateWithLifecycle()
    val failure by store.failure.collectAsStateWithLifecycle()
    val usage by store.usage.collectAsStateWithLifecycle()
    HearthCard(title = stringResource(R.string.cloud_key_header), footer = stringResource(R.string.cloud_key_footer)) {
        CloudKeyField(presenter, draft, hasKey)
        CloudKeyStatusLine(cloudKeyStatus(hasSaveFailed, hasKey, isLoading, failure, usage))
    }
}

/**
 * A field for a new key, never filled with the saved one, and the buttons that keep or forget it. The key is hidden
 * as it is typed; the eye at the end of the field shows it, to check it, and hides it again.
 */
@Composable
private fun CloudKeyField(presenter: SettingsPresenter, draft: String, hasKey: Boolean) {
    val colors = HearthTheme.colors
    val uriHandler = LocalUriHandler.current
    var isShown by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = draft,
        onValueChange = presenter::cloudKeyDraftAction,
        label = { Text(stringResource(R.string.cloud_key_title)) },
        placeholder = { Text(stringResource(if (hasKey) R.string.sync_token_saved_placeholder else R.string.cloud_key_placeholder)) },
        singleLine = true,
        visualTransformation = if (isShown) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            val label = stringResource(if (isShown) R.string.cloud_key_hide else R.string.cloud_key_show)
            HearthIconButton(if (isShown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, label, tint = colors.mute) {
                isShown = !isShown
            }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false,
            capitalization = KeyboardCapitalization.None,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { presenter.saveCloudKeyAction() }),
        modifier = Modifier.fillMaxWidth(),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.m)) {
        TextButton(onClick = presenter::saveCloudKeyAction, enabled = draft.isNotBlank()) { Text(stringResource(R.string.sync_save_token)) }
        TextButton(onClick = presenter::removeCloudKeyAction, enabled = hasKey) {
            Text(stringResource(R.string.sync_remove_token), color = if (hasKey) colors.danger else Color.Unspecified)
        }
    }
    // Opens in the browser; a phone with nothing to open it with is left as it was.
    TextButton(onClick = { runCatching { uriHandler.openUri(KEYS_ADDRESS) } }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.s)) {
            Text(stringResource(R.string.cloud_key_create))
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(HearthTheme.sizes.iconS))
        }
    }
}

/** How the last asking with the key went, announced as it changes. Nothing is drawn while there is nothing to say. */
@Composable
private fun CloudKeyStatusLine(status: CloudKeyStatusKind) {
    val colors = HearthTheme.colors
    val (message, colour) = when (status) {
        CloudKeyStatusKind.Idle -> return
        CloudKeyStatusKind.Checking -> stringResource(R.string.settings_checking) to colors.mute
        CloudKeyStatusKind.Works -> stringResource(R.string.cloud_key_works) to colors.pine
        CloudKeyStatusKind.SaveFailed -> stringResource(R.string.cloud_key_failed) to colors.danger
        is CloudKeyStatusKind.Failed -> usageFailureWords(status.failure) to colors.danger
    }
    Text(
        message,
        color = colour,
        style = HearthTheme.type.footnoteSnug,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    )
}
