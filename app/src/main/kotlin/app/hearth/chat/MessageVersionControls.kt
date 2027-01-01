package app.hearth.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import app.hearth.R
import app.hearth.designsystem.HapticKind
import app.hearth.designsystem.Haptics
import app.hearth.designsystem.HearthIconButton
import app.hearth.designsystem.HearthTheme
import app.hearth.designsystem.HearthVersionStepper
import app.hearth.designsystem.HearthVersionStepperLabels
import app.hearth.domain.ChatModel
import app.hearth.domain.ModelId
import app.hearth.domain.VersionPlace
import app.hearth.shared.modelLabels
import app.hearth.shared.titledModelGroups

/** What the menu that asks another model lists: the models to choose from, and the one the chat is held with, which is marked. */
data class AnotherModelViewConfiguration(
    val models: List<ChatModel>,
    val chatModelId: ModelId?,
    /** The name the user gave the custom provider, which its group of models goes by. */
    val customProviderName: String? = null,
)

/** Says, above the message a long chat is now sent from, that what came before it reaches the model as a summary. */
@Composable
internal fun SummaryNoticeLine(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.chat_summary_notice_label)
    Text(
        stringResource(R.string.chat_summary_notice),
        color = HearthTheme.colors.mute,
        style = HearthTheme.type.footnote,
        textAlign = TextAlign.Center,
        modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
    )
}

/**
 * The arrows between versions, with the place of the one on screen between them: the versions of the chat from one
 * message on, where it was edited and sent again, and the answers set beside each other in a comparison. The arrows
 * are dimmed while no other version may be shown.
 */
@Composable
internal fun VersionPlaceStepper(place: VersionPlace, isEnabled: Boolean, onStep: (Int) -> Unit) {
    HearthVersionStepper(
        HearthVersionStepperLabels(
            counter = stringResource(R.string.message_version_counter, place.index + 1, place.count),
            position = stringResource(R.string.message_version_position, place.index + 1, place.count),
            previous = stringResource(R.string.message_previous_version),
            next = stringResource(R.string.message_next_version),
        ),
        hasPrevious = place.index > 0,
        hasNext = place.index < place.count - 1,
        onStep = onStep,
        isEnabled = isEnabled,
    )
}

/**
 * The button under the last reply that asks another model the same question: a menu of the server's models, the
 * cloud's and each cloud provider's, as the model picker lists them, with the chat's own model marked. Choosing one asks it.
 */
@Composable
internal fun AnotherModelMenu(configuration: AnotherModelViewConfiguration, onAsk: (ChatModel) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        HearthIconButton(
            Icons.AutoMirrored.Outlined.CallSplit,
            stringResource(R.string.message_ask_another_model),
            tint = HearthTheme.colors.mute,
        ) { isOpen = true }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            val labels = modelLabels(configuration.models, configuration.customProviderName)
            titledModelGroups(configuration.models, configuration.customProviderName).forEach { group ->
                Text(
                    group.title,
                    color = HearthTheme.colors.pine,
                    style = HearthTheme.type.footnoteStrong,
                    modifier = Modifier.padding(horizontal = HearthTheme.spacing.xxxl, vertical = HearthTheme.spacing.m).semantics { heading() },
                )
                group.models.forEach { model ->
                    val label = labels[model.id] ?: model.displayName
                    val isChatModel = model.id == configuration.chatModelId
                    val mark = stringResource(R.string.message_chat_model_mark)
                    DropdownMenuItem(
                        text = { Text(label) },
                        // The tick is drawn for the eye; a screen reader hears what it means after the model's name.
                        leadingIcon = if (isChatModel) { { Icon(Icons.Outlined.Check, null, Modifier.size(HearthTheme.sizes.iconM)) } } else null,
                        modifier = if (isChatModel) Modifier.semantics { contentDescription = "$label, $mark" } else Modifier,
                        onClick = {
                            isOpen = false
                            Haptics.play(HapticKind.SELECTION)
                            onAsk(model)
                        },
                    )
                }
            }
        }
    }
}
