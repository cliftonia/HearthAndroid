package app.hearth.tags

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HapticKind
import app.hearth.designsystem.Haptics
import app.hearth.designsystem.HearthTheme
import app.hearth.designsystem.isLargeFont
import app.hearth.shared.ErrorDialog

/**
 * The sheet that tags a chat: a field that adds a tag, and beneath it every tag in use, ticked where the chat carries
 * it. A tap on one gives it to the chat or takes it away, and each change is saved as it is made.
 *
 * All it shows is the presenter's, so it is the same sheet after the phone is turned.
 */
@Composable
fun TagsSheet(presenter: TagsPresenter) {
    val viewModel by presenter.viewModel.collectAsStateWithLifecycle()
    val conversations by presenter.conversations.collectAsStateWithLifecycle()
    val rows = remember(viewModel.conversationId, viewModel.listedTags, conversations) { presenter.rows() }
    val isFull = remember(viewModel.conversationId, conversations) { presenter.isFull }
    val spacing = HearthTheme.spacing
    val sheetState = rememberModalBottomSheetState()
    // A sheet whose chat has gone, deleted on another device say, closes.
    LaunchedEffect(conversations) { presenter.chatChangedAction() }
    // Put away by a swipe or the back button, the sheet comes up again if the tag in its field could not be saved.
    LaunchedEffect(viewModel.refusedClosings) { if (viewModel.refusedClosings > 0) sheetState.show() }
    ModalBottomSheet(
        // Done, the back button and a swipe down all close it the same way: a tag typed and not entered is added first.
        onDismissRequest = presenter::closeAction,
        sheetState = sheetState,
        containerColor = HearthTheme.colors.paper,
        // No tint from elevation: the sheet is the same paper as the screen it rises over.
        tonalElevation = 0.dp,
    ) {
        TagsHeader(presenter::closeAction)
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = spacing.xxxl, end = spacing.xxxl, bottom = spacing.xxxl),
            verticalArrangement = Arrangement.spacedBy(spacing.xxxl),
        ) {
            TagField(viewModel.draft, isFull, presenter)
            if (rows.isNotEmpty()) TagRowsCard(rows, isFull, presenter::toggleAction)
        }
    }
    viewModel.error?.let { ErrorDialog(it, presenter::dismissErrorAction) }
}

/** The sheet's title, and Done at its end. There is nothing to cancel, as every change is already saved. */
@Composable
private fun TagsHeader(onDone: () -> Unit) {
    val spacing = HearthTheme.spacing
    Row(Modifier.fillMaxWidth().padding(start = spacing.screen, end = spacing.m, bottom = spacing.m), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.tags_title),
            color = HearthTheme.colors.ink,
            style = HearthTheme.type.title,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        TextButton(onClick = onDone) { Text(stringResource(R.string.tags_done), color = HearthTheme.colors.pine, style = HearthTheme.type.subheadStrong) }
    }
}

/**
 * The field a new tag is typed into. The keyboard's Done adds it and leaves the cursor in the field, ready for the
 * next; a comma typed adds it too. Once the chat carries as many tags as it may, the field cannot be typed into and a
 * line beneath it says why.
 */
@Composable
private fun TagField(draft: String, isFull: Boolean, presenter: TagsPresenter) {
    val label = stringResource(R.string.tags_add)
    Column(verticalArrangement = Arrangement.spacedBy(HearthTheme.spacing.m)) {
        OutlinedTextField(
            value = draft,
            onValueChange = presenter::draftAction,
            placeholder = { Text(label) },
            // What is left of a pasted list can still be read and changed once the chat is full.
            enabled = !isFull || draft.isNotEmpty(),
            singleLine = true,
            shape = HearthTheme.shapes.field,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Done),
            // Given an action of its own, Done does not put the keyboard away.
            keyboardActions = KeyboardActions(onDone = { presenter.submitAction() }),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        )
        if (isFull) {
            Text(
                stringResource(R.string.tags_limit),
                color = HearthTheme.colors.mute,
                style = HearthTheme.type.footnote,
                modifier = Modifier.padding(horizontal = HearthTheme.spacing.xs),
            )
        }
    }
}

/** The tags in one card, as they were listed when the sheet opened: those the chat carried, then the rest. */
@Composable
private fun TagRowsCard(rows: List<TagRowViewConfiguration>, isFull: Boolean, onToggle: (TagRowViewConfiguration) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(HearthTheme.shapes.card).background(HearthTheme.colors.card)) {
        rows.forEachIndexed { index, row ->
            // A tag the chat does not carry cannot be given to it once it carries as many as it may.
            TagRow(row, isEnabled = row.isOn || !isFull, isLast = index == rows.lastIndex) { onToggle(row) }
        }
    }
}

/** One tag: its name, how many chats carry it, and a tick if this chat does. It is read out as a box that is ticked or not. */
@Composable
private fun TagRow(row: TagRowViewConfiguration, isEnabled: Boolean, isLast: Boolean, onToggle: () -> Unit) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    val toggle = { _: Boolean ->
        Haptics.play(HapticKind.LIGHT)
        onToggle()
    }
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = row.isOn, enabled = isEnabled, role = Role.Checkbox, onValueChange = toggle)
            .padding(horizontal = spacing.xxxl, vertical = spacing.xxl),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.xl),
    ) {
        Icon(Icons.Outlined.LocalOffer, null, tint = colors.mute, modifier = Modifier.size(HearthTheme.sizes.iconM))
        // Large text is given a second line before the name is cut short.
        Text(
            row.name,
            color = if (isEnabled) colors.ink else colors.mute,
            style = HearthTheme.type.subhead,
            maxLines = if (isLargeFont()) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        val chats = pluralStringResource(R.plurals.tags_chat_count, row.count, row.count)
        Text(row.count.toString(), color = colors.mute, style = HearthTheme.type.footnote, modifier = Modifier.semantics { contentDescription = chats })
        // The tick keeps its place when it is not shown, so every name has the same room.
        Icon(Icons.Outlined.Check, null, tint = if (row.isOn) colors.pine else Color.Transparent, modifier = Modifier.size(HearthTheme.sizes.iconM))
    }
    if (!isLast) HorizontalDivider(Modifier.padding(start = spacing.xxxl), thickness = HearthTheme.strokes.hairline, color = colors.line)
}
