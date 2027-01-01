package app.hearth.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.MessageId
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull

/** How long a message stays marked once it has been scrolled to. */
private const val HIGHLIGHT_MILLIS = 1500L

/**
 * Carries out a request to show one message of the conversation, as choosing a bookmark makes, or choosing a chat
 * that a search found a message in: the list scrolls to the message, and the message is marked for a moment.
 * Returns the message that is marked; `null` again once its
 * moment has passed.
 *
 * The request is taken from the presenter as it is carried out, so the same message can be asked for again. The
 * list stops following the reply being written, as it does when a finger takes it, so that the two do not pull
 * against each other; it follows again if the message it was taken to is at the end.
 */
@Composable
internal fun messageJump(viewModel: ChatViewModel, presenter: ChatPresenter, listState: LazyListState, following: ListFollowing): MessageId? {
    var highlightedId by remember(viewModel.conversation.id) { mutableStateOf<MessageId?>(null) }
    val request by rememberUpdatedState(viewModel.scrollRequestId)
    LaunchedEffect(presenter, listState, following) {
        // Asking for another message meanwhile starts the moment afresh for that one.
        snapshotFlow { request }.filterNotNull().collectLatest {
            val id = presenter.takeScrollRequest() ?: return@collectLatest
            val index = presenter.viewModel.value.conversation.messages.indexOfFirst { it.id == id }
            if (index < 0) return@collectLatest
            // A chat opened for the message would otherwise go to its end, as a chat that is opened does.
            following.dragStarted()
            highlightedId = id
            listState.animateScrollToItem(index)
            delay(HIGHLIGHT_MILLIS)
            highlightedId = null
        }
    }
    return highlightedId
}

/** Marks a message that was just scrolled to with a soft ground behind it, which fades once its moment has passed. */
internal fun Modifier.jumpHighlight(isHighlighted: Boolean): Modifier = composed {
    val alpha by animateFloatAsState(if (isHighlighted) 1f else 0f, label = "jumpHighlight")
    val color = HearthTheme.colors.pineSoft
    val shape = HearthTheme.shapes.bubble
    val outset = HearthTheme.spacing.m
    drawBehind {
        if (alpha == 0f) return@drawBehind
        // A little wider and taller than the message, so that its words do not touch the edge of the ground.
        val reach = outset.toPx()
        val ground = shape.createOutline(Size(size.width + reach * 2, size.height + reach * 2), layoutDirection, this)
        translate(-reach, -reach) { drawOutline(ground, color, alpha = alpha) }
    }
}
