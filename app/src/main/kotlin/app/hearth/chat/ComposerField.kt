package app.hearth.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import app.hearth.designsystem.HearthTheme

// The field of the composer: the words of the draft, the place of the cursor in them, and how they are drawn.

/** The composer's text as the field holds it, with the place of the cursor, and the ways to change either. */
internal class DraftField(val value: TextFieldValue, val onChange: (TextFieldValue) -> Unit, val moveCursorToEnd: () -> Unit)

/**
 * Keeps the field in step with the draft, as a field given plain text keeps itself: the words are always the
 * draft's, and the place of the cursor is the field's own. Holding the cursor here is what lets it be put after
 * words that did not come from the keyboard.
 */
@Composable
internal fun rememberDraftField(draft: String, onChange: (String) -> Unit): DraftField {
    var held by remember { mutableStateOf(TextFieldValue(draft)) }
    val shown = held.copy(text = draft)
    SideEffect {
        if (shown.selection != held.selection || shown.composition != held.composition) held = shown
    }
    // What the keyboard last gave, so that moving the cursor alone is not reported as a change of words.
    var lastText by remember(draft) { mutableStateOf(draft) }
    return DraftField(
        value = shown,
        onChange = { changed ->
            held = changed
            val hasNewWords = lastText != changed.text
            lastText = changed.text
            if (hasNewWords) onChange(changed.text)
        },
        moveCursorToEnd = { held = TextFieldValue(draft, TextRange(draft.length)) },
    )
}

/** The field itself, saying [placeholder] while it is empty. */
@Composable
internal fun DraftTextField(
    field: DraftField,
    placeholder: String,
    focusRequester: FocusRequester,
    onFocusChange: (Boolean) -> Unit,
    onSend: () -> Unit,
) {
    val colors = HearthTheme.colors
    BasicTextField(
        value = field.value,
        onValueChange = field.onChange,
        textStyle = HearthTheme.type.input.copy(color = colors.ink),
        cursorBrush = SolidColor(colors.pine),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier
            .heightIn(min = HearthTheme.sizes.fieldMinHeight, max = HearthTheme.sizes.fieldMaxHeight)
            .padding(horizontal = HearthTheme.spacing.m)
            .focusRequester(focusRequester)
            .onFocusChanged { onFocusChange(it.isFocused) }
            // Enter on a keyboard plugged into the phone sends; Shift and Enter is a new line.
            .sendsOnHardwareEnter(onSend)
            .semantics { contentDescription = placeholder },
        decorationBox = { innerField ->
            Box {
                // Where the resting row is too narrow for all of it, it ends in an ellipsis, not at a word.
                if (field.value.text.isEmpty()) {
                    Text(
                        placeholder,
                        color = colors.mute,
                        style = HearthTheme.type.inputHint,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                innerField()
            }
        },
    )
}
