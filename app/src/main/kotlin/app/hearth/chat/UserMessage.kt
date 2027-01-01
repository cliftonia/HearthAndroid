package app.hearth.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import app.hearth.R
import app.hearth.designsystem.HearthTheme
import app.hearth.shared.rememberCopy

/**
 * What the user sent: any photos and files, then the words. A long press on any of them offers to copy the words, edit
 * the message or bookmark it, so that one sent without words can be bookmarked too; a screen reader offers the same
 * menu as an action of each. The mark of a bookmarked message stands beside it, in the room kept clear at the leading edge.
 */
@Composable
internal fun UserMessage(configuration: MessageViewConfiguration, actions: MessageActions, modifier: Modifier) {
    val message = configuration.message
    var isMenuOpen by remember { mutableStateOf(false) }
    val optionsLabel = stringResource(R.string.message_options)
    val opensMenu = Modifier
        .pointerInput(Unit) { detectTapGestures(onLongPress = { isMenuOpen = true }) }
        .semantics { customActions = listOf(CustomAccessibilityAction(optionsLabel) { isMenuOpen = true; true }) }
    Column(
        modifier.fillMaxWidth().padding(start = HearthTheme.spacing.messageIndent),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(HearthTheme.spacing.s),
    ) {
        Box {
            if (message.isBookmarked) BookmarkMark(Modifier.align(Alignment.TopStart))
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(HearthTheme.spacing.s)) {
                if (message.images.isNotEmpty()) {
                    Row(opensMenu.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.s)) {
                        message.images.forEach { PhotoThumbnail(it, HearthTheme.sizes.thumbnailL) }
                    }
                }
                message.documents.forEach { DocumentChip(it, opensMenu) }
                if (message.text.isNotEmpty()) UserBubble(message.text, opensMenu)
            }
            UserMessageMenu(isMenuOpen, configuration, actions) { isMenuOpen = false }
        }
        // The arrows between the versions of the chat from this message on, where it was edited and sent again.
        configuration.threadVersion?.let { VersionPlaceStepper(it, configuration.canSwitchThreadVersion, actions.onThreadVersion) }
    }
}

/** The mark of a bookmarked message, drawn outside it, so that it is set the same whether or not the mark is there. */
@Composable
private fun BookmarkMark(modifier: Modifier) {
    Icon(
        Icons.Filled.Bookmark,
        stringResource(R.string.bookmarks_mark),
        modifier
            .offset(x = -(HearthTheme.sizes.iconXs + HearthTheme.spacing.s), y = HearthTheme.spacing.xxl)
            .size(HearthTheme.sizes.iconXs),
        tint = HearthTheme.colors.pine,
    )
}

/** The words in their bubble. */
@Composable
private fun UserBubble(text: String, modifier: Modifier) {
    val colors = HearthTheme.colors
    Text(
        text,
        color = colors.ink,
        style = HearthTheme.type.message,
        modifier = modifier
            .clip(HearthTheme.shapes.bubble)
            .background(colors.bubble)
            .padding(horizontal = HearthTheme.spacing.xxxl, vertical = HearthTheme.spacing.l),
    )
}

/**
 * What a long press on the user's message offers: to copy its words, where it has any, to edit it where that may be
 * done, and to bookmark the message or take its bookmark away.
 */
@Composable
private fun UserMessageMenu(isOpen: Boolean, configuration: MessageViewConfiguration, actions: MessageActions, onDismiss: () -> Unit) {
    val copy = rememberCopy()
    val message = configuration.message
    // Each choice with what it does, in the order the menu lists them.
    val items = listOfNotNull(
        (R.string.message_copy to { copy(message.text) }).takeIf { message.text.isNotEmpty() },
        (R.string.message_edit to actions.onEdit).takeIf { configuration.canEdit },
        (if (message.isBookmarked) R.string.bookmarks_remove else R.string.bookmarks_add) to actions.onBookmark,
    )
    DropdownMenu(expanded = isOpen, onDismissRequest = onDismiss) {
        items.forEach { (label, action) ->
            DropdownMenuItem(
                text = { Text(stringResource(label)) },
                onClick = {
                    onDismiss()
                    action()
                },
            )
        }
    }
}
