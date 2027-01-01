package app.hearth.drawer

import app.hearth.domain.ChatSearchInteractor
import app.hearth.domain.ChatSearchResult
import app.hearth.domain.ChatSearchScope
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.MessageId
import app.hearth.domain.MessageRole
import app.hearth.domain.ProjectId

/**
 * What the chat list searches with: the search itself, which reads every message of every chat and so is run away
 * from the main thread, and how long the typing must pause before it is. A test gives a search of its own.
 */
class DrawerSearch(
    /**
     * The chats that answer the words typed, best first. It is given every chat and told which are wanted, all of
     * them or those of one project or tag, so that what it read of them is kept when either changes.
     */
    val results: suspend (query: String, conversations: List<Conversation>, scope: ChatSearchScope) -> List<ChatSearchResult>,
    /** Gives up what the search kept in memory of the chats. */
    val forget: () -> Unit,
    /**
     * The chats with a message that means something close to the words typed, closest first, leaving out the chats
     * given: those the words already found. Nothing unless searching by meaning is on and ready; the coordinator
     * gives it.
     */
    val related: suspend (query: String, conversations: List<Conversation>, projectId: ProjectId?, excluded: Set<ConversationId>) -> List<ChatSearchResult> =
        { _, _, _, _ -> emptyList() },
) {
    companion object {
        /** How long the typing must pause before the chats are searched. */
        const val DEBOUNCE_MILLIS = 200L

        /**
         * The search over the saved chats, kept in memory by one [ChatSearchInteractor], and after it the search by
         * meaning it is given, if it is given one.
         */
        fun live(
            related: suspend (String, List<Conversation>, ProjectId?, Set<ConversationId>) -> List<ChatSearchResult> = { _, _, _, _ -> emptyList() },
        ): DrawerSearch {
            val interactor = ChatSearchInteractor()
            return DrawerSearch(interactor::results, interactor::forget, related)
        }
    }
}

/** One chat a search found, as a row: the chat, and beneath it the line of the message that best answers the search. */
data class DrawerSearchResult(
    val row: DrawerRow,
    /** The message found; `null` for a chat found by its title or a tag alone. */
    val match: DrawerSearchMatch?,
    /** The tag the chat was found by, shown beneath its title where no message was found; `null` otherwise. */
    val tag: String? = null,
)

/** The message a search found in a chat, as the line beneath the chat's title shows it. */
data class DrawerSearchMatch(
    /** The message, which the chat is opened at. */
    val messageId: MessageId,
    /** Who wrote it: the user, or the app. */
    val role: MessageRole,
    /** The part of the message around the words searched for, on one line. */
    val snippet: String,
    /** Where the words searched for stand in [snippet], counted in UTF-16 units, for showing them stronger. */
    val emphasis: List<IntRange>,
)

/**
 * All a search has to list: the chats the words found, and beneath them those found by what they mean.
 */
data class DrawerSearchListing(
    /** The chats the words found, best first. */
    val found: List<DrawerSearchResult>,
    /** The chats found by what they mean, closest first; none while searching by meaning is off or has found none. */
    val related: List<DrawerSearchResult>,
    /** Whether the chats found by what they mean are still being asked for. */
    val isRelatedPending: Boolean,
) {
    /**
     * Whether it is to be said that no chat was found: neither the words nor the meaning found one, and the chats
     * found by meaning are not still awaited.
     */
    val isEmpty: Boolean get() = found.isEmpty() && related.isEmpty() && !isRelatedPending
}

/**
 * What a search is run again for: the words typed, the project and the tag being looked at, whether the list can be
 * seen, and the chats as they stand.
 */
data class DrawerSearchKey(
    val query: String,
    val projectId: ProjectId?,
    /** The tag whose chats alone are searched, as it is shown; `null` for every chat. */
    val tag: String?,
    val isOnScreen: Boolean,
    /** When each chat listed last changed, in the list's order; empty while nothing is searched for or the list is out of sight. */
    val stamps: List<Long>,
)
