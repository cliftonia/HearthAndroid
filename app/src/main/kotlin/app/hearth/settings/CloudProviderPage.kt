package app.hearth.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HearthCard
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.CloudProviderError
import app.hearth.domain.CloudProviderKind
import app.hearth.domain.CloudProviderStatus
import app.hearth.domain.CloudProviderStore
import app.hearth.shared.errorMessage

/**
 * One cloud provider: its key, a test that lists its models, and for the custom provider its name and address.
 *
 * The key is typed into a hidden field and is never shown again: once saved, the page says only that a key is saved
 * and its last four characters, with Replace and Remove beside them. What is typed is held by the presenter while the
 * page is open and nowhere else, so that it is neither restored with the screen nor left behind when the page closes.
 */
@Composable
internal fun CloudProviderPage(presenter: SettingsPresenter) {
    val form = presenter.cloudProviderForm
    val kind by form.kind.collectAsStateWithLifecycle()
    val draft by form.keyDraft.collectAsStateWithLifecycle()
    val address by form.customAddress.collectAsStateWithLifecycle()
    val check by form.check.collectAsStateWithLifecycle()
    val statuses by presenter.cloudProviderStore.statuses.collectAsStateWithLifecycle()
    val custom by presenter.cloudProviderStore.custom.collectAsStateWithLifecycle()
    val status = statuses[kind] ?: CloudProviderStatus()
    val isCustom = kind == CloudProviderKind.CUSTOM
    if (isCustom) CustomProviderCard(presenter, address)
    HearthCard(footer = stringResource(R.string.cloud_providers_footer)) {
        ProviderKeySection(presenter, draft, status.keyHint, isCustom)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.m)) {
            val canSave = if (isCustom) address.isNotEmpty() else draft.isNotEmpty()
            OutlinedButton(onClick = presenter::saveCloudProviderAction, enabled = canSave) { Text(stringResource(R.string.cloud_provider_save)) }
            val canTest = CloudProviderStore.isSetUp(kind, status, custom) && check != CloudProviderCheck.Checking
            OutlinedButton(onClick = presenter::testCloudProviderAction, enabled = canTest) { Text(stringResource(R.string.cloud_provider_test)) }
        }
        ProviderCheckLine(check)
    }
    if (isCustom && custom != null) {
        HearthCard {
            TextButton(onClick = presenter::removeCustomProviderAction) {
                Text(stringResource(R.string.cloud_provider_remove_provider), color = HearthTheme.colors.danger)
            }
        }
    }
}

/** The custom provider's name and address, and a warning while the address is one reached without encryption. */
@Composable
private fun CustomProviderCard(presenter: SettingsPresenter, address: String) {
    val name by presenter.cloudProviderForm.customName.collectAsStateWithLifecycle()
    val colors = HearthTheme.colors
    HearthCard(footer = stringResource(R.string.cloud_provider_address_footer)) {
        OutlinedTextField(
            value = name,
            onValueChange = presenter::customProviderNameAction,
            label = { Text(stringResource(R.string.cloud_provider_name)) },
            placeholder = { Text(stringResource(R.string.cloud_provider_name_placeholder)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = address,
            onValueChange = presenter::customProviderAddressAction,
            label = { Text(stringResource(R.string.cloud_provider_address)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                autoCorrectEnabled = false,
                capitalization = KeyboardCapitalization.None,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        if (CloudProviderStore.isPlain(address)) {
            Row(
                Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.s),
            ) {
                Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = colors.danger, modifier = Modifier.size(HearthTheme.sizes.iconS))
                Text(stringResource(R.string.cloud_provider_plain_warning), color = colors.danger, style = HearthTheme.type.footnoteSnug)
            }
        }
    }
}

/**
 * The line that says a key is saved, with Replace and Remove; or, with no key or while one is being replaced, the
 * hidden field for a new one. The saved key is never put in the field, and nothing shows what is typed.
 */
@Composable
private fun ProviderKeySection(presenter: SettingsPresenter, draft: String, keyHint: String?, isCustom: Boolean) {
    val isReplacing by presenter.cloudProviderForm.isReplacing.collectAsStateWithLifecycle()
    val colors = HearthTheme.colors
    val title = stringResource(if (isCustom) R.string.cloud_provider_key_optional else R.string.cloud_provider_key_title)
    if (keyHint != null && !isReplacing) {
        Text(title, color = colors.mute, style = HearthTheme.type.footnoteSnug)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.s)) {
            Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = colors.pine, modifier = Modifier.size(HearthTheme.sizes.iconS))
            Text(savedKeyWords(keyHint), color = colors.ink, style = HearthTheme.type.subhead)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.m)) {
            TextButton(onClick = { presenter.replaceCloudProviderKeyAction() }) { Text(stringResource(R.string.cloud_provider_replace)) }
            TextButton(onClick = presenter::removeCloudProviderKeyAction) {
                Text(stringResource(R.string.cloud_provider_remove), color = colors.danger)
            }
        }
        return
    }
    OutlinedTextField(
        value = draft,
        onValueChange = presenter::cloudProviderKeyDraftAction,
        label = { Text(title) },
        placeholder = { Text(stringResource(R.string.cloud_key_placeholder)) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false,
            capitalization = KeyboardCapitalization.None,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { presenter.saveCloudProviderAction() }),
        modifier = Modifier.fillMaxWidth(),
    )
    if (isReplacing) {
        TextButton(onClick = { presenter.replaceCloudProviderKeyAction(isReplacing = false) }) { Text(stringResource(R.string.settings_cancel)) }
    }
}

/** How the last save or test went, announced as it changes. Nothing is drawn while there is nothing to say. */
@Composable
private fun ProviderCheckLine(check: CloudProviderCheck) {
    val colors = HearthTheme.colors
    val (message, colour) = when (check) {
        CloudProviderCheck.Idle -> return
        CloudProviderCheck.Checking -> stringResource(R.string.settings_checking) to colors.mute
        is CloudProviderCheck.Works -> pluralStringResource(R.plurals.cloud_provider_works, check.modelCount, check.modelCount) to colors.pine
        is CloudProviderCheck.Failed -> errorMessage(check.error) to colors.danger
        is CloudProviderCheck.Refused -> check.kind.words() to colors.danger
        CloudProviderCheck.NotKept -> stringResource(R.string.cloud_key_failed) to colors.danger
    }
    Text(
        message,
        color = colour,
        style = HearthTheme.type.footnoteSnug,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** Why what was typed was refused. */
@Composable
private fun CloudProviderError.Kind.words(): String = when (this) {
    CloudProviderError.Kind.INVALID_KEY -> stringResource(R.string.cloud_provider_invalid_key)
    CloudProviderError.Kind.INVALID_ADDRESS -> stringResource(R.string.cloud_provider_invalid_address)
    CloudProviderError.Kind.ADDRESS_REFUSED -> stringResource(R.string.cloud_failure_address_refused)
    CloudProviderError.Kind.MISSING_NAME -> stringResource(R.string.cloud_provider_missing_name)
}
