package app.hearth.drawer

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Schedule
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import app.hearth.R
import app.hearth.designsystem.HapticKind
import app.hearth.designsystem.Haptics
import app.hearth.designsystem.HearthIconButton
import app.hearth.designsystem.HearthTheme
import app.hearth.designsystem.isLargeFont
import app.hearth.shared.rememberConversationExporter
import app.hearth.shared.share

/**
 * One saved chat: tap to open it, or hold it or use its menu to pin or rename it, file it in a project, tag it,
 * share it or delete it.
 *
 * Before its name stands the symbol that says what kind it is: a clock for the answer a scheduled task filed, and a
 * speech bubble for every other chat. [hasProjectMark] is whether a chat that is in a project is marked as such.
 * Among a project's own chats the mark would say nothing, so it is asked for only where every chat is listed.
 *
 * A chat a search found in one of its messages has that message's line beneath its title ([match]), and opens at
 * that message; one found by a tag alone has the tag there ([foundTag]). A chat's tags are not shown in its row: the
 * first of them are read out with its name.
 */
@Composable
internal fun ConversationRow(
    row: DrawerRow,
    isSelected: Boolean,
    hasProjectMark: Boolean,
    presenter: DrawerPresenter,
    match: DrawerSearchMatch? = null,
    foundTag: String? = null,
    onRename: () -> Unit,
) {
    val conversation = row.conversation
    val colors = HearthTheme.colors
    val title = conversation.title.ifEmpty { stringResource(R.string.untitled) }
    var isMenuOpen by remember { mutableStateOf(false) }
    val showOptions = stringResource(R.string.drawer_show_options)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(HearthTheme.shapes.tile)
            .background(if (isSelected) colors.pineSoft else Color.Transparent)
            .combinedClickable(role = Role.Button, onLongClickLabel = showOptions, onLongClick = { isMenuOpen = true }) {
                presenter.selectAction(conversation.id, match?.messageId)
            }
            // The chat open beside the list is heard as the one chosen.
            .semantics { selected = isSelected }
            .padding(start = HearthTheme.spacing.l),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val isFromTask = conversation.taskId != null
        Icon(
            if (isFromTask) Icons.Outlined.Schedule else Icons.AutoMirrored.Outlined.Chat,
            if (isFromTask) stringResource(R.string.chat_scheduled_task) else null,
            tint = colors.mute,
            modifier = Modifier.padding(end = HearthTheme.spacing.m).size(HearthTheme.sizes.iconS),
        )
        RowTitle(title, DrawerTags.spoken(conversation), match, foundTag, Modifier.weight(1f))
        if (conversation.isPrivate) Mark(Icons.Outlined.Lock, stringResource(R.string.chat_private))
        if (row.isInProject && hasProjectMark) Mark(Icons.Outlined.Folder, stringResource(R.string.project_in_project))
        OptionsMenu(row, stringResource(R.string.drawer_chat_options, title), isMenuOpen, { isMenuOpen = it }, presenter, onRename)
    }
}

/**
 * A chat's name in its row, with what a search found beneath it where it found something to show. The name is read
 * out with the first of the chat's tags, which the row does not show.
 */
@Composable
private fun RowTitle(title: String, spokenTags: List<String>, match: DrawerSearchMatch?, foundTag: String?, modifier: Modifier) {
    // Large text is given a second line before the title is cut short.
    val lineLimit = if (isLargeFont()) 2 else 1
    val tags = stringResource(R.string.tags_spoken, spokenTags.joinToString(", "))
    val spoken = if (spokenTags.isEmpty()) title else stringResource(R.string.tags_row_label, title, tags)
    when {
        match != null -> SearchResultLines(title, spoken, match, lineLimit, modifier)
        // The tag it was found by is read out in the tags' place.
        foundTag != null -> TagResultLines(title, foundTag, lineLimit, modifier)
        else -> Text(
            title,
            color = HearthTheme.colors.ink,
            style = HearthTheme.type.listRow,
            maxLines = lineLimit,
            overflow = TextOverflow.Ellipsis,
            modifier = if (spokenTags.isEmpty()) modifier else modifier.clearAndSetSemantics { contentDescription = spoken },
        )
    }
}

/** A small symbol after a chat's name, saying something of it: that it is private, that it is in a project. */
@Composable
private fun Mark(icon: ImageVector, label: String) {
    Icon(icon, label, tint = HearthTheme.colors.mute, modifier = Modifier.padding(start = HearthTheme.spacing.s).size(HearthTheme.sizes.iconXs))
}

/** The button at the end of a chat's row, and the menu that it and holding the row open. */
@Composable
private fun OptionsMenu(
    row: DrawerRow,
    label: String,
    isOpen: Boolean,
    onOpenChange: (Boolean) -> Unit,
    presenter: DrawerPresenter,
    onRename: () -> Unit,
) {
    val conversation = row.conversation
    val colors = HearthTheme.colors
    val context = LocalContext.current
    val exporter = rememberConversationExporter()
    Box {
        HearthIconButton(Icons.Outlined.MoreVert, label, tint = colors.mute) { onOpenChange(true) }
        DropdownMenu(expanded = isOpen, onDismissRequest = { onOpenChange(false) }) {
            val pinLabel = if (conversation.isPinned) R.string.drawer_unpin else R.string.drawer_pin
            val actions = listOfNotNull(
                pinLabel to {
                    Haptics.play(HapticKind.LIGHT)
                    presenter.pinAction(conversation.id, !conversation.isPinned)
                },
                R.string.drawer_rename to onRename,
                R.string.project_add_ellipsis to { presenter.addToProjectAction(conversation.id) },
                (R.string.project_remove to { presenter.removeFromProjectAction(conversation.id) }).takeIf { row.isInProject },
                // A private chat carries no tags, so it is not offered any.
                (R.string.tags_open to { presenter.tagsAction(conversation.id) }).takeIf { !conversation.isPrivate },
                R.string.message_share to { share(context, exporter.markdown(conversation)) },
                R.string.drawer_delete to {
                    Haptics.play(HapticKind.WARNING)
                    presenter.deleteAction(conversation.id)
                },
            )
            actions.forEach { (label, action) ->
                DropdownMenuItem(
                    text = { Text(stringResource(label), color = if (label == R.string.drawer_delete) colors.danger else colors.ink) },
                    onClick = {
                        onOpenChange(false)
                        action()
                    },
                )
            }
        }
    }
}
