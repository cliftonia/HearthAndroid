package app.hearth.chat

import androidx.annotation.StringRes
import app.hearth.R

/** What the words shown in the empty composer depend on. */
internal data class ComposerPlaceholderState(
    /** Whether the next message asks for a picture. */
    val isPictureMode: Boolean = false,
    /** Whether a photo is waiting to go with the message. */
    val hasPendingImages: Boolean = false,
    /** Whether the chat already holds a picture the app made. */
    val hasPicture: Boolean = false,
    /** Whether the next message is researched. */
    val isResearchChosen: Boolean = false,
    /** Whether the composer has opened out to be written in. */
    val isExpanded: Boolean = false,
    /** Whether the chat has begun. */
    val hasMessages: Boolean = false,
)

/**
 * The words shown in the composer while nothing is written in it.
 *
 * Picture mode and research say what the next message will do, at rest and opened out alike. Otherwise, at rest the
 * composer says what can be done with it, hold to talk among them; once opened out it asks how it can help in a chat
 * that has not begun, and for a reply in one that has.
 */
@StringRes
internal fun composerPlaceholder(state: ComposerPlaceholderState): Int = when {
    // With a picture already made, what is typed is taken to be about it unless it plainly starts another.
    state.isPictureMode && !state.hasPendingImages && state.hasPicture -> R.string.picture_follow_up_placeholder
    state.isPictureMode && !state.hasPendingImages -> R.string.picture_placeholder
    state.isPictureMode -> R.string.picture_change_placeholder
    // Research says so in the field too, where it shows even while the composer is at rest.
    state.isResearchChosen -> R.string.research_placeholder
    !state.isExpanded && state.hasMessages -> R.string.composer_placeholder_reply
    !state.isExpanded -> R.string.composer_placeholder_resting
    state.hasMessages -> R.string.composer_placeholder_writing_reply
    else -> R.string.composer_placeholder_writing_new
}
