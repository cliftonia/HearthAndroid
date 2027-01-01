package app.hearth.chat

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.MoreHoriz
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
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
 * What the menu offers and how each choice stands: the groups of rows it opens with, the rows that More leads to,
 * each in the order it is offered, whether a choice can be made, and whether a switch, or a row such as picture
 * mode, is on.
 */
internal class AttachmentMenuConfiguration(
    val groups: List<List<AttachmentChoiceKind>>,
    val more: List<AttachmentChoiceKind>,
    val isEnabled: (AttachmentChoiceKind) -> Boolean,
    val isOn: (AttachmentChoiceKind) -> Boolean,
    /** The personas a chat that has not begun can be given; `null` where none can be chosen. */
    val personas: PersonaChoices? = null,
)

/** The lists the menu can show, one at a time. */
private enum class AttachmentPageKind { MAIN, PERSONAS, MORE }

/**
 * The groups the plus button's menu opens with, in the order they are offered: the things to add and the project
 * they may belong to, then a picture to make. They are few, so that the menu stands clear of the keyboard. A choice
 * the phone or the servers cannot honour is left out, and a group left with nothing is too.
 */
internal fun attachmentMenuGroups(hasCamera: Boolean, canMakePictures: Boolean): List<List<AttachmentChoiceKind>> = listOf(
    listOfNotNull(
        AttachmentChoiceKind.CAMERA.takeIf { hasCamera },
        AttachmentChoiceKind.PHOTO_LIBRARY,
        AttachmentChoiceKind.FILE,
        AttachmentChoiceKind.NEW_PROJECT,
    ),
    listOfNotNull(AttachmentChoiceKind.PICTURE_MODE.takeIf { canMakePictures }),
).filter { it.isNotEmpty() }

/**
 * What More leads to: a task to schedule, then what the next message asks for and how replies are given. A task is
 * offered whether or not sync is on: without it, the tasks page says why none can be added.
 */
internal fun attachmentMenuMore(canResearch: Boolean, canReadAloud: Boolean): List<AttachmentChoiceKind> = listOfNotNull(
    AttachmentChoiceKind.SCHEDULE_TASK,
    AttachmentChoiceKind.RESEARCH.takeIf { canResearch },
    AttachmentChoiceKind.READ_ALOUD.takeIf { canReadAloud },
)

/**
 * What the plus button opens: a small menu over the composer, its groups parted by a line, and a last row, More, that
 * leads to the rest. It is placed inside the box that holds the plus button, which is what it opens from; with the
 * keyboard up there is no room beneath the composer, so it opens upwards.
 *
 * Every choice closes the menu ([onDismiss]) and then acts ([onChoose]), so a picker is never opened under a menu. A
 * row that is on, a switch or picture mode, has a tick at its end.
 */
@Composable
internal fun AttachmentMenu(
    isOpen: Boolean,
    configuration: AttachmentMenuConfiguration,
    onChoose: (AttachmentChoiceKind) -> Unit,
    onDismiss: () -> Unit,
) {
    var page by remember { mutableStateOf(AttachmentPageKind.MAIN) }
    // Opened again, the menu begins with its first rows.
    LaunchedEffect(isOpen) { if (isOpen) page = AttachmentPageKind.MAIN }
    val personas = configuration.personas
    val row: @Composable (AttachmentChoiceKind) -> Unit = { choice ->
        AttachmentMenuRow(choice, configuration.isEnabled(choice), configuration.isOn(choice)) {
            onDismiss()
            onChoose(choice)
        }
    }
    // Rounded as the composer it rests on is, on the card's own colour, and wide enough to read as a menu and not a list.
    DropdownMenu(
        expanded = isOpen,
        onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(min = HearthTheme.sizes.menuMinWidth),
        shape = HearthTheme.shapes.composer,
        containerColor = HearthTheme.colors.card,
    ) {
        when {
            page == AttachmentPageKind.MORE -> {
                MoreRow(stringResource(R.string.composer_more), Icons.AutoMirrored.Outlined.ArrowBack) { page = AttachmentPageKind.MAIN }
                HorizontalDivider(color = HearthTheme.colors.line)
                configuration.more.forEach { row(it) }
            }
            page == AttachmentPageKind.PERSONAS && personas != null -> {
                MoreRow(stringResource(R.string.personas_persona), Icons.AutoMirrored.Outlined.ArrowBack) { page = AttachmentPageKind.MAIN }
                HorizontalDivider(color = HearthTheme.colors.line)
                PersonaMenuRows(personas, onDismiss)
            }
            else -> {
                configuration.groups.forEachIndexed { index, group ->
                    if (index > 0) HorizontalDivider(color = HearthTheme.colors.line)
                    group.forEach { row(it) }
                }
                // With no picture to make, what leads further is a group by itself.
                if (configuration.groups.size == 1) HorizontalDivider(color = HearthTheme.colors.line)
                if (personas != null) {
                    MoreRow(stringResource(R.string.personas_persona), PersonaIcon, value = personas.chosenName) { page = AttachmentPageKind.PERSONAS }
                }
                MoreRow(stringResource(R.string.composer_more), Icons.Outlined.MoreHoriz, value = "") { page = AttachmentPageKind.MORE }
            }
        }
    }
}

/**
 * A row that leads to another list of the menu, with a chevron at its end and before it [value], what is chosen there;
 * or, with no [value] at all, the row that leads back.
 */
@Composable
private fun MoreRow(title: String, icon: ImageVector, value: String? = null, onClick: () -> Unit) {
    val iconSize = Modifier.size(HearthTheme.sizes.iconM)
    val description = if (value.isNullOrEmpty()) title else stringResource(R.string.saved_list_row, title, value)
    DropdownMenuItem(
        text = { Text(title) },
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = description },
        leadingIcon = { Icon(icon, contentDescription = null, modifier = iconSize) },
        trailingIcon = if (value != null) {
            {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(value, style = HearthTheme.type.footnoteSnug, maxLines = 1)
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, modifier = iconSize)
                }
            }
        } else {
            null
        },
        colors = MenuDefaults.itemColors(
            textColor = HearthTheme.colors.ink,
            leadingIconColor = HearthTheme.colors.ink,
            trailingIconColor = HearthTheme.colors.mute,
        ),
    )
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
