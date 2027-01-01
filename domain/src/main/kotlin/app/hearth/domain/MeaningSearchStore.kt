package app.hearth.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Searching the chats by what they mean: whether it can be used, how much of the chats has been read for it, and
 * the reading itself, which goes on in the background a little at a time. Shared by the chat list, which
 * searches, and the settings, which show how the reading stands.
 *
 * Nothing is read while it is switched off, while there is no chat server or model to read with, while a reply
 * is being written, or while the phone is saving its battery; searching what was read goes on working. Nothing is
 * read either until the saved chats have been ([chatsLoaded]), since a reading lets go of every chat it is not
 * shown, nor while the chat server's address is being typed and is not yet the one last acted on. A server
 * that does not answer ends the reading without a word; it is taken up again the next time the app comes forward,
 * a search is made, a reply ends or the settings change.
 *
 * Like every store, it is changed from the main thread only; its state is read anywhere through the flows.
 *
 * @param scope Where a reading is begun: the main thread's, for the life of the app. The reading's own work is done
 *   away from it, by the [interactor].
 * @param wait Waits for the given milliseconds, and is cancelled with the reading. A test gives its own.
 * @param isPowerSaving Whether the phone is saving its battery, when nothing is read.
 * @param log Told what went wrong, by the kind of failure alone.
 */
class MeaningSearchStore(
    internal val scope: CoroutineScope,
    provider: MeaningSearchDataProvider,
    private val settingsStore: SettingsStore,
    private val conversationStore: ConversationStore,
    internal val interactor: MeaningSearchInteractor = MeaningSearchInteractor(provider),
    private val wait: suspend (Long) -> Unit = { delay(it) },
    private val isPowerSaving: () -> Boolean = { false },
    private val log: (String) -> Unit = {},
    /** The projects' reference files, read after the chats (`MeaningSearchStoreDocuments.kt`). */
    internal val documents: MeaningSearchDocuments = MeaningSearchDocuments(),
) {
    private val fetchModels = provider.fetchModels
    private val progressState = MutableStateFlow<MeaningIndexProgress?>(null)
    internal val documentProgressState = MutableStateFlow<Map<String, MeaningIndexProgress>>(emptyMap())

    /** How much of each reference file has been read, by the file's identifier; nothing for a file not begun. */
    val documentProgress: StateFlow<Map<String, MeaningIndexProgress>> = documentProgressState.asStateFlow()
    private val modelState = MutableStateFlow<List<String>?>(null)

    /** How much of the chats has been read; `null` until a reading has begun, and once the index is cleared. */
    val progress: StateFlow<MeaningIndexProgress?> = progressState.asStateFlow()

    /** The embedding models the chat server has; `null` until it has answered, and when it last did not. */
    val models: StateFlow<List<String>?> = modelState.asStateFlow()

    /**
     * Whether a reply is being written, when nothing is asked of the server for the index. Set by the coordinator,
     * and asked away from the main thread.
     */
    @Volatile
    var isReplyStreaming: () -> Boolean = { false }

    /** The reading under way. */
    private var reading: Job? = null

    /** Where the reading under way has its vectors made. */
    private var readingTarget: MeaningSearchInteractor.Target? = null

    /** Whether a reading was asked for while one was under way, and so is owed once it ends. */
    private var isAnotherOwed = false

    /**
     * Whether everything was erased. Nothing is read from then until the settings are next changed, so that the
     * chats being erased are not read again while the setting that is about to go still says to.
     */
    internal var isErased = false
        private set

    /**
     * Whether the saved chats have been read. Until they have, the chats look as if there were none, and a reading
     * would let go of everything read of them before.
     */
    private var hasChats = false

    /**
     * Whether the saved projects have been read. Until they have, there look to be no reference files, and a reading
     * would let go of everything read of them before; so none are read, and none let go of.
     */
    internal var hasProjects = false
        private set

    /**
     * The chat server's address as it was last acted on: when the settings were read, the settings changed or the
     * index was cleared; `null` until the first of those. An address is kept at every key as it is typed, and one
     * half typed may lead to someone else's server, so nothing is sent while the address is another than this.
     */
    private var addressActedOn: String? = null

    /** Whether the chat server's address is the one last acted on, and not one still being typed. */
    internal val isAddressSettled: Boolean get() = settingsStore.settings.value.ollamaUrl.orEmpty() == addressActedOn

    /** What a reading of the files asks as it goes, of the projects as they are at that moment. */
    private val documentHooks = DocumentHooks(
        isPaused = { isReplyStreaming() || isPowerSaving() },
        text = { id -> documents.text(id) },
        isWanted = { id -> documents.wanted().any { it.id == id } },
        onProgress = { id, progress -> withContext(scope.coroutineContext.minusKey(Job)) { show(id, progress) } },
    )

    /** What a reading asks as it goes: the two questions of the chats and the chat as they are at that moment. */
    private val hooks = MeaningSearchInteractor.Hooks(
        isPaused = { isReplyStreaming() || isPowerSaving() },
        isWanted = { id -> conversationStore.conversation(id)?.isPrivate == false },
        // Shown from the main thread, where the settings and the erasing are known as they stand.
        onProgress = { progress -> withContext(scope.coroutineContext.minusKey(Job)) { show(progress) } },
    )

    /**
     * Where the vectors are made, when searching by meaning is on and there is a server and a model of its own to
     * make them with; `null` otherwise.
     */
    internal val target: MeaningSearchInteractor.Target?
        get() {
            val settings = settingsStore.settings.value
            val baseUrl = settings.ollamaUrl
            if (!settings.isMeaningSearchEnabled || baseUrl == null || !EmbeddingModelRule.allows(settings.embeddingModel)) return null
            return MeaningSearchInteractor.Target(baseUrl, settings.embeddingModel)
        }

    // Reading the chats

    /**
     * Reads the chats that are new or changed into the index, in the background. A reading under way is left to go
     * on, and another follows it for whatever changed meanwhile. Nothing is begun before the saved chats have been
     * read, while the chat server's address is being typed, while the phone is saving its battery, or once
     * everything has been erased.
     */
    fun refresh() {
        if (!canRead) return
        if (reading != null) {
            isAnotherOwed = true
            return
        }
        // Begun only once it is kept, so that a reading which ends at once is not kept as one under way.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                read()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Nothing a reading meets is worth ending the app for: it is taken up again the next time one is asked for.
                log("Reading the chats for search by meaning failed: ${failure.javaClass.simpleName}")
            } finally {
                readingEnded()
            }
        }
        reading = job
        job.start()
    }

    /** Whether a reading may begin, or go on to another pass, as things stand. */
    private val canRead: Boolean get() = hasChats && target != null && isAddressSettled && !isErased && !isPowerSaving()

    /**
     * The settings have been read: the chat server's address as it was saved is the one acted on. Nothing is read
     * yet, which waits for the chats.
     */
    fun settingsLoaded() {
        addressActedOn = settingsStore.settings.value.ollamaUrl.orEmpty()
    }

    /**
     * The saved chats have been read, and from now on those new or changed can be read into the index. Not to be
     * told when they could not be read: the index would be emptied of chats that are still on the device.
     */
    fun chatsLoaded() {
        hasChats = true
    }

    /**
     * The saved projects have been read, and from now on their reference files can be read into the index of
     * passages. Not to be told when they could not be read, for the reason the chats are not.
     */
    fun projectsLoaded() {
        hasProjects = true
    }

    /**
     * Writes what has been read to its file, if anything has since it was last written, as the app goes out of
     * sight: it may be ended there without a word, and a long reading would be lost.
     */
    fun saveNow() {
        scope.launch { interactor.saveUnsaved() }
    }

    /** The reading is over. One asked for meanwhile that it did not get to, as when it was cancelled, begins now. */
    private fun readingEnded() {
        reading = null
        if (isAnotherOwed) {
            isAnotherOwed = false
            refresh()
        }
    }

    /** Waits for the reading under way, if there is one. For tests. */
    internal suspend fun waitForReading() {
        reading?.join()
    }

    /**
     * Reads until nothing more is owed, waiting out a reply that is being written. While the phone is saving its
     * battery it does not wait: the reading ends, and the next one asked for goes on from there.
     */
    private suspend fun read() {
        do {
            isAnotherOwed = false
            val target = target
            if (target == null || !canRead) return
            readingTarget = target
            val end = interactor.update(conversationStore.conversations.value, target, hooks)
            // The files follow the chats, in the same piece of background work, and only once the chats are done with.
            val filesEnd = if (end == MeaningSearchInteractor.PassEndKind.FINISHED) readDocuments(target) else end
            if (end == MeaningSearchInteractor.PassEndKind.PAUSED || filesEnd == MeaningSearchInteractor.PassEndKind.PAUSED) {
                if (isPowerSaving()) return
                wait(PAUSE_DELAY_MILLIS)
                isAnotherOwed = true
            }
        } while (isAnotherOwed)
    }

    /**
     * Reads the reference files of the projects whose files are too long to give a model whole. Nothing is read, and
     * nothing let go of, before the saved projects have been read.
     */
    private suspend fun readDocuments(target: MeaningSearchInteractor.Target): MeaningSearchInteractor.PassEndKind {
        if (!hasProjects) return MeaningSearchInteractor.PassEndKind.FINISHED
        val wanted = documents.wanted()
        documentProgressState.value = documentProgressState.value.filterKeys { id -> wanted.any { it.id == id } }
        return interactor.updateDocuments(wanted, target, documentHooks)
    }

    private fun show(id: String, progress: MeaningIndexProgress) {
        if (target != null && !isErased) documentProgressState.value += (id to progress)
    }

    /** Shows how the reading stands, unless searching by meaning was switched off or everything erased meanwhile. */
    private fun show(progress: MeaningIndexProgress) {
        progressState.value = if (target == null || isErased) null else progress
    }

    // Searching

    /**
     * The chats with a message that means something close to what was typed, closest first, leaving out those
     * given. Nothing while searching by meaning is off or the server does not answer. The chats are then read
     * again, so that what changed since is found the next time. The phone saving its battery does not stop a search.
     * What was typed is not sent to an address still being typed.
     */
    suspend fun related(query: String, conversations: List<Conversation>, projectId: ProjectId?, excluded: Set<ConversationId>): List<ChatSearchResult> {
        val target = target?.takeIf { isAddressSettled } ?: return emptyList()
        val found = interactor.related(query, conversations, projectId, excluded, target)
        refresh()
        return found
    }

    // Settings

    /** Asks the chat server which embedding models it has, for the settings to offer. */
    suspend fun loadModels() {
        val baseUrl = settingsStore.settings.value.ollamaUrl
        modelState.value = if (baseUrl == null) null else try {
            fetchModels(baseUrl)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            null
        }
    }

    /**
     * The setting or the model was changed: switched off, the index is deleted; otherwise the chats are read, anew
     * where the model is another. A reading under way with another model or server is stopped, so that nothing
     * more it makes is kept, and one with the new follows it.
     */
    suspend fun settingsChanged() {
        addressActedOn = settingsStore.settings.value.ollamaUrl.orEmpty()
        val target = target
        if (target == null) {
            delete()
            return
        }
        isErased = false
        if (reading != null && readingTarget != target) reading?.cancel()
        refresh()
    }

    /**
     * Deletes the index, as Clear in the settings does, and as the settings do once another address for the chat
     * server is no longer being typed: the address as it stands is from then the one acted on. While searching by
     * meaning is on, the index is made again.
     */
    suspend fun clear() {
        addressActedOn = settingsStore.settings.value.ollamaUrl.orEmpty()
        delete()
        refresh()
    }

    /**
     * Deletes the index and stops reading, as erasing everything does: no reading is begun again, not even one
     * that was owed, until the settings are next changed. A file that cannot be removed is a failure.
     */
    suspend fun erase() {
        isErased = true
        remove()
    }

    /** Stops the reading under way, forgets any that was owed, and removes what was read and its file. */
    private suspend fun remove() {
        reading?.cancel()
        isAnotherOwed = false
        progressState.value = null
        documentProgressState.value = emptyMap()
        interactor.clear()
    }

    /** Deletes the index. A file that cannot be removed is logged, and removed with the next clearing. */
    private suspend fun delete() {
        try {
            remove()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            log("The index for search by meaning could not be removed: ${failure.javaClass.simpleName}")
        }
    }

    companion object {
        /** How long the reading waits before looking again whether a reply is still being written. */
        const val PAUSE_DELAY_MILLIS = 5_000L
    }
}
