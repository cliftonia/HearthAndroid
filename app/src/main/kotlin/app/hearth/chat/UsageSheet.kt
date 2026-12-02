package app.hearth.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HapticKind
import app.hearth.designsystem.Haptics
import app.hearth.designsystem.HearthIconButton
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.CloudUsage
import app.hearth.domain.CloudUsageFailureKind
import app.hearth.domain.CloudUsageStore
import kotlinx.coroutines.launch

private const val FULL_PERCENT = 100f

/**
 * How much of the cloud plan is used: the session and weekly limits as bars, the plan's allowance and any credit
 * bought, and what was asked of the service over the last week.
 *
 * @param onRefresh Asks the service afresh, as the user's own doing.
 */
@Composable
internal fun UsageSheet(store: CloudUsageStore, onRefresh: () -> Unit, onDismiss: () -> Unit) {
    val spacing = HearthTheme.spacing
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState()
    val usage by store.usage.collectAsStateWithLifecycle()
    val isLoading by store.isLoading.collectAsStateWithLifecycle()
    val failure by store.failure.collectAsStateWithLifecycle()
    val checkedAt by store.checkedAt.collectAsStateWithLifecycle()
    val wording = rememberUsageWording()
    // Read once as the sheet opens: a reset is told against the moment the sheet was opened.
    val now = remember { System.currentTimeMillis() }
    // The sheet slides away before it is taken off the screen.
    val close: () -> Unit = { scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() } }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = HearthTheme.colors.paper,
        // No tint from elevation: the sheet is the same paper as the screen it rises over.
        tonalElevation = 0.dp,
    ) {
        UsageHeader(isLoading, onRefresh, close)
        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(start = spacing.xxxl, end = spacing.xxxl, bottom = spacing.screen),
            verticalArrangement = Arrangement.spacedBy(spacing.screen),
        ) {
            StatusLine(wording.status(isLoading, failure, checkedAt))
            Limits(usage, wording, now)
            usage?.purchasedUsd?.let { purchased ->
                UsageCard(stringResource(R.string.usage_credits)) { ValueRow(stringResource(R.string.usage_balance), wording.money(purchased)) }
            }
            usage?.week?.let { Week(it, wording) }
            Text(
                stringResource(R.string.usage_note),
                color = HearthTheme.colors.mute,
                style = HearthTheme.type.footnoteSnug,
                modifier = Modifier.padding(horizontal = spacing.xs),
            )
        }
    }
}

/** The way out, the sheet's name, and asking again. */
@Composable
private fun UsageHeader(isLoading: Boolean, onRefresh: () -> Unit, onClose: () -> Unit) {
    val colors = HearthTheme.colors
    Box(Modifier.fillMaxWidth().padding(horizontal = HearthTheme.spacing.xs), contentAlignment = Alignment.Center) {
        Text(
            stringResource(R.string.usage_title),
            color = colors.ink,
            style = HearthTheme.type.title,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = HearthTheme.sizes.touchTarget).semantics { heading() },
        )
        HearthIconButton(Icons.Outlined.Close, stringResource(R.string.common_close), Modifier.align(Alignment.CenterStart), onClick = onClose)
        IconButton(
            onClick = {
                Haptics.play(HapticKind.LIGHT)
                onRefresh()
            },
            enabled = !isLoading,
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            Icon(
                Icons.Outlined.Refresh,
                contentDescription = stringResource(R.string.usage_refresh),
                tint = if (isLoading) colors.mute else colors.ink,
                modifier = Modifier.size(HearthTheme.sizes.iconL),
            )
        }
    }
}

/** That the service is being asked, why it could not be, or when it last answered. Announced as it changes. */
@Composable
private fun StatusLine(status: UsageStatusKind) {
    val colors = HearthTheme.colors
    val hasFailed = status is UsageStatusKind.Failed
    val colour = if (hasFailed) colors.danger else colors.mute
    val text = when (status) {
        UsageStatusKind.Checking -> stringResource(R.string.usage_checking)
        is UsageStatusKind.Failed -> usageFailureWords(status.failure)
        is UsageStatusKind.Updated -> stringResource(R.string.usage_updated, status.time)
        UsageStatusKind.NotChecked -> stringResource(R.string.usage_not_checked)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = HearthTheme.spacing.xs)
            .clearAndSetSemantics {
                contentDescription = text
                liveRegion = LiveRegionMode.Polite
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.s),
    ) {
        Icon(
            if (hasFailed) Icons.Outlined.ErrorOutline else Icons.Outlined.CheckCircle,
            contentDescription = null,
            tint = colour,
            modifier = Modifier.size(HearthTheme.sizes.iconS),
        )
        Text(text, color = colour, style = HearthTheme.type.footnoteSnug)
    }
}

/** A failure in words the user can act on. */
@Composable
internal fun usageFailureWords(failure: CloudUsageFailureKind): String = when (failure) {
    CloudUsageFailureKind.NO_KEY -> stringResource(R.string.usage_failed_no_key)
    CloudUsageFailureKind.KEY_REFUSED -> stringResource(R.string.usage_failed_key_refused)
    CloudUsageFailureKind.ASKED_TOO_OFTEN -> stringResource(R.string.usage_failed_too_often)
    CloudUsageFailureKind.UNAVAILABLE -> stringResource(R.string.usage_failed_unavailable)
}

/** The plan's limits, each on a card of its own; or a word that the service told of none. */
@Composable
private fun Limits(usage: CloudUsage?, wording: UsageWording, now: Long) {
    usage?.session?.let { session ->
        UsageCard { Meter(stringResource(R.string.usage_session), session.usedPercent, wording, resetWords(wording.reset(session.resetsAt, now))) }
    }
    usage?.weekly?.let { weekly ->
        UsageCard(stringResource(R.string.usage_weekly)) {
            Meter(stringResource(R.string.usage_all_models), weekly.usedPercent, wording, resetWords(wording.reset(weekly.resetsAt, now)))
        }
    }
    usage?.allowance?.let { allowance ->
        val left = stringResource(R.string.usage_allowance_left, wording.money(allowance.remainingUsd), wording.money(allowance.totalUsd))
        val detail = listOf(left, resetWords(wording.reset(allowance.resetsAt, now))).filter { it.isNotEmpty() }.joinToString(" · ")
        UsageCard(stringResource(R.string.usage_allowance)) { Meter(stringResource(R.string.usage_included), allowance.usedPercent, wording, detail) }
    }
    if (usage != null && usage.mostUsedPercent == null) {
        Text(
            stringResource(R.string.usage_no_limits),
            color = HearthTheme.colors.mute,
            style = HearthTheme.type.subhead,
            modifier = Modifier.padding(horizontal = HearthTheme.spacing.xs),
        )
    }
}

/** When a limit is made whole, in words; empty when that is not known. */
@Composable
private fun resetWords(reset: UsageResetKind?): String = when (reset) {
    null -> ""
    is UsageResetKind.At -> stringResource(R.string.usage_resets_at, reset.time)
    is UsageResetKind.On -> stringResource(R.string.usage_resets_on, reset.day)
}

/** What was asked of the service over the last seven days. */
@Composable
private fun Week(week: CloudUsage.Week, wording: UsageWording) {
    val line = HearthTheme.colors.line
    val inset = Modifier.padding(start = HearthTheme.spacing.xxxl)
    UsageCard(stringResource(R.string.usage_week)) {
        ValueRow(stringResource(R.string.usage_requests), wording.count(week.requestCount.toLong()))
        HorizontalDivider(inset, color = line)
        ValueRow(stringResource(R.string.usage_tokens), wording.count(week.tokenCount))
        week.costUsd?.let { cost ->
            HorizontalDivider(inset, color = line)
            ValueRow(stringResource(R.string.usage_cost), wording.money(cost))
        }
    }
}

/** A card on the usage sheet, with a small heading above it where given. */
@Composable
private fun UsageCard(header: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    Column(verticalArrangement = Arrangement.spacedBy(spacing.m)) {
        header?.let {
            Text(it, color = colors.ink, style = HearthTheme.type.subheadStrong, modifier = Modifier.padding(horizontal = spacing.xs).semantics { heading() })
        }
        Column(Modifier.fillMaxWidth().background(colors.card, HearthTheme.shapes.card), content = content)
    }
}

/** One limit: its name, how much of it is used, a bar filled that far, and when it is made whole. */
@Composable
private fun Meter(title: String, percent: Int, wording: UsageWording, detail: String) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    val isNearlySpent = percent >= CloudUsage.NEARLY_SPENT_PERCENT
    // The percentage is written in code, as the region writes one, and handed to the sentence whole.
    val used = stringResource(R.string.usage_percent_used, wording.percent(percent))
    val barHeight = HearthTheme.sizes.usageBar
    Column(
        Modifier
            .fillMaxWidth()
            .padding(spacing.xxxl)
            // Heard as one thing: the limit's name, then how much is used and when it resets.
            .clearAndSetSemantics {
                contentDescription = title
                stateDescription = listOf(used, detail).filter { it.isNotEmpty() }.joinToString(", ")
            },
        verticalArrangement = Arrangement.spacedBy(spacing.l),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(spacing.m)) {
            Text(title, color = colors.ink, style = HearthTheme.type.listRow, modifier = Modifier.weight(1f))
            Text(used, color = if (isNearlySpent) colors.danger else colors.mute, style = HearthTheme.type.subhead)
        }
        Box(Modifier.fillMaxWidth().height(barHeight).background(colors.bubble, HearthTheme.shapes.pill)) {
            if (percent > 0) {
                // Never narrower than it is tall, so that the least use still shows as a dot.
                Box(
                    Modifier
                        .fillMaxWidth(percent / FULL_PERCENT)
                        .widthIn(min = barHeight)
                        .height(barHeight)
                        .background(if (isNearlySpent) colors.danger else colors.pine, HearthTheme.shapes.pill),
                )
            }
        }
        if (detail.isNotEmpty()) Text(detail, color = colors.mute, style = HearthTheme.type.footnoteSnug)
    }
}

/** A name at one edge and what it comes to at the other. */
@Composable
private fun ValueRow(title: String, value: String) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    Row(
        Modifier.fillMaxWidth().padding(horizontal = spacing.xxxl, vertical = spacing.xl).semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.m),
    ) {
        Text(title, color = colors.ink, style = HearthTheme.type.listRow, modifier = Modifier.weight(1f))
        Text(value, color = colors.mute, style = HearthTheme.type.listRow)
    }
}
