package app.hearth.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HearthSheetHeader
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.PromptId
import app.hearth.domain.SavedPrompt

// Saved prompts as the composer shows them: the list a slash opens, and the sheet that asks for a prompt's blanks.

/** What the composer shows of the saved prompts: the list above its field, and the sheet that asks for blanks. */
@Composable
internal fun ComposerPrompts(viewModel: ChatViewModel, presenter: ChatPresenter) {
    val prompts by presenter.prompts.collectAsStateWithLifecycle()
    PromptMenu(viewModel.promptMatches(prompts), viewModel.isPromptHintShown(prompts), presenter::choosePromptAction)
    viewModel.promptBlanks?.let { PromptBlanksSheet(it, presenter::insertPromptBlanksAction, presenter::cancelPromptBlanksAction) }
}

/**
 * The saved prompts that match what is written, listed in the composer above its field, so that the field keeps the
 * keyboard while the list narrows. Tapping one chooses it. Past a few rows the list scrolls. With [showsHint], a line
 * in their place says that none are saved yet and where to add one.
 */
@Composable
internal fun PromptMenu(prompts: List<SavedPrompt>, showsHint: Boolean, onChoose: (PromptId) -> Unit) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    if (showsHint) {
        Text(
            stringResource(R.string.prompts_empty_hint),
            color = colors.mute,
            style = HearthTheme.type.footnoteSnug,
            modifier = Modifier.padding(start = spacing.m, end = spacing.m, bottom = spacing.m),
        )
    }
    if (prompts.isEmpty()) return
    val title = stringResource(R.string.prompts_menu)
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = HearthTheme.sizes.fieldMaxHeight)
            .verticalScroll(rememberScrollState())
            .semantics { paneTitle = title },
    ) {
        prompts.forEach { prompt ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = HearthTheme.sizes.touchTarget)
                    .clickable(role = Role.Button) { onChoose(prompt.id) }
                    .padding(horizontal = spacing.m, vertical = spacing.xs)
                    // Heard once, as the name and then what it begins with.
                    .clearAndSetSemantics {
                        contentDescription = "${prompt.name}, ${prompt.firstLine}"
                        role = Role.Button
                    },
                verticalArrangement = Arrangement.Center,
            ) {
                Text(prompt.name, color = colors.ink, style = HearthTheme.type.subhead, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(prompt.firstLine, color = colors.mute, style = HearthTheme.type.footnoteSnug, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    HorizontalDivider(Modifier.padding(bottom = spacing.m), color = colors.line)
}

/** Keeps what was typed for each blank as a plain map, which the phone can save. */
private val BlankValuesSaver = Saver<SnapshotStateMap<String, String>, HashMap<String, String>>(
    save = { HashMap(it) },
    restore = { saved -> mutableStateMapOf<String, String>().apply { putAll(saved) } },
)

/**
 * Asks for the blanks of a chosen prompt, one field each, named as the prompt names them. The keyboard's action moves
 * to the next blank, and from the last writes the prompt into the composer, as Insert does. A blank left empty is
 * filled with nothing; closing the sheet leaves the composer as it was.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PromptBlanksSheet(request: PromptBlanksRequest, onInsert: (Map<String, String>) -> Unit, onDismiss: () -> Unit) {
    val spacing = HearthTheme.spacing
    val focusManager = LocalFocusManager.current
    val first = remember { FocusRequester() }
    // Kept through a turn of the phone, when the screen is drawn afresh, and begun again for another prompt.
    val values = rememberSaveable(request, saver = BlankValuesSaver) { mutableStateMapOf() }
    val insert = { onInsert(values.toMap()) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = HearthTheme.colors.paper,
        // No tint from elevation: the sheet is the same paper as the screen it rises over.
        tonalElevation = 0.dp,
    ) {
        HearthSheetHeader(stringResource(R.string.prompts_blanks_title))
        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(start = spacing.screen, end = spacing.screen, bottom = spacing.screen),
            verticalArrangement = Arrangement.spacedBy(spacing.m),
        ) {
            request.names.forEachIndexed { index, name ->
                val isLast = index == request.names.lastIndex
                OutlinedTextField(
                    value = values[name].orEmpty(),
                    onValueChange = { values[name] = it },
                    label = { Text(name) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        // A blank is filled into the middle of a sentence as often as it begins one.
                        capitalization = KeyboardCapitalization.None,
                        imeAction = if (isLast) ImeAction.Done else ImeAction.Next,
                    ),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }, onDone = { insert() }),
                    modifier = if (index == 0) Modifier.fillMaxWidth().focusRequester(first) else Modifier.fillMaxWidth(),
                )
            }
            Text(stringResource(R.string.prompts_blanks_hint), color = HearthTheme.colors.mute, style = HearthTheme.type.footnoteSnug)
            Button(onClick = insert, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.prompts_blanks_insert)) }
        }
    }
    // The first blank takes the keyboard as the sheet opens.
    LaunchedEffect(request) { runCatching { first.requestFocus() } }
}
