package app.hearth.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hearth.R
import app.hearth.designsystem.HapticKind
import app.hearth.designsystem.Haptics
import app.hearth.designsystem.HearthSheetHeader
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.Message
import app.hearth.domain.ReplyComparison
import app.hearth.domain.ReplyVersion
import app.hearth.domain.VersionPlace
import app.hearth.domain.allVersions
import app.hearth.domain.shownVersionIndex
import app.hearth.domain.versionCount

/**
 * Two versions of one reply set beside each other, to choose the answer the chat goes on from. On a wide window they
 * stand side by side, and on a narrow one the first is above the second. It opens on the version shown in the chat
 * and the one before it; where there are more than two, each side steps through them by itself.
 *
 * @param message The reply whose versions are compared, as it now stands in the chat.
 * @param onUse Makes the version at the given place the one the chat shows, and closes the sheet.
 */
@Composable
internal fun CompareSheet(message: Message, onUse: (Int) -> Unit, onDismiss: () -> Unit) {
    val spacing = HearthTheme.spacing
    val versions = message.allVersions
    val pair = ReplyComparison.openingPair(message.shownVersionIndex, message.versionCount)
    // The places of the two versions shown, counting from zero.
    var leadingIndex by rememberSaveable(message.id.raw) { mutableIntStateOf(pair?.first ?: 0) }
    var trailingIndex by rememberSaveable(message.id.raw) { mutableIntStateOf(pair?.second ?: 0) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // Opened to its full height at once: half open, there is no room for two answers.
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = HearthTheme.colors.paper,
        // No tint from elevation: the sheet is the same paper as the screen it rises over.
        tonalElevation = 0.dp,
    ) {
        HearthSheetHeader(stringResource(R.string.compare_title))
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(start = spacing.xxxl, end = spacing.xxxl, bottom = spacing.xxxl)) {
            val sides: List<Pair<Int, (Int) -> Unit>> = listOf(leadingIndex to { leadingIndex = it }, trailingIndex to { trailingIndex = it })
            val column: @Composable (Int, (Int) -> Unit, Modifier) -> Unit = { index, show, modifier ->
                // Nothing where the reply no longer has a version at that place.
                versions.getOrNull(index)?.let { version ->
                    CompareColumn(
                        CompareColumnViewConfiguration(version, index, versions.size, isShownInChat = index == message.shownVersionIndex),
                        onStep = { offset -> show(ReplyComparison.stepped(index, offset, versions.size)) },
                        onUse = { onUse(index) },
                        modifier = modifier,
                    )
                }
            }
            if (maxWidth >= HearthTheme.sizes.compareColumnsWidth) {
                Row(horizontalArrangement = Arrangement.spacedBy(spacing.xl)) {
                    sides.forEach { (index, show) -> column(index, show, Modifier.weight(1f).fillMaxHeight()) }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(spacing.xl)) {
                    sides.forEach { (index, show) -> column(index, show, Modifier.weight(1f).fillMaxWidth()) }
                }
            }
        }
    }
}

/** One side of the comparison: a version, its place among them all counting from zero, and whether the chat shows it at this moment. */
private data class CompareColumnViewConfiguration(val version: ReplyVersion, val index: Int, val count: Int, val isShownInChat: Boolean)

/**
 * One version in the comparison: the model that wrote it as a heading with its speed and size beneath, the answer as
 * a reply is set in the chat, scrolling by itself, and the button that makes it the answer the chat goes on from.
 */
@Composable
private fun CompareColumn(configuration: CompareColumnViewConfiguration, onStep: (Int) -> Unit, onUse: () -> Unit, modifier: Modifier = Modifier) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    val version = configuration.version
    val name = ReplyComparison.modelName(version.modelId) ?: stringResource(R.string.compare_version, configuration.index + 1)
    val useLabel = stringResource(R.string.compare_use_from, name)
    Column(
        modifier
            .clip(HearthTheme.shapes.bubble)
            .background(colors.card)
            .border(HearthTheme.strokes.hairline, colors.line, HearthTheme.shapes.bubble)
            .semantics {
                isTraversalGroup = true
                contentDescription = name
            },
    ) {
        CompareHeading(configuration, name, onStep)
        HorizontalDivider(color = colors.line)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(spacing.xxl)) {
            MarkdownSection(version.text)
        }
        HorizontalDivider(color = colors.line)
        Button(
            onClick = {
                Haptics.play(HapticKind.SELECTION)
                onUse()
            },
            colors = ButtonDefaults.buttonColors(containerColor = colors.pine, contentColor = colors.onPine),
            modifier = Modifier.fillMaxWidth().padding(spacing.xl).semantics { contentDescription = useLabel },
        ) {
            Text(stringResource(R.string.compare_use), style = HearthTheme.type.subheadStrong, textAlign = TextAlign.Center)
        }
    }
}

/**
 * The model's name, a note where this is the version the chat shows, the version's speed and size as far as the
 * server said, and the arrows between the versions where there are more than the two on screen.
 */
@Composable
private fun CompareHeading(configuration: CompareColumnViewConfiguration, name: String, onStep: (Int) -> Unit) {
    val spacing = HearthTheme.spacing
    // How fast and how long this answer was, so that the two can be judged against each other.
    val statistics = replyStatisticsParts(configuration.version.statistics)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = spacing.xxl, vertical = spacing.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.m),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(spacing.xxs)) {
            Text(
                name,
                color = HearthTheme.colors.ink,
                style = HearthTheme.type.subheadStrong,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            if (configuration.isShownInChat) Text(
                stringResource(R.string.compare_shown_in_chat),
                color = HearthTheme.colors.mute,
                style = HearthTheme.type.footnote,
            )
            if (!statistics.isEmpty) ReplyStatisticsLine(statistics)
        }
        if (configuration.count > 2) VersionPlaceStepper(VersionPlace(configuration.index, configuration.count), isEnabled = true, onStep)
    }
}
