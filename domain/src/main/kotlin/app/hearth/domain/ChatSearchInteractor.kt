package app.hearth.domain

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Searches the saved chats away from the main thread, keeping what it read of them for as long as they stay the
 * same, so that each letter typed is answered from memory and the chats are read again only once one has changed.
 *
 * Reading the chats does not depend on what is searched for, so it is not given up when the search that began it
 * is overtaken: the searches that overlap wait for the one reading. It is given up when the chats are asked for in
 * another state, since nothing wants what it would give: one reading is under way at most, however fast the chats
 * change. A reading that fails is not kept, so the next search reads again. Nothing is written to disk: what was
 * read is kept in memory, and given up when the search is over.
 *
 * @param background Where the chats are read and searched.
 * @param read Reads the chats into what is searched, giving up with a `CancellationException` once the function
 *   it is handed says the reading is no longer wanted. A test counts the readings through it.
 */
class ChatSearchInteractor(
    private val background: CoroutineContext = Dispatchers.Default,
    private val read: (List<Conversation>, isCancelled: () -> Boolean) -> ChatSearchIndex = { chats, isCancelled ->
        ChatSearchIndex(chats, isCancelled = isCancelled)
    },
) {
    /**
     * What tells one state of a chat from another without comparing all it holds: the store stamps a chat anew
     * with every change it saves, a new title and new messages included.
     */
    private data class Stamp(val id: ConversationId, val modifiedAt: Long)

    /** Readings run here, in a task of their own, which the search that began one cannot cancel. */
    private val scope = CoroutineScope(SupervisorJob() + background)
    private val lock = Any()

    /** What was last read, and the chats it was read from. */
    private var index: ChatSearchIndex? = null
    private var stamps = emptyList<Stamp>()

    /** The reading under way, and the chats it reads. */
    private var reading: Deferred<ChatSearchIndex>? = null
    private var readingStamps = emptyList<Stamp>()

    /**
     * The chats that answer the query, best first. A search that is cancelled, before the chats have been read or
     * once they have, ends there and gives nothing; so does one waiting for a reading that a search over the chats
     * in another state took the place of. A reading that fails throws what it failed with.
     *
     * @param conversations Every chat, whichever of them are wanted, so that what was read of them is kept when the
     *   project or the tag looked at changes.
     * @param scope The project or the tag whose chats alone are wanted.
     */
    suspend fun results(query: String, conversations: List<Conversation>, scope: ChatSearchScope): List<ChatSearchResult> {
        val index = index(conversations)
        return withContext(background) { index.results(query, scope) { !isActive } }
    }

    /**
     * Gives up what was read of the chats, as when nothing is being searched for any longer. A reading under way
     * still answers the searches waiting for it, and is then let go.
     */
    fun forget() = synchronized(lock) {
        index = null
        stamps = emptyList()
        reading = null
        readingStamps = emptyList()
    }

    /**
     * What was read of the chats as they now stand: what is kept, the reading under way, or a new reading, which
     * takes the place of one under way over the chats in another state.
     */
    private suspend fun index(conversations: List<Conversation>): ChatSearchIndex {
        val current = conversations.map { Stamp(it.id, it.modifiedAt) }
        val task = synchronized(lock) {
            index?.takeIf { current == stamps }?.let { return it }
            reading?.takeIf { current == readingStamps } ?: begin(conversations, current)
        }
        val built = task.await()
        // Kept unless the chats changed, or everything was given up, while they were being read.
        synchronized(lock) {
            if (reading === task) {
                index = built
                stamps = current
                reading = null
                readingStamps = emptyList()
            }
        }
        return built
    }

    /** Begins a reading in place of whatever reading is under way. Called with [lock] held. */
    private fun begin(conversations: List<Conversation>, current: List<Stamp>): Deferred<ChatSearchIndex> {
        reading?.cancel()
        val task = scope.async { read(conversations) { !isActive } }
        reading = task
        readingStamps = current
        // A reading that failed, or was given up, is not waited for by the next search: that one reads again.
        task.invokeOnCompletion { failure ->
            if (failure != null) synchronized(lock) {
                if (reading === task) {
                    reading = null
                    readingStamps = emptyList()
                }
            }
        }
        return task
    }
}
