package app.hearth.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import app.hearth.R
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.CloudUsage

/** How much of the card colour the button keeps, as the other round buttons at the top of a chat do. */
private const val FROSTED_ALPHA = 0.92f

/** Where a ring starts: at the top, as a clock's hand does. */
private const val RING_START_DEGREES = -90f
private const val FULL_TURN_DEGREES = 360f
private const val FULL_PERCENT = 100f

/**
 * A round button in the chat's bar that shows how full the fullest of the cloud plan's limits is: a ring drawn round
 * to that share, with the number inside it. It opens the usage sheet. It is drawn as the other round buttons of the
 * bar are, and is the same size.
 *
 * @param percent How full the fullest limit is, from 0 to 100; `null` until the service has answered.
 */
@Composable
internal fun UsageRingButton(percent: Int?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = HearthTheme.colors
    val shape = HearthTheme.shapes.circle
    val isNearlySpent = (percent ?: 0) >= CloudUsage.NEARLY_SPENT_PERCENT
    val tint = if (isNearlySpent) colors.danger else colors.pine
    val share by animateFloatAsState((percent ?: 0) / FULL_PERCENT, label = "usage ring")
    val label = stringResource(R.string.usage_ring_label)
    val value = percent?.let { pluralStringResource(R.plurals.usage_ring_value, it, it) }.orEmpty()
    Box(
        modifier
            .size(HearthTheme.sizes.touchTarget)
            .shadow(HearthTheme.strokes.floatingShadow, shape)
            .background(colors.card.copy(alpha = FROSTED_ALPHA), shape)
            .border(HearthTheme.strokes.hairline, colors.line, shape)
            .clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                stateDescription = value
            },
        contentAlignment = Alignment.Center,
    ) {
        Ring(share, tint)
        // The number is heard as the button's state, in words; the figure itself is not read out again.
        Text(
            percent?.toString() ?: stringResource(R.string.usage_ring_unknown),
            color = colors.ink,
            style = HearthTheme.type.ring,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

/** The ring itself: its whole track, and over it the part that is used, from the top round. */
@Composable
private fun Ring(share: Float, tint: Color) {
    val track = HearthTheme.colors.line
    val ringWidth = HearthTheme.strokes.ring
    Canvas(Modifier.size(HearthTheme.sizes.usageRing)) {
        val stroke = ringWidth.toPx()
        // The ring is drawn down the middle of its line, so it is set in by half the line's width.
        val topLeft = Offset(stroke / 2, stroke / 2)
        val arcSize = Size(size.width - stroke, size.height - stroke)
        drawArc(track, 0f, FULL_TURN_DEGREES, useCenter = false, topLeft = topLeft, size = arcSize, style = Stroke(stroke))
        if (share > 0f) {
            val used = Stroke(stroke, cap = StrokeCap.Round)
            drawArc(tint, RING_START_DEGREES, FULL_TURN_DEGREES * share, useCenter = false, topLeft = topLeft, size = arcSize, style = used)
        }
    }
}
