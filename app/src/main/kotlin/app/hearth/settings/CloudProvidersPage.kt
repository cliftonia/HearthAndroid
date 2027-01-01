package app.hearth.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HearthCard
import app.hearth.designsystem.HearthPageRow
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.CloudProviderKind
import app.hearth.domain.CloudProviderStatus
import app.hearth.domain.CloudProviderStore
import app.hearth.shared.ErrorViewConfiguration
import app.hearth.shared.errorMessage
import app.hearth.shared.title

/**
 * The cloud providers there are, each with how it stands, and what using one means for where messages go. A row leads
 * to the provider's own page. The lists of models are asked for afresh as the page opens.
 */
@Composable
internal fun CloudProvidersPage(presenter: SettingsPresenter) {
    val store = presenter.cloudProviderStore
    val statuses by store.statuses.collectAsStateWithLifecycle()
    val custom by store.custom.collectAsStateWithLifecycle()
    HearthCard(footer = stringResource(R.string.cloud_providers_footer)) {
        CloudProviderKind.entries.forEachIndexed { index, kind ->
            if (index > 0) HorizontalDivider(color = HearthTheme.colors.line)
            val status = statuses[kind] ?: CloudProviderStatus()
            val isSetUp = CloudProviderStore.isSetUp(kind, status, custom)
            val row = cloudProviderRowStatus(status, isSetUp, isCustom = kind == CloudProviderKind.CUSTOM)
            Column {
                HearthPageRow(kind.title(custom?.name), row.words(), onClick = { presenter.cloudProviderAction(kind) })
                // Why its models could not be listed, when they could not.
                status.failure?.let { failure ->
                    Text(errorMessage(ErrorViewConfiguration.from(failure)), color = HearthTheme.colors.danger, style = HearthTheme.type.footnoteSnug)
                }
            }
        }
    }
}

/** How a provider stands, in a few words: "No key", "Key saved ••••abcd", or that it could not be reached. */
@Composable
internal fun CloudProviderRowStatus.words(): String = when (this) {
    CloudProviderRowStatus.NoKey -> stringResource(R.string.cloud_provider_no_key)
    CloudProviderRowStatus.NotSetUp -> stringResource(R.string.cloud_provider_not_set_up)
    CloudProviderRowStatus.KeyUnreadable -> stringResource(R.string.cloud_provider_key_unreadable)
    CloudProviderRowStatus.KeyRejected -> stringResource(R.string.cloud_provider_key_rejected)
    CloudProviderRowStatus.Unreachable -> stringResource(R.string.cloud_provider_unreachable)
    is CloudProviderRowStatus.KeySaved -> savedKeyWords(hint)
    CloudProviderRowStatus.Keyless -> stringResource(R.string.cloud_provider_keyless)
}

/** "Key saved ••••abcd", or "Key saved" alone for a key too short to show any of. */
@Composable
internal fun savedKeyWords(hint: String): String =
    if (hint.isEmpty()) stringResource(R.string.cloud_provider_key_saved) else stringResource(R.string.cloud_provider_key_saved_hint, hint)
