package app.hearth.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkRemove
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.hearth.R
import app.hearth.designsystem.HapticKind
import app.hearth.designsystem.Haptics
import app.hearth.designsystem.HearthIconButton
import app.hearth.designsystem.HearthPageRow
import app.hearth.designsystem.HearthSheetHeader
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.Message
import app.hearth.domain.MessageId
import app.hearth.domain.MessageRole

/**
 * The bookmarked messages of the open chat, in the order they stand in it: who said each and how it begins, or for one
 * sent without words that it is a picture, or its file's name. Choosing
 * one closes the sheet and shows the message in the chat. A bookmark is taken away by the button at the end of its row.
 *
 * @param onShow Closes the sheet and shows the message in the chat.
 * @param onRemove Takes the message's bookmark away; the sheet closes with the last of them.
 */
@Composable
internal fun BookmarksSheet(bookmarks: List<Message>, onShow: (MessageId) -> Unit, onRemove: (MessageId) -> Unit, onDismiss: () -> Unit) {
    val spacing = HearthTheme.spacing
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = HearthTheme.colors.paper,
        // No tint from elevation: the sheet is the same paper as the screen it rises over.
        tonalElevation = 0.dp,
    ) {
        HearthSheetHeader(stringResource(R.string.bookmarks_title))
        LazyColumn(contentPadding = PaddingValues(start = spacing.screen, end = spacing.xl, bottom = spacing.m)) {
            itemsIndexed(bookmarks, key = { _, message -> message.id.raw }) { index, message ->
                if (index > 0) HorizontalDivider(color = HearthTheme.colors.line)
                BookmarkRow(message, onShow = { onShow(message.id) }, onRemove = { onRemove(message.id) })
            }
        }
    }
}

/** One bookmarked message, tapped to be shown in the chat, and the button that takes its bookmark away. */
@Composable
private fun BookmarkRow(message: Message, onShow: () -> Unit, onRemove: () -> Unit) {
    val picture = stringResource(R.string.picture_title)
    // Worked out once for the message as it stands, not each time the row is drawn again.
    val snippet = remember(message.text, message.images, message.documents, picture) { message.bookmarkSnippet(picture) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            HearthPageRow(
                title = stringResource(if (message.role == MessageRole.USER) R.string.export_user else R.string.brand),
                status = snippet,
                onClick = onShow,
            )
        }
        HearthIconButton(Icons.Outlined.BookmarkRemove, stringResource(R.string.bookmarks_remove), tint = HearthTheme.colors.mute) {
            Haptics.play(HapticKind.LIGHT)
            onRemove()
        }
    }
}
