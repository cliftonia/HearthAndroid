package app.hearth.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HearthCard
import app.hearth.designsystem.HearthSwitchRow
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.MeaningIndexProgress
import app.hearth.domain.ServerSettings
import java.text.NumberFormat
import java.util.Locale

/**
 * Whether the chat list also finds chats by what they mean, which of the chat server's embedding models reads them,
 * how much has been read, and clearing what was read. The server is asked for its embedding models as the page
 * opens: they are not among the models to chat with, so nothing else has asked for them.
 */
@Composable
internal fun MeaningSearchPage(settings: ServerSettings, presenter: SettingsPresenter) {
    val colors = HearthTheme.colors
    val listed by presenter.embeddingModels.collectAsStateWithLifecycle()
    val progress by presenter.meaningIndexProgress.collectAsStateWithLifecycle()
    LaunchedEffect(settings.ollamaUrl) { presenter.loadEmbeddingModelsAction() }
    val page = meaningSearchPageState(settings, listed)
    HearthCard(footer = stringResource(R.string.meaning_search_footer)) {
        HearthSwitchRow(stringResource(R.string.meaning_search_title), settings.isMeaningSearchEnabled, enabled = page.canSwitch) { isOn ->
            presenter.meaningSearchSwitchAction(isOn)
        }
        if (page.note != null) {
            HorizontalDivider(color = colors.line)
            val note = when (page.note) {
                EmbeddingModelsNote.NO_MODELS -> R.string.meaning_search_no_models
                EmbeddingModelsNote.NO_ANSWER -> R.string.meaning_search_no_server
            }
            Text(stringResource(note), color = colors.mute, style = HearthTheme.type.subhead)
        } else if (page.showsModelMenu) {
            // Left out while there is no model for the menu to show as chosen.
            HorizontalDivider(color = colors.line)
            EmbeddingModelRow(settings.embeddingModel, page.models, presenter::embeddingModelAction)
        }
    }
    if (!settings.isMeaningSearchEnabled) return
    HearthCard(stringResource(R.string.meaning_index_header), footer = stringResource(R.string.meaning_index_footer)) {
        Text(meaningIndexLine(progress), color = colors.ink, style = HearthTheme.type.subhead)
        HorizontalDivider(color = colors.line)
        TextButton(onClick = presenter::clearMeaningIndexAction) { Text(stringResource(R.string.meaning_index_clear), color = colors.danger) }
    }
}

/**
 * The embedding model, opening a menu of those the chat server has. TalkBack hears the button as the embedding
 * model's, with the one chosen.
 */
@Composable
private fun EmbeddingModelRow(chosen: String, models: List<String>, onSelect: (String) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    val colors = HearthTheme.colors
    val buttonDescription = stringResource(R.string.meaning_search_model_button, chosen)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.meaning_search_model), color = colors.ink, style = HearthTheme.type.subhead, modifier = Modifier.weight(1f))
        Box {
            TextButton(
                onClick = { isOpen = true },
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = buttonDescription
                    role = Role.Button
                    onClick {
                        isOpen = true
                        true
                    }
                },
            ) {
                // A long name gives way to the row's title and never pushes the arrow off the card.
                Text(
                    chosen,
                    color = colors.pine,
                    style = HearthTheme.type.control,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    Icons.Outlined.ExpandMore,
                    null,
                    tint = colors.mute,
                    modifier = Modifier.padding(start = HearthTheme.spacing.xs).size(HearthTheme.sizes.iconS),
                )
            }
            DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
                models.forEach { model ->
                    DropdownMenuItem(
                        text = { Text(model, fontWeight = if (model == chosen) FontWeight.SemiBold else null) },
                        onClick = {
                            isOpen = false
                            onSelect(model)
                        },
                    )
                }
            }
        }
    }
}

/** "1,240 of 3,010 messages read", with the numbers written as the reader's country writes them, or that none has been read yet. */
@Composable
internal fun meaningIndexLine(progress: MeaningIndexProgress?): String {
    val counts = progress?.let { meaningIndexCounts(it, LocalConfiguration.current.locales[0]) } ?: return stringResource(R.string.meaning_index_not_started)
    return stringResource(R.string.meaning_index_progress, counts.first, counts.second)
}

/** The messages read and the messages there are to read, each as the given country writes a number. */
internal fun meaningIndexCounts(progress: MeaningIndexProgress, locale: Locale): Pair<String, String> {
    val numbers = NumberFormat.getIntegerInstance(locale)
    return numbers.format(progress.read) to numbers.format(progress.total)
}
