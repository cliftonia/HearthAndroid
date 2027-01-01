package app.hearth.chat

import app.hearth.domain.Conversation
import app.hearth.domain.Message
import app.hearth.domain.MessageId
import app.hearth.domain.MarkdownPlainText
import app.hearth.domain.collapsingWhitespace
import app.hearth.domain.firstCodePoints
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Bookmarking messages of the open chat, listing those bookmarked, and going back to one of them.

/**
 * The bookmarked messages of the thread on screen, in its order. Those in a version of the chat that was set aside
 * keep their bookmarks, and are listed again once their version is shown.
 */
val ChatViewModel.bookmarks: List<Message> get() = conversation.messages.filter { it.isBookmarked }

/**
 * Bookmarks a message of the thread on screen, or takes its bookmark away, and saves the chat. Taking the last one
 * away closes the list, which has nothing left to show.
 */
fun ChatPresenter.toggleBookmarkAction(id: MessageId) {
    state.update { current ->
        val message = current.conversation.messages.firstOrNull { it.id == id } ?: return
        val conversation = current.conversation.replacing(message.bookmarked(if (message.isBookmarked) null else now()))
        current.copy(conversation = conversation, isBookmarksPresented = current.isBookmarksPresented && conversation.messages.any { it.isBookmarked })
    }
    // A turn still winding up in a chat that was left and opened again saves the bookmark as it now is, not as it was left.
    val at = state.value.conversation.messages.firstOrNull { it.id == id }?.bookmarkedAt
    for (left in leftBookmarks) if (id in left.value) left.setValue(left.value + (id to at))
    // A reply on its way is saved, with the rest of the chat as it then stands, when its turn ends.
    if (!state.value.isStreaming) scope.launch { save(state.value.conversation) }
}

/**
 * What the list shows of a bookmarked message: its words on one line without Markdown's marks, so that the two lines
 * shown are its first words and not its first two paragraphs, or, for one sent without words, what it holds in their place: [picture], the word
 * for a picture in the user's language, or the name of its first file. Only the beginning of a message is read
 * ([BOOKMARK_SNIPPET_LIMIT]): the row shows two lines of it, and a long one is not gone through to show them.
 */
internal fun Message.bookmarkSnippet(picture: String): String = when {
    text.isNotEmpty() -> MarkdownPlainText.plain(text.firstCodePoints(BOOKMARK_SNIPPET_LIMIT)).collapsingWhitespace
    images.isNotEmpty() -> picture
    else -> documents.firstOrNull()?.name.orEmpty()
}

/** The most of a bookmarked message that is read for the line shown of it, in characters. */
internal const val BOOKMARK_SNIPPET_LIMIT = 2_000

/** Opens the list of the chat's bookmarked messages, from the chat's menu. */
fun ChatPresenter.bookmarksAction() = state.update { if (it.bookmarks.isEmpty()) it else it.copy(isBookmarksPresented = true) }

/** Closes the list, leaving the chat where it was. */
fun ChatPresenter.dismissBookmarksAction() = state.update { it.copy(isBookmarksPresented = false) }

/** Closes the list and asks the conversation to scroll to the given message ([jumpAction]). */
fun ChatPresenter.showBookmarkAction(id: MessageId) {
    dismissBookmarksAction()
    jumpAction(id)
}

/**
 * The bookmarks a chat had on screen as it was left while its reply was being written, for the turn to save as it
 * winds up: one set or taken away meanwhile had been saved nowhere. They are handed over once. [visit] is the
 * presenter's count of conversations shown as the turn began, which is the count the chat was left at.
 *
 * [standIn] is an attempt that came to nothing and the message kept in its place, if there is one: the picture asked
 * for again, which is still in the saved copy. It takes the bookmark its attempt was left with.
 */
internal fun ChatPresenter.takeLeftBookmarks(visit: Int, standIn: Pair<MessageId, MessageId>? = null): Map<MessageId, Long?> {
    val marks = leftBookmarks.remove(visit).orEmpty()
    return if (standIn != null && standIn.first in marks) marks + (standIn.second to marks[standIn.first]) else marks
}

/** A copy whose messages have the given bookmarks; a message none is given for keeps its own. */
internal fun Conversation.bookmarkedAs(marks: Map<MessageId, Long?>): Conversation =
    if (marks.isEmpty()) this else copy(messages = messages.map { if (it.id in marks) it.bookmarked(marks[it.id]) else it })
