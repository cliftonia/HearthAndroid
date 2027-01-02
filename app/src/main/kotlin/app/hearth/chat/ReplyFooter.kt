package app.hearth.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import app.hearth.R
import app.hearth.designsystem.HearthIconButton
import app.hearth.designsystem.HearthTheme
import app.hearth.designsystem.HearthVersionStepper
import app.hearth.designsystem.HearthVersionStepperLabels
import app.hearth.domain.Message
import app.hearth.domain.ReplyComparison
import app.hearth.domain.shownVersionIndex
import app.hearth.domain.versionCount
import app.hearth.shared.rememberCopy
import app.hearth.shared.share

/**
 * What stands under a finished reply: its actions, and under them, when asked for, the line of its speed and size.
 * A report and a picture are made by other means than one reply from a chat model, and have no such line.
 */
@Composable
internal fun ReplyFooter(
    configuration: MessageViewConfiguration,
    actions: MessageActions,
    sources: List<SourceViewConfiguration>,
    modifier: Modifier = Modifier,
) {
    val message = configuration.message
    var isShowingStatistics by rememberSaveable(message.id.raw) { mutableStateOf(false) }
    val statistics = replyStatisticsParts(if (message.isResearch || message.isPicture) null else message.statistics)
    Column(modifier) {
        Actions(configuration, actions, sources, if (statistics.isEmpty) null else isShowingStatistics) { isShowingStatistics = !isShowingStatistics }
        AnimatedVisibility(isShowingStatistics && !statistics.isEmpty) { ReplyStatisticsLine(statistics) }
    }
}

/**
 * What may be done with a finished reply: hear it, copy it, share it, bookmark it, ask for it again, ask another model for it, look
 * back at earlier versions and compare them, see its sources and its speed, and report it. The buttons run on to a second line
 * where one is too narrow for them all.
 *
 * @param isShowingStatistics Whether the line of the reply's speed and size is open; `null` when it has none to show.
 */
@Composable
private fun Actions(
    configuration: MessageViewConfiguration,
    actions: MessageActions,
    sources: List<SourceViewConfiguration>,
    isShowingStatistics: Boolean?,
    onStatistics: () -> Unit,
) {
    val message = configuration.message
    val mute = HearthTheme.colors.mute
    FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
        // A picture has its own ways to be kept, and its note is not worth copying or reading out.
        if (!message.isPicture) TextActions(configuration, actions.onSpeak)
        // Filled and in the accent colour while the reply is bookmarked, which is also how it is told apart.
        HearthIconButton(
            if (message.isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
            stringResource(if (message.isBookmarked) R.string.bookmarks_remove else R.string.bookmarks_add),
            if (message.isBookmarked) Modifier.semantics { selected = true } else Modifier,
            tint = if (message.isBookmarked) HearthTheme.colors.pine else mute,
            onClick = actions.onBookmark,
        )
        if (configuration.canRetry) HearthIconButton(Icons.Outlined.Refresh, stringResource(R.string.message_retry), tint = mute, onClick = actions.onRetry)
        configuration.anotherModel?.let { AnotherModelMenu(it, actions.onAskModel) }
        if (message.versionCount > 1) VersionStepper(message, actions.onVersion)
        if (configuration.canCompare) HearthIconButton(
            Icons.Outlined.Compare,
            stringResource(R.string.message_compare),
            tint = mute,
            onClick = actions.onCompare,
        )
        configuration.threadVersion?.let { VersionPlaceStepper(it, configuration.canSwitchThreadVersion, actions.onThreadVersion) }
        if (sources.isNotEmpty()) ReplySourcesButton(sources)
        if (isShowingStatistics != null) {
            val state = stringResource(if (isShowingStatistics) R.string.message_details_expanded else R.string.message_details_collapsed)
            HearthIconButton(
                Icons.Outlined.Info,
                stringResource(R.string.message_details),
                Modifier.semantics { stateDescription = state },
                tint = mute,
                onClick = onStatistics,
            )
        }
        ReportButton(message)
    }
}

/** Reports a reply to the app's maker, as an app that shows what an AI writes must let its users do. */
@Composable
private fun ReportButton(message: Message) {
    var isReporting by rememberSaveable(message.id.raw) { mutableStateOf(false) }
    HearthIconButton(Icons.Outlined.Flag, stringResource(R.string.report_reply), tint = HearthTheme.colors.mute) { isReporting = true }
    if (isReporting) ReportReplyDialog(message) { isReporting = false }
}

/** Read aloud, copy and share, for a reply made of words. */
@Composable
private fun TextActions(configuration: MessageViewConfiguration, onSpeak: () -> Unit) {
    val copy = rememberCopy()
    val context = LocalContext.current
    val text = configuration.message.text
    if (configuration.canSpeak) {
        val isSpeaking = configuration.isSpeaking
        HearthIconButton(
            if (isSpeaking) Icons.Outlined.StopCircle else Icons.AutoMirrored.Outlined.VolumeUp,
            stringResource(if (isSpeaking) R.string.message_stop_speaking else R.string.message_speak),
            tint = if (isSpeaking) HearthTheme.colors.pine else HearthTheme.colors.mute,
            onClick = onSpeak,
        )
    }
    HearthIconButton(Icons.Outlined.ContentCopy, stringResource(R.string.message_copy), tint = HearthTheme.colors.mute) { copy(text) }
    HearthIconButton(Icons.Outlined.Share, stringResource(R.string.message_share), tint = HearthTheme.colors.mute) { share(context, text) }
}

/**
 * Steps back and forth through the versions of a reply, with the place of the one shown between the arrows. Where the
 * versions are by more than one model, the model that wrote the one shown is named after its place.
 */
@Composable
private fun VersionStepper(message: Message, onVersion: (Int) -> Unit) {
    val index = message.shownVersionIndex
    val count = message.versionCount
    val modelName = ReplyComparison.shownModelName(message)
    HearthVersionStepper(
        HearthVersionStepperLabels(
            counter = if (modelName == null) {
                stringResource(R.string.message_version_counter, index + 1, count)
            } else {
                stringResource(R.string.message_version_counter_model, index + 1, count, modelName)
            },
            position = if (modelName == null) {
                stringResource(R.string.message_version_position, index + 1, count)
            } else {
                stringResource(R.string.message_version_position_model, index + 1, count, modelName)
            },
            previous = stringResource(R.string.message_previous_version),
            next = stringResource(R.string.message_next_version),
        ),
        hasPrevious = index > 0,
        hasNext = index < count - 1,
        onStep = { step -> onVersion(index + step) },
    )
}
