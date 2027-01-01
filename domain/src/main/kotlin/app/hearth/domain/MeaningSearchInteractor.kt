package app.hearth.domain

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps the index of what the chats mean, and searches it: the chats are read into it a few messages at a time by
 * an embedding model on the user's own chat server, and what is typed is compared with what was read.
 *
 * The index is kept in memory once it has been read from its file, and written back as it grows. Only chats that
 * are new or changed since they were read, by their stamp, are read again, and of those only the messages whose
 * words changed; chats that have gone are let go of, and private chats are never read. Neither a chat's words nor
 * what is searched for is logged or kept. The reading itself is in `MeaningSearchInteractorReading.kt`.
 *
 * Everything here runs one step at a time on [background], whoever calls it, so the index is never changed by two
 * at once; while one call waits for the server, another may run, which is what [generation] is for.
 *
 * @param background Where the chats are read and searched: never the main thread.
 * @param queryTimeoutMillis How long the server is given for what was typed. A test gives its own.
 * @param log Told what went wrong, by the kind of failure alone and never by a word of a chat or of a search.
 * @param now The time in milliseconds, for writing the file as the reading goes on. A test gives its own.
 */
class MeaningSearchInteractor(
    internal val provider: MeaningSearchDataProvider,
    background: CoroutineDispatcher = Dispatchers.Default,
    private val queryTimeoutMillis: Long = QUERY_TIMEOUT_MILLIS,
    internal val log: (String) -> Unit = {},
    internal val now: () -> Long = System::currentTimeMillis,
) {
    /** Where the vectors are made: the chat server, and the embedding model on it. */
    data class Target(val baseUrl: String, val model: String)

    /** How a reading of the chats ended. */
    enum class PassEndKind {
        /** Every chat is read. */
        FINISHED,

        /** It was asked to wait, as while a reply is being written; there is more to read. */
        PAUSED,

        /** It gave up: the server did not answer, the index was cleared meanwhile, or the model is not one to use. */
        STOPPED,
    }

    /**
     * What a reading asks, and tells, as it goes. The two questions are asked away from the main thread, and must be
     * safe to answer there.
     */
    class Hooks(
        /** Whether the reading is to wait. While it says so nothing is sent, and the reading ends. */
        val isPaused: () -> Boolean = { false },
        /** Whether a chat is still there and not private, by the chats as they are now and not as they were when the reading began. */
        val isWanted: (ConversationId) -> Boolean = { true },
        /** Told how much has been read, as the reading begins and after each chat. */
        val onProgress: suspend (MeaningIndexProgress) -> Unit = {},
    )

    /** A chat that may be read, with its identifier as the index knows it. */
    internal class KeyedChat(val key: UUID, val chat: Conversation)

    /** One step at a time, as an actor takes them. */
    internal val confined = background.limitedParallelism(1)

    /** What has been read; `null` until the file has been looked for, and when there is nothing. */
    internal var index: MeaningIndex? = null
    private var hasReadFile = false

    /**
     * What has been read of the projects' reference files (`MeaningSearchInteractorDocuments.kt`), kept and cleared
     * with the chats' index; `null` until its file has been looked for, and when there is nothing.
     */
    internal var passages: PassageIndex? = null
    internal var isReadingDocuments = false

    /** How many passages were read, and files let go of, since the passages' file was last written, and when that was. */
    internal var unsavedPassageCount = 0
    internal var passagesSavedAt = 0L

    /** The files the server refused, each with its text's fingerprint then: not asked about again until it changes. */
    internal val triedDocuments = mutableMapOf<UUID, Long>()

    /**
     * Counts the times the index was cleared or begun again for another model, so that a reading under way then
     * adds nothing to the new one.
     */
    internal var generation = 0
        private set
    private var isUpdating = false

    /** How many messages were read, and chats let go of, since the file was last written. */
    internal var unsavedCount = 0

    /** When the file was last written, or the reading under way began if that was later. */
    internal var savedAt = 0L

    /**
     * The chats the server refused, each with its stamp then: not asked about again until it changes. Kept only
     * while the app runs, so that a server put right is asked again at the next launch.
     */
    internal val tried = mutableMapOf<UUID, Long>()

    /**
     * Reads into the index the chats that are new or changed since they were read, the most lately active first,
     * and lets go of those that have gone or become private. It stops quietly when the server does not answer;
     * what was read by then is kept, and the next reading goes on from there. A chat the server refuses is passed
     * over, and the reading goes on with the next. One reading runs at a time: asked for during another, it gives
     * up at once. A caller that is cancelled is cancelled here too, and nothing more is kept.
     */
    suspend fun update(conversations: List<Conversation>, target: Target, hooks: Hooks = Hooks()): PassEndKind = withContext(confined) {
        if (!EmbeddingModelRule.allows(target.model) || isUpdating) return@withContext PassEndKind.STOPPED
        isUpdating = true
        try {
            val chats = conversations.filter { !it.isPrivate }.mapNotNull(::keyed)
            try {
                pass(chats, target, hooks)
            } catch (changed: LengthChanged) {
                // The vectors are of a new length: everything is read again, once.
                index = MeaningIndex(target.model, MeaningIndex.fingerprint(target.baseUrl))
                tried.clear()
                try {
                    pass(chats, target, hooks)
                } catch (again: LengthChanged) {
                    PassEndKind.STOPPED
                }
            }
        } finally {
            isUpdating = false
        }
    }

    /** Forgets everything read and removes the file. A reading under way adds nothing more. */
    suspend fun clear() = withContext(confined) {
        generation += 1
        index = null
        passages = null
        tried.clear()
        triedDocuments.clear()
        unsavedCount = 0
        unsavedPassageCount = 0
        hasReadFile = true
        provider.delete()
    }

    /**
     * Writes the file now if anything was read or let go of since it was last written, as when the app goes out of
     * sight and may not come back. A reading under way goes on.
     */
    suspend fun saveUnsaved() = withContext(confined) {
        if (unsavedCount > 0) save(generation)
        if (unsavedPassageCount > 0) savePassages(generation)
    }

    /**
     * The index for the given model on the given server: what is kept, read from the file the first time, or an
     * empty one where what is kept was made with another model or on another server. Returns what was kept before.
     * The index of passages goes with it: vectors of two models, or of two servers, cannot be compared.
     */
    internal fun currentIndex(target: Target): MeaningIndex? {
        readFiles()
        val before = index
        if (passages?.isMadeBy(target.model, target.baseUrl) != true) {
            triedDocuments.clear()
            // Passages made with another model or on another server are reason enough to write their file again.
            unsavedPassageCount = if (passages == null) 0 else 1
            passages = PassageIndex(target.model, MeaningIndex.fingerprint(target.baseUrl))
        }
        if (before?.isMadeBy(target.model, target.baseUrl) != true) {
            // A reading under way was for the other model or server: what it has still to bring is not for this index.
            generation += 1
            tried.clear()
            unsavedCount = 0
            index = MeaningIndex(target.model, MeaningIndex.fingerprint(target.baseUrl))
        }
        return before
    }

    /** Reads both indexes from their files, the first time anything is asked of them. */
    internal fun readFiles() {
        if (hasReadFile) return
        // Said first, so that a file that cannot be read is not asked for again by every reading and search.
        hasReadFile = true
        index = loaded("The index for search by meaning") { provider.load()?.let(::meaningIndex) }
        passages = loaded("The index of passages") { provider.loadPassages()?.let(::passageIndex) }
    }

    /** An index as its file holds it. A file that cannot be read, or is too large to hold, is logged and is no index. */
    private fun <Index> loaded(name: String, read: () -> Index?): Index? = try {
        read()
    } catch (failure: Exception) {
        unread(name, failure)
    } catch (failure: OutOfMemoryError) {
        unread(name, failure)
    }

    private fun unread(name: String, failure: Throwable): Nothing? {
        log("$name could not be read: ${failure.javaClass.simpleName}")
        return null
    }

    /**
     * Whether enough was read, or enough time has gone by with something read, for a file to be written: the chats'
     * by default, the passages' by its own count and time.
     */
    internal fun isSaveDue(unsaved: Int = unsavedCount, since: Long = savedAt): Boolean =
        unsaved >= SAVE_INTERVAL || (unsaved > 0 && now() - since >= SAVE_INTERVAL_MILLIS)

    /**
     * Writes the file, unless the index was cleared since the reading began. A file that cannot be written is
     * logged, and written with whatever is read next.
     */
    internal suspend fun save(generation: Int) {
        val current = index
        if (generation != this.generation || current == null) return
        unsavedCount = 0
        savedAt = now()
        write(generation, "The index for search by meaning") { provider.save(current.fileBytes()) }
    }

    /** Writes the file of the passages' index, under the same rule. */
    internal suspend fun savePassages(generation: Int) {
        val current = passages
        if (generation != this.generation || current == null) return
        unsavedPassageCount = 0
        passagesSavedAt = now()
        write(generation, "The index of passages") { provider.savePassages(current.fileBytes()) }
    }

    /** Writes one index's file, logging a failure by its kind, and removes the files again if they were cleared meanwhile. */
    private suspend fun write(generation: Int, name: String, write: suspend () -> Unit) {
        try {
            write()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            log("$name could not be written: ${failure.javaClass.simpleName}")
        } catch (failure: OutOfMemoryError) {
            // The file's bytes are made whole before they are written, and an index may be too large for that.
            log("$name could not be written: ${failure.javaClass.simpleName}")
        }
        // Cleared while it was being written: the file goes again.
        if (generation != this.generation) {
            try {
                provider.delete()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                log("$name could not be removed: ${failure.javaClass.simpleName}")
            }
        }
    }

    /**
     * The chats with a message that means something close to what was typed, closest first, each with that
     * message. Nothing when the server does not answer in time or nothing has been read. A search that is cancelled
     * ends there, and the server's answer is no longer waited for.
     *
     * @param projectId The project whose chats alone are wanted; `null` for every chat.
     * @param excluded Chats not wanted, as those the search by words already found.
     */
    suspend fun related(
        query: String,
        conversations: List<Conversation>,
        projectId: ProjectId?,
        excluded: Set<ConversationId>,
        target: Target,
    ): List<ChatSearchResult> = withContext(confined) {
        val words = query.collapsingWhitespace
        if (words.codePointCount(0, words.length) < MINIMUM_QUERY_LENGTH || !EmbeddingModelRule.allows(target.model)) return@withContext emptyList()
        currentIndex(target)
        val chats = conversations
            .filter { !it.isPrivate && it.id !in excluded && (projectId == null || it.projectId == projectId) }
            .mapNotNull(::keyed)
        if ((index?.messageCount ?: 0) == 0 || chats.isEmpty()) return@withContext emptyList()
        val vector = queryVector(words.firstCodePoints(MeaningIndex.TEXT_LIMIT), target) ?: return@withContext emptyList()
        // Another model may have been chosen while the server was asked.
        val current = index?.takeIf { it.isMadeBy(target.model, target.baseUrl) } ?: return@withContext emptyList()
        val found = chats.associateBy { it.key }
        current.nearest(vector, found.keys).mapNotNull { hit ->
            // A message that has gone from the thread since it was read is not shown.
            val conversation = found[hit.conversationId]?.chat
            val message = conversation?.messages?.firstOrNull { MeaningIndex.key(it.id.raw) == hit.messageId } ?: return@mapNotNull null
            val snippet = ChatSearchSnippet.matching(ChatSearchIndex.searched(message.text), terms = emptyList())
            ChatSearchResult(conversation.id, ChatSearchMatch(message.id, message.role, snippet))
        }
    }

    /**
     * The vector the model makes of what was typed, told that it is a search where the model wants telling;
     * `null` when the server fails or takes longer than it is given, and its answer is then no longer waited for.
     */
    internal suspend fun queryVector(words: String, target: Target): FloatArray? {
        val text = EmbeddingModelRule.prefixes(target.model).query + words
        return try {
            withTimeoutOrNull(queryTimeoutMillis) { provider.embed(target.baseUrl, target.model, listOf(text)).firstOrNull() }
        } catch (cancelled: CancellationException) {
            // The search itself was cancelled, or only the request: the first ends here, the second finds nothing.
            currentCoroutineContext().ensureActive()
            null
        } catch (failure: Exception) {
            null
        }
    }

    /** The chat with its identifier as the index knows it; `null` for one whose identifier the index cannot keep. */
    private fun keyed(chat: Conversation): KeyedChat? = MeaningIndex.key(chat.id.raw)?.let { KeyedChat(it, chat) }

    /** The model now makes vectors of another length than those kept. */
    internal class LengthChanged : Exception()

    companion object {
        /** How many messages are sent to the server at once. */
        const val BATCH_SIZE = 16

        /** How many messages are read between one writing of the file and the next. */
        const val SAVE_INTERVAL = 5_000

        /**
         * How long a reading goes on with something read before the file is written, however little was read: a slow
         * server, or a phone that ends the app, then loses a minute's reading at most.
         */
        const val SAVE_INTERVAL_MILLIS = 60_000L

        /** The fewest characters that are searched for by meaning. */
        const val MINIMUM_QUERY_LENGTH = 2

        /**
         * How many chats one after another the server may refuse before a reading gives up until the next: a server
         * that refuses everything, as when the model has been removed from it, is not asked about every chat.
         */
        const val FAILURE_LIMIT = 3

        /** How long the server is given to make the vector of what was typed. Short, since someone is waiting. */
        const val QUERY_TIMEOUT_MILLIS = 8_000L
    }
}
