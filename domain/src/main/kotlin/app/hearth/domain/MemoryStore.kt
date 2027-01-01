package app.hearth.domain

import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What is remembered about the user, shared by the chat and the settings.
 *
 * Like every store, it is changed from the main thread only; its state is read anywhere through the flow. Each
 * change made here is stamped and reported through [onLocalChange] for sync; changes from another device are not.
 *
 * The memories are one file, written whole, so nothing is added, changed or brought in until it has been read: a
 * change made to a list that only looks empty, before the reading or after one that failed, would write over
 * everything remembered.
 */
class MemoryStore(private val provider: MemoryDataProvider, private val now: () -> Long = System::currentTimeMillis) {
    private val state = MutableStateFlow<List<Memory>>(emptyList())
    private val ledger = MemoryLedger()
    private val writer = ListWriter(state, provider.save)
    val memories: StateFlow<List<Memory>> = state.asStateFlow()

    /** Told of every change made on this device, for sync. Not told of erasing everything. */
    var onLocalChange: (suspend (SyncLocalChange) -> Unit)? = null

    /** Whether the list shown is the one on disk: it has been read, or erased. */
    private var isLoaded = false

    /** Reads the saved memories from disk, once, when the app starts. Until it has, and after a reading that failed, nothing is written. */
    suspend fun load() {
        state.value = provider.load()
        isLoaded = true
    }

    /**
     * Applies a change and writes it to disk. A change that could not be written is undone and reported as refused,
     * and so is one asked for before the memories have been read, when nothing is written at all.
     */
    suspend fun apply(request: MemoryRequest, isFromUser: Boolean): MemoryOutcome {
        if (!isLoaded) return MemoryOutcome.Refused(MemoryRefusal.NOT_STORED)
        val before = state.value
        val result = ledger.applying(request, before, isFromUser, now())
        if (result.memories == before) return result.outcome
        val after = stamped(result.memories, before)
        try {
            keep(after)
        } catch (failure: IOException) {
            return MemoryOutcome.Refused(MemoryRefusal.NOT_STORED)
        }
        report(before, after)
        return result.outcome
    }

    /**
     * Makes a tidying the user approved, all of it or none: the memories marked are forgotten and the notes added in
     * one change, written once, which sync hears of as the additions, changes and deletions it comes to. What may be
     * changed so is the ledger's to say ([MemoryLedger.replacing]).
     *
     * Returns whether the list is now as the tidying meant it to be. If not, it is as it was, as it is when the
     * memories have not been read.
     */
    suspend fun replace(removing: List<Memory>, adding: List<String>): Boolean {
        if (!isLoaded) return false
        val before = state.value
        val replaced = ledger.replacing(removing, adding, before, now()) ?: return false
        if (replaced == before) return true
        val after = stamped(replaced, before)
        try {
            keep(after)
        } catch (failure: IOException) {
            return false
        }
        report(before, after)
        return true
    }

    /**
     * Forgets everything, as the user asks in the settings; each memory's deletion reaches the other devices. If that
     * cannot be written to disk, the memories are put back and the failure passed on.
     */
    suspend fun clear() {
        val before = state.value
        eraseAll()
        report(before, emptyList())
    }

    /**
     * Forgets everything on this device only, as when the user erases everything, whether or not the memories were
     * read: what could not be read goes too. Sync is not told. If that cannot be written to disk, the memories are put
     * back and the failure passed on.
     */
    suspend fun eraseAll() {
        keep(emptyList())
        isLoaded = true
    }

    // From another device

    /**
     * Keeps a memory from another device, written as it came, stamp included. A memory already held keeps its handle;
     * a new one is given the next free handle on this device.
     *
     * Two devices used apart may each have remembered the same fact. Then only one is kept, which every device works
     * out alike: the one the user wrote, if only one of them is, so that what the user wrote stays theirs to change;
     * otherwise the one whose identifier sorts first. The other is passed over if it is the one arriving, and
     * forgotten as a deletion sync hears of if it is the one held.
     *
     * Before the memories have been read nothing is written, and the memory fails to be kept as one that could not be
     * written does, so that sync asks for it again.
     */
    internal suspend fun applyRemote(memory: Memory) {
        if (!isLoaded) throw IOException("The memories have not been read")
        val existing = state.value.firstOrNull { it.syncId == memory.syncId }
        val twin = if (existing == null) state.value.firstOrNull { ledger.isSameFact(it.text, memory.text) } else null
        if (twin != null && keeps(twin, memory)) return
        val others = state.value.filter { it.syncId != twin?.syncId }
        val kept = memory.copy(id = existing?.id ?: twin?.id ?: ledger.nextId(others))
        keep(if (existing == null) others + kept else others.map { if (it.syncId == memory.syncId) kept else it })
        if (twin != null) {
            onLocalChange?.invoke(SyncLocalChange.Deleted(SyncItemKey.memory(twin.syncId), SyncClock.stamp(now(), twin.updatedAt)))
        }
    }

    /** Whether the memory held is the one kept when another arrives saying the same thing. */
    private fun keeps(held: Memory, arriving: Memory): Boolean =
        if (held.isFromUser != arriving.isFromUser) held.isFromUser else held.syncId < arriving.syncId

    /** Forgets a memory another device deleted. One not held is no change. */
    internal suspend fun deleteRemote(syncId: String) {
        if (state.value.none { it.syncId == syncId }) return
        keep(state.value.filter { it.syncId != syncId })
    }

    /**
     * Takes the list as it now is and writes it, undoing the change if it cannot be written. The list changes before
     * the write is waited for, so that a memory saved on this device meanwhile is added to it, not lost.
     */
    private suspend fun keep(after: List<Memory>) = writer.keep(after)

    // Sync stamps

    /**
     * The memories with each one the ledger changed stamped after the version it replaced, so a change made here is
     * always later than what it changed, whatever another device's clock said.
     */
    private fun stamped(memories: List<Memory>, before: List<Memory>): List<Memory> {
        val previous = before.associateBy { it.syncId }
        return memories.map { memory ->
            val old = previous[memory.syncId]
            if (old == null || old == memory) memory else memory.copy(updatedAt = SyncClock.stamp(memory.updatedAt, old.updatedAt))
        }
    }

    /** Tells sync which memories were added, changed or forgotten between two lists. */
    private suspend fun report(before: List<Memory>, after: List<Memory>) {
        val onLocalChange = onLocalChange ?: return
        val previous = before.associateBy { it.syncId }
        val remaining = after.map { it.syncId }.toSet()
        after.filter { previous[it.syncId] != it }.forEach { onLocalChange(SyncLocalChange.Changed(SyncItemKey.memory(it.syncId))) }
        before.filter { it.syncId !in remaining }.forEach {
            onLocalChange(SyncLocalChange.Deleted(SyncItemKey.memory(it.syncId), SyncClock.stamp(now(), it.updatedAt)))
        }
    }
}
