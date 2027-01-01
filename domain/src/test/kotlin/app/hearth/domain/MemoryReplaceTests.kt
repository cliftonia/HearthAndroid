package app.hearth.domain

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** A tidying the user approved, made by the store in one change: all of it or none. */
class MemoryReplaceTests {
    /** A list as full as it may be. */
    private val full = (1..MemoryLedger.MAXIMUM_COUNT).map { "Fact $it." }

    /**
     * A store holding the given notes as a model saved them.
     *
     * @param unwritable A note that cannot be written: saving a list that holds it fails, as a full disk would.
     */
    private suspend fun store(notes: List<String>, unwritable: String? = null): MemoryStore {
        val subject = MemoryStore(
            MemoryDataProvider(load = { emptyList() }, save = { memories -> if (memories.any { it.text == unwritable }) throw IOException("disk full") }),
        )
        subject.load()
        notes.forEach { subject.apply(MemoryRequest.Save(it), isFromUser = false) }
        return subject
    }

    /** Brings three more memories in as sync does, which is how a full list comes to hold more than its limit. */
    private suspend fun syncThreeMore(store: MemoryStore) {
        (51..53).forEach { store.applyRemote(Memory(MemoryId("r$it"), "Fact $it.", isFromUser = false, createdAt = 0, updatedAt = 0)) }
    }

    private val MemoryStore.texts get() = memories.value.map { it.text }

    @Test
    fun `what is marked goes and what is new is added as the user's own, in one write that sync hears of`() = runTest {
        val subject = store(listOf("Likes tea.", "Has a dog.", "Likes green tea."))
        val held = subject.memories.value
        val changes = mutableListOf<SyncLocalChange>()
        subject.onLocalChange = { changes += it }

        val isMade = subject.replace(removing = listOf(held[0], held[2]), adding = listOf("Likes tea, green above all."))

        assertTrue(isMade)
        assertEquals(listOf("Has a dog.", "Likes tea, green above all."), subject.texts)
        assertEquals(listOf(false, true), subject.memories.value.map { it.isFromUser })
        assertEquals(listOf("m2", "m4"), subject.memories.value.map { it.id.raw })
        assertEquals(3, changes.size)
    }

    @Test
    fun `a new note that cannot be written leaves every memory as it was, with the list full or not`() = runTest {
        val few = store(listOf("Likes tea.", "Likes green tea."), unwritable = "Likes tea, green above all.")
        val filled = store(full, unwritable = "Facts 1 and 2.")
        val heldFew = few.memories.value
        val heldFull = filled.memories.value

        val isFewMade = few.replace(removing = heldFew, adding = listOf("Likes tea, green above all."))
        val isFullMade = filled.replace(removing = heldFull.take(2), adding = listOf("Facts 1 and 2."))

        assertTrue(!isFewMade && few.memories.value == heldFew)
        assertTrue(!isFullMade && filled.memories.value == heldFull)
    }

    @Test
    fun `a full list takes a new note in place of the ones marked`() = runTest {
        val subject = store(full)

        val isMade = subject.replace(removing = subject.memories.value.take(2), adding = listOf("Facts 1 and 2."))

        assertTrue(isMade)
        assertEquals(full.drop(2) + "Facts 1 and 2.", subject.texts)
    }

    @Test
    fun `a list sync has filled past its limit is tidied so long as it ends no longer than it began`() = runTest {
        val subject = store(full)
        syncThreeMore(subject)
        val held = subject.memories.value

        val isGrown = subject.replace(removing = emptyList(), adding = listOf("Fact 54."))
        assertTrue(held.size == 53 && !isGrown && subject.memories.value == held)

        val isMade = subject.replace(removing = held.take(2), adding = listOf("Facts 1 and 2."))
        assertTrue(isMade)
        assertEquals(held.drop(2).map { it.text } + "Facts 1 and 2.", subject.texts)
    }

    @Test
    fun `over the limit, a note that cannot be written loses nothing`() = runTest {
        val subject = store(full, unwritable = "Facts 1 to 4.")
        syncThreeMore(subject)
        val held = subject.memories.value

        val isMade = subject.replace(removing = held.take(4), adding = listOf("Facts 1 to 4."))

        assertFalse(isMade)
        assertEquals(held, subject.memories.value)
    }

    @Test
    fun `a note that only changes a memory's case takes its place, and is not lost as a repeat`() = runTest {
        val subject = store(listOf("Likes tea.", "Has a dog."))
        val tea = subject.memories.value.first()

        val isMade = subject.replace(removing = listOf(tea), adding = listOf("Likes TEA."))

        assertTrue(isMade)
        assertEquals(listOf("Likes TEA.", "Has a dog."), subject.texts)
        assertTrue(subject.memories.value.first().syncId == tea.syncId && subject.memories.value.first().id == tea.id)
    }

    @Test
    fun `a memory that changed since it was marked is left alone, and an empty note changes nothing`() = runTest {
        val subject = store(listOf("Likes tea.", "Has a dog."))
        val marked = subject.memories.value.first()
        subject.apply(MemoryRequest.Update(marked.id, "Likes coffee."), isFromUser = true)
        val held = subject.memories.value

        val isMade = subject.replace(removing = listOf(marked), adding = listOf("Owns a boat."))
        val isEmptyMade = subject.replace(removing = emptyList(), adding = listOf("  "))

        assertTrue(isMade && !isEmptyMade)
        assertEquals(held.map { it.text } + "Owns a boat.", subject.texts)
    }

    @Test
    fun `nothing is kept, tidied or brought in until the memories have been read, so that what was remembered is not written over`() = runTest {
        val held = Memory(MemoryId("m1"), "Likes tea.", isFromUser = true, createdAt = 0, updatedAt = 0)
        val arriving = held.copy(text = "Has a dog.", syncId = "0b7d0d2e-5a57-4d0e-9a51-2f0f1f6f0001")
        val written = mutableListOf<List<Memory>>()
        var isReadable = false
        val subject = MemoryStore(MemoryDataProvider(load = { if (isReadable) listOf(held) else throw IOException("unreadable") }, save = { written += it }))

        // Before the reading, and again after one that failed.
        repeat(2) {
            assertEquals(MemoryOutcome.Refused(MemoryRefusal.NOT_STORED), subject.apply(MemoryRequest.Save("Owns a boat."), isFromUser = true))
            assertFalse(subject.replace(removing = emptyList(), adding = listOf("Owns a boat.")))
            assertFailsWith<IOException> { subject.applyRemote(arriving) }
            assertFailsWith<IOException> { subject.load() }
        }
        assertTrue(written.isEmpty())
        assertTrue(subject.memories.value.isEmpty())

        // Once read, what was remembered is kept and added to.
        isReadable = true
        subject.load()
        assertTrue(subject.apply(MemoryRequest.Save("Owns a boat."), isFromUser = true) is MemoryOutcome.Saved)
        subject.applyRemote(arriving)
        assertEquals(setOf("Likes tea.", "Owns a boat.", "Has a dog."), written.last().map { it.text }.toSet())
    }

    @Test
    fun `erasing everything goes ahead though the memories were never read, and they can be remembered again after it`() = runTest {
        val written = mutableListOf<List<Memory>>()
        val subject = MemoryStore(MemoryDataProvider(load = { throw IOException("unreadable") }, save = { written += it }))

        subject.eraseAll()

        assertEquals(listOf(emptyList<Memory>()), written.toList())
        assertTrue(subject.apply(MemoryRequest.Save("Owns a boat."), isFromUser = true) is MemoryOutcome.Saved)
    }
}
