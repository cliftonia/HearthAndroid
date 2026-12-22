package app.hearth.chat

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import app.hearth.R
import app.hearth.designsystem.HearthTheme

/** How faint a choice is while it cannot be made, as a photo cannot be while the chosen model does not see. */
private const val DISABLED_ALPHA = 0.4f

/** What the plus button offers. */
internal enum class AttachmentChoiceKind { FILE, CAMERA, PHOTO_LIBRARY, RESEARCH, PICTURE_MODE, READ_ALOUD, SCHEDULE_TASK, NEW_PROJECT }

/** The name of a choice, in the user's language. */
@Composable
private fun AttachmentChoiceKind.title(): String = stringResource(
    when (this) {
        AttachmentChoiceKind.FILE -> R.string.composer_choose_file
        AttachmentChoiceKind.CAMERA -> R.string.composer_take_photo
        AttachmentChoiceKind.PHOTO_LIBRARY -> R.string.composer_photo_library
        AttachmentChoiceKind.RESEARCH -> R.string.research_switch
        AttachmentChoiceKind.PICTURE_MODE -> R.string.picture_mode
        AttachmentChoiceKind.READ_ALOUD -> R.string.composer_read_replies
        AttachmentChoiceKind.SCHEDULE_TASK -> R.string.composer_schedule_task
        AttachmentChoiceKind.NEW_PROJECT -> R.string.project_new
    },
)

/** The symbol that stands for a choice. */
private val AttachmentChoiceKind.icon: ImageVector
    get() = when (this) {
        AttachmentChoiceKind.FILE -> Icons.Outlined.Description
        AttachmentChoiceKind.CAMERA -> Icons.Outlined.PhotoCamera
        AttachmentChoiceKind.PHOTO_LIBRARY -> Icons.Outlined.PhotoLibrary
        AttachmentChoiceKind.RESEARCH -> Icons.AutoMirrored.Outlined.ManageSearch
        AttachmentChoiceKind.PICTURE_MODE -> Icons.Outlined.Brush
        AttachmentChoiceKind.READ_ALOUD -> Icons.AutoMirrored.Outlined.VolumeUp
        AttachmentChoiceKind.SCHEDULE_TASK -> Icons.Outlined.Schedule
        AttachmentChoiceKind.NEW_PROJECT -> Icons.Outlined.CreateNewFolder
    }

/** Whether the choice is a switch, heard as on or off, and not a thing done once. */
private val AttachmentChoiceKind.isSwitch: Boolean
    get() = this == AttachmentChoiceKind.RESEARCH || this == AttachmentChoiceKind.READ_ALOUD

/**
 * What the menu offers and how each choice stands: the groups of rows, each in the order it is offered, whether a
 * choice can be made, and whether a switch, or a row such as picture mode, is on.
 */
internal class AttachmentMenuConfiguration(
    val groups: List<List<AttachmentChoiceKind>>,
    val isEnabled: (AttachmentChoiceKind) -> Boolean,
    val isOn: (AttachmentChoiceKind) -> Boolean,
)

/**
 * The groups of the plus button's menu, in the order they are offered: the things to add, the things to make, and
 * the switches. A choice the phone or the servers cannot honour is left out, and a group left with nothing is too.
 */
internal fun attachmentMenuGroups(
    hasCamera: Boolean,
    canMakePictures: Boolean,
    canResearch: Boolean,
    canReadAloud: Boolean,
): List<List<AttachmentChoiceKind>> = listOf(
    listOfNotNull(AttachmentChoiceKind.CAMERA.takeIf { hasCamera }, AttachmentChoiceKind.PHOTO_LIBRARY, AttachmentChoiceKind.FILE),
    // A task is offered whether or not sync is on: without it, the tasks page says why none can be added.
    listOfNotNull(AttachmentChoiceKind.PICTURE_MODE.takeIf { canMakePictures }, AttachmentChoiceKind.SCHEDULE_TASK, AttachmentChoiceKind.NEW_PROJECT),
    // What the next message asks for, and how replies are given.
    listOfNotNull(AttachmentChoiceKind.RESEARCH.takeIf { canResearch }, AttachmentChoiceKind.READ_ALOUD.takeIf { canReadAloud }),
).filter { it.isNotEmpty() }

/**
 * What the plus button opens: a small menu over the composer, its groups parted by a line. It is placed inside the
 * box that holds the plus button, which is what it opens from; with the keyboard up there is no room beneath the
 * composer, so it opens upwards.
 *
 * Every row closes the menu ([onDismiss]) and then acts ([onChoose]), so a picker is never opened under a menu. A row
 * that is on, a switch or picture mode, has a tick at its end.
 */
@Composable
internal fun AttachmentMenu(
    isOpen: Boolean,
    configuration: AttachmentMenuConfiguration,
    onChoose: (AttachmentChoiceKind) -> Unit,
    onDismiss: () -> Unit,
) {
    // Rounded as the composer it rests on is, on the card's own colour, and wide enough to read as a menu and not a list.
    DropdownMenu(
        expanded = isOpen,
        onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(min = HearthTheme.sizes.menuMinWidth),
        shape = HearthTheme.shapes.composer,
        containerColor = HearthTheme.colors.card,
    ) {
        configuration.groups.forEachIndexed { index, group ->
            if (index > 0) HorizontalDivider(color = HearthTheme.colors.line)
            group.forEach { choice ->
                AttachmentMenuRow(choice, configuration.isEnabled(choice), configuration.isOn(choice)) {
                    onDismiss()
                    onChoose(choice)
                }
            }
        }
    }
}

/**
 * One row of the menu: its symbol, its name and, while it is on, a tick. A switch is heard as on or off; any other
 * row that is on, as picture mode is, is heard as selected. The name is what a screen reader says for the row.
 */
@Composable
private fun AttachmentMenuRow(choice: AttachmentChoiceKind, isEnabled: Boolean, isOn: Boolean, onClick: () -> Unit) {
    val colors = HearthTheme.colors
    val iconSize = Modifier.size(HearthTheme.sizes.iconM)
    DropdownMenuItem(
        text = { Text(choice.title()) },
        onClick = onClick,
        modifier = Modifier.semantics {
            if (choice.isSwitch) toggleableState = ToggleableState(isOn) else if (isOn) selected = true
        },
        leadingIcon = { Icon(choice.icon, contentDescription = null, modifier = iconSize) },
        trailingIcon = if (isOn) ({ Icon(Icons.Outlined.Check, contentDescription = null, modifier = iconSize) }) else null,
        enabled = isEnabled,
        colors = MenuDefaults.itemColors(
            textColor = colors.ink,
            leadingIconColor = colors.ink,
            trailingIconColor = colors.pine,
            disabledTextColor = colors.ink.copy(alpha = DISABLED_ALPHA),
            disabledLeadingIconColor = colors.ink.copy(alpha = DISABLED_ALPHA),
            disabledTrailingIconColor = colors.pine.copy(alpha = DISABLED_ALPHA),
        ),
    )
}
