package app.hearth.domain

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Every saved conversation, newest first, shared by the chat and the drawer.
 *
 * The stores are changed from the main thread only; their state is read anywhere through the flows.
 *
 * Every change made here is stamped with [now] for sync (`Conversation.modifiedAt`) and reported through
 * [onLocalChange], except for a private chat, which nothing outside the device ever hears of. Changes from another
 * device come in through `ConversationStoreSync.kt` and are neither stamped nor reported.
 */
class ConversationStore(internal val provider: ConversationDataProvider, private val now: () -> Long = System::currentTimeMillis) {
    internal val state = MutableStateFlow<List<Conversation>>(emptyList())
    val conversations: StateFlow<List<Conversation>> = state.asStateFlow()

    /** Told of every change made on this device, for sync. Never told of a private chat, nor of erasing everything. */
    var onLocalChange: (suspend (SyncLocalChange) -> Unit)? = null

    /** The tags counted last, and the list of chats they were counted from. */
    @Volatile private var countedTags: Pair<List<Conversation>, List<TagCount>>? = null

    /**
     * Every tag some chat carries, in the order of [TagRule.counts], each with the number of chats that carry it.
     * There is no list of tags beside the chats: these are read off them, once for the chats as they stand, and kept
     * until the list changes, since the chat list asks each time it is drawn and at each letter typed into its search.
     */
    val tags: List<TagCount>
        get() {
            val chats = state.value
            countedTags?.takeIf { it.first === chats }?.let { return it.second }
            return TagRule.counts(chats.map { it.tags }).also { countedTags = chats to it }
        }

    /** Reads the saved conversations from disk, once, when the app starts. */
    suspend fun load() {
        state.value = provider.loadAll().sortedByDescending { it.updatedAt }
    }

    /** The saved conversation with this identifier, if there is one. */
    fun conversation(id: ConversationId): Conversation? = state.value.firstOrNull { it.id == id }

    /**
     * Puts the conversation at the top of the list and writes it to disk.
     *
     * Whether it is pinned, which project it is in and which tags it carries are the store's to decide once it has
     * been saved, so a copy edited elsewhere cannot undo a pin, a move or a tag. A conversation saved for the first
     * time keeps the project it was begun in.
     */
    suspend fun save(conversation: Conversation) {
        val previous = conversation(conversation.id)
        val kept = if (previous == null) conversation else conversation.copy(
            isPinned = previous.isPinned,
            projectId = previous.projectId,
            taskId = previous.taskId,
            tags = previous.tags,
        )
        val saved = kept.copy(modifiedAt = SyncClock.stamp(now(), previous?.modifiedAt))
        state.value = listOf(saved) + state.value.filter { it.id != saved.id }
        provider.save(saved)
        report(SyncLocalChange.Changed(SyncItemKey.conversation(saved.id)), saved)
    }

    /** Pins or unpins a conversation without counting it as activity: its place by date is unchanged. */
    suspend fun setPinned(isPinned: Boolean, id: ConversationId) = replace(id) { it.copy(isPinned = isPinned) }

    /** Gives a conversation a new title, leaving its place by date unchanged. */
    suspend fun rename(id: ConversationId, title: String) = replace(id) { it.copy(title = title) }

    /** Puts a conversation in a project, or takes it out of the one it is in with `null`, leaving its place by date unchanged. */
    suspend fun setProject(projectId: ProjectId?, id: ConversationId) = replace(id) { it.copy(projectId = projectId) }

    /**
     * Takes every conversation out of the given project, as when the project is deleted. The conversations are kept.
     *
     * Each is written to disk in turn. If one cannot be, it stays in the project, those already written stay out
     * of it, and the failure is passed on.
     */
    suspend fun removeAll(from: ProjectId) {
        state.value.filter { it.projectId == from }.forEach { setProject(null, it.id) }
    }

    /** Takes the conversation off the list and off the disk. Another device hears of it, unless it was private. */
    suspend fun delete(id: ConversationId) {
        val removed = conversation(id)
        state.value = state.value.filter { it.id != id }
        provider.delete(id)
        removed?.let { report(SyncLocalChange.Deleted(SyncItemKey.conversation(id), SyncClock.stamp(now(), it.modifiedAt)), it) }
    }

    /**
     * Removes every conversation from the list and from disk, as when the user erases everything on the device.
     * Sync is not told: erasing this device deletes nothing anywhere else.
     * If that cannot be done the list is read again from what is left on disk, and the failure is passed on.
     */
    suspend fun deleteAll() {
        try {
            val deleteAll = provider.deleteAll
            if (deleteAll != null) deleteAll() else state.value.forEach { provider.delete(it.id) }
            state.value = emptyList()
        } catch (failure: IOException) {
            runCatching { load() }
            throw failure
        }
    }

    /**
     * Changes a saved conversation where it stands in the list and writes it to disk. An unknown identifier is
     * ignored. If the write fails the conversation goes back to how it was, and the failure is passed on.
     */
    internal suspend fun replace(id: ConversationId, change: (Conversation) -> Conversation) {
        val previous = conversation(id) ?: return
        val changed = change(previous).copy(modifiedAt = SyncClock.stamp(now(), previous.modifiedAt))
        write(changed) { list -> list.map { if (it.id == id) changed else it } }
        report(SyncLocalChange.Changed(SyncItemKey.conversation(id)), changed)
    }

    /**
     * Has [place] put a changed conversation in the list and writes it to disk, as it is given. The list is changed
     * first, so a change made while the file is written builds on this one.
     *
     * If the write fails the conversation goes back to how it was, at its old place, and the failure is passed on. One
     * changed again or removed meanwhile is left as it now is: that later change has a write of its own.
     */
    internal suspend fun write(changed: Conversation, place: (List<Conversation>) -> List<Conversation>) {
        val before = state.value
        state.value = place(before)
        try {
            provider.save(changed)
        } catch (failure: IOException) {
            if (conversation(changed.id) === changed) {
                val restored = state.value.filter { it.id != changed.id }.toMutableList()
                val index = before.indexOfFirst { it.id == changed.id }
                if (index >= 0) restored.add(index.coerceAtMost(restored.size), before[index])
                state.value = restored
            }
            throw failure
        }
    }

    /**
     * Adds chats read from an export, each in its place by date, and writes them to disk one after another.
     *
     * A chat whose identifier is already held is left exactly as it is: nothing here ever replaces a chat. The list
     * changes once, when all are written, rather than once for each. Sync is told once too: a sync finds what to
     * send by comparing every chat with what the hub holds, and sends them one at a time, so one word brings all of
     * them up without thousands of syncs being asked for.
     *
     * Giving the import up, as when everything is erased, stops it before the next chat is written. Those written
     * before that are listed, so the list still says what is on disk, and sync is told nothing.
     *
     * @return How many were added.
     * @throws IOException The failure of the first chat that could not be written. Those written before it are kept
     *   and listed, so trying again carries on from there.
     */
    suspend fun addImported(list: List<Conversation>): Int {
        val stamp = SyncClock.stamp(now(), null)
        val added = LinkedHashMap<ConversationId, Conversation>()
        var failure: IOException? = null
        try {
            for (conversation in list) {
                currentCoroutineContext().ensureActive()
                if (conversation(conversation.id) != null || conversation.id in added) continue
                val saved = conversation.copy(modifiedAt = stamp)
                provider.save(saved)
                added[saved.id] = saved
            }
        } catch (thrown: IOException) {
            failure = thrown
        } finally {
            // The list may have changed while the files were written, so it is read now rather than before.
            if (added.isNotEmpty()) state.value = (state.value.filter { it.id !in added } + added.values).sortedByDescending { it.updatedAt }
        }
        added.values.lastOrNull()?.let { report(SyncLocalChange.Changed(SyncItemKey.conversation(it.id)), it) }
        failure?.let { throw it }
        return added.size
    }

    /** Tells sync of a change, unless the conversation is private: nothing of a private chat ever leaves the device. */
    private suspend fun report(change: SyncLocalChange, conversation: Conversation) {
        if (!conversation.isPrivate) onLocalChange?.invoke(change)
    }
}
