package app.hearth

import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.hearth.settings.backAction
import kotlin.coroutines.cancellation.CancellationException

// What the back button does over the root's screens, and how a page is drawn while a back gesture is made over it.

/** How far a back gesture has gone, from 0 to 1, and whether it began at the left edge. */
internal data class BackPreview(val progress: Float = 0f, val isFromLeft: Boolean = true)

/** How far the back gestures that are followed as they are made have gone: over the canvas, and over the settings. */
internal class BackGestures {
    var canvas by mutableFloatStateOf(0f)
    var settings by mutableStateOf(BackPreview())
}

/**
 * Decides what the back button does, the innermost first, and keeps how far a gesture has gone.
 *
 * The canvas and the settings follow a back gesture as it is made, so that the user sees what going back will do
 * before letting go; a voice conversation ends at once, since there is nothing behind it to show.
 */
@Composable
internal fun rememberBackGestures(coordinator: AppCoordinator, screen: Screen, isDrawerOpen: Boolean, isCanvasOpen: Boolean): BackGestures {
    val gestures = remember { BackGestures() }
    // The drawer's own sheet follows a back gesture as it is made and closes it; this is only in case it does not.
    BackHandler(enabled = isDrawerOpen) { coordinator.drawerChanged(false) }
    LaunchedEffect(isCanvasOpen) { if (isCanvasOpen) gestures.canvas = 0f }
    PredictiveBackHandler(enabled = !isDrawerOpen && isCanvasOpen) { progress ->
        try {
            progress.collect { gestures.canvas = it.progress }
            // Left where the gesture took it, so that the page slides away from there.
            coordinator.canvas.closeAction()
        } catch (cancelled: CancellationException) {
            gestures.canvas = 0f
            throw cancelled
        }
    }
    BackHandler(enabled = !isDrawerOpen && !isCanvasOpen && screen == Screen.VOICE) { coordinator.voice.endAction() }
    PredictiveBackHandler(enabled = !isDrawerOpen && !isCanvasOpen && screen == Screen.SETTINGS) { progress ->
        var hasLeft = false
        try {
            progress.collect { gestures.settings = BackPreview(it.progress, it.swipeEdge == BackEventCompat.EDGE_LEFT) }
            coordinator.settings.backAction()
            hasLeft = coordinator.screen.value != Screen.SETTINGS
        } finally {
            // Leaving the settings, they fade from where the gesture left them; otherwise they are drawn whole again.
            if (!hasLeft) gestures.settings = BackPreview()
        }
    }
    LaunchedEffect(screen) { if (screen == Screen.SETTINGS) gestures.settings = BackPreview() }
    return gestures
}

/** How much of its height the canvas's page is drawn down by a back gesture made in full. */
private const val BACK_DRAG = 0.15f

/** How much a page fades under a back gesture made in full. */
private const val BACK_FADE = 0.3f

/** How much a page shrinks under a back gesture made in full, as Android's own pages do. */
private const val BACK_SCALE = 0.1f

/** How far, in dp, a page moves away from the edge a back gesture began at. */
private const val BACK_SHIFT_DP = 8f

/** Draws a page a little smaller and away from the edge, as a back gesture is made, to show that it will go back. */
internal fun Modifier.backPreview(preview: BackPreview): Modifier = graphicsLayer {
    val scale = 1f - preview.progress * BACK_SCALE
    scaleX = scale
    scaleY = scale
    translationX = (if (preview.isFromLeft) 1f else -1f) * preview.progress * BACK_SHIFT_DP.dp.toPx()
}

/** Fades the canvas's column as a back gesture is made over it. */
internal fun Modifier.fadedByBack(back: BackGestures): Modifier = graphicsLayer { alpha = 1f - back.canvas * BACK_FADE }

/** Draws the canvas's page down a little and fades it, as a back gesture is made over it. */
internal fun Modifier.drawnDownByBack(back: BackGestures): Modifier = graphicsLayer {
    translationY = back.canvas * size.height * BACK_DRAG
    alpha = 1f - back.canvas * BACK_FADE
}
