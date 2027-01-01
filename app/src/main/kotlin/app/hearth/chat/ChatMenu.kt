package app.hearth.chat

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HapticKind
import app.hearth.designsystem.Haptics
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.Conversation

/** One thing the chat's menu offers. */
private class ChatMenuItem(val label: Int, val isEnabled: Boolean = true, val action: () -> Unit)

/**
 * What can be done with a chat that has begun: pin it, and list its bookmarked messages once it has any; share it
 * ([ChatShareMenu] says as what), rename it, file it in a project or tag it; learn from it, where it may be learned from; delete it.
 *
 * @param canLearn Whether the chat can be learned from at this moment; `null` where it cannot be at all, and the
 *   choice is then left out.
 */
@Composable
internal fun ChatMenu(
    conversation: Conversation,
    isInProject: Boolean,
    canLearn: Boolean?,
    isOpen: Boolean,
    presenter: ChatPresenter,
    onShare: () -> Unit,
    onRename: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = HearthTheme.colors
    val conversations by presenter.conversations.collectAsStateWithLifecycle()
    val saved = conversations.firstOrNull { it.id == conversation.id }
    val isPinned = saved?.isPinned == true
    // Each group of the menu, with a line drawn between one group and the next.
    val groups: List<List<ChatMenuItem>> = listOf(
        listOfNotNull(
            ChatMenuItem(if (isPinned) R.string.drawer_unpin else R.string.drawer_pin) {
                Haptics.play(HapticKind.LIGHT)
                presenter.togglePinAction()
            },
            // Offered only once a message of the chat is bookmarked, so there is always something to list.
            ChatMenuItem(R.string.bookmarks_title, action = presenter::bookmarksAction).takeIf { conversation.messages.any { it.isBookmarked } },
        ),
        listOfNotNull(
            ChatMenuItem(R.string.message_share, action = onShare),
            ChatMenuItem(R.string.drawer_rename, action = onRename),
            ChatMenuItem(if (isInProject) R.string.project_move else R.string.project_add, action = presenter::projectAction),
            // Tags are the store's to keep: a chat not yet saved cannot be given any, and a private chat carries none.
            ChatMenuItem(R.string.tags_open, action = presenter::tagsAction).takeIf { saved?.isPrivate == false },
        ),
        listOfNotNull(canLearn?.let { ChatMenuItem(R.string.memory_learn, isEnabled = it, action = presenter::learnFromChatAction) }),
        listOf(
            ChatMenuItem(R.string.drawer_delete) {
                Haptics.play(HapticKind.WARNING)
                presenter.deleteChatAction()
            },
        ),
    ).filter { it.isNotEmpty() }
    DropdownMenu(expanded = isOpen, onDismissRequest = onDismiss) {
        groups.forEachIndexed { index, group ->
            if (index > 0) HorizontalDivider(color = colors.line)
            group.forEach { item ->
                DropdownMenuItem(
                    text = { Text(stringResource(item.label)) },
                    enabled = item.isEnabled,
                    // One that cannot be chosen at this moment is drawn fainter, as the phone's own menus draw it.
                    colors = MenuDefaults.itemColors(
                        textColor = if (item.label == R.string.drawer_delete) colors.danger else colors.ink,
                        disabledTextColor = colors.mute,
                    ),
                    onClick = {
                        onDismiss()
                        item.action()
                    },
                )
            }
        }
    }
}
