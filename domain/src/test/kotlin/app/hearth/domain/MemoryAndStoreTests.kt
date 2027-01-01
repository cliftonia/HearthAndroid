package app.hearth.domain

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class MemoryLedgerTests {
    private val subject = MemoryLedger()

    private fun memory(id: String, text: String, isFromUser: Boolean = false) = Memory(MemoryId(id), text, isFromUser, 0, 0)

    @Test
    fun `a fact is saved on one line and cut to length`() {
        val result = subject.applying(MemoryRequest.Save("  Likes\n tea  " + "x".repeat(300)), emptyList(), isFromUser = false, now = 5)
        val saved = (result.outcome as MemoryOutcome.Saved).memory
        assertEquals(MemoryId("m1"), saved.id)
        assertTrue(saved.text.startsWith("Likes tea x"))
        assertEquals(MemoryLedger.MAXIMUM_LENGTH, saved.text.length)
        assertEquals(5, saved.createdAt)
    }

    @Test
    fun `empty repeated and overflowing facts are refused`() {
        val one = listOf(memory("m1", "Likes tea"))
        assertEquals(MemoryOutcome.Refused(MemoryRefusal.EMPTY), subject.applying(MemoryRequest.Save("  \n"), one, false, 0).outcome)
        assertEquals(MemoryOutcome.Refused(MemoryRefusal.ALREADY_SAVED), subject.applying(MemoryRequest.Save("likes TEA"), one, false, 0).outcome)
        val full = (1..MemoryLedger.MAXIMUM_COUNT).map { memory("m$it", "fact $it") }
        assertEquals(MemoryOutcome.Refused(MemoryRefusal.FULL), subject.applying(MemoryRequest.Save("new"), full, false, 0).outcome)
    }

    @Test
    fun `handles are never reused`() {
        val result = subject.applying(MemoryRequest.Save("new"), listOf(memory("m7", "old")), false, 0)
        assertEquals(MemoryId("m8"), (result.outcome as MemoryOutcome.Saved).memory.id)
    }

    @Test
    fun `a model cannot change what the user wrote`() {
        val mine = listOf(memory("m1", "Vegetarian", isFromUser = true))
        val refused = MemoryOutcome.Refused(MemoryRefusal.WRITTEN_BY_USER)
        assertEquals(refused, subject.applying(MemoryRequest.Update(MemoryId("m1"), "Eats meat"), mine, false, 0).outcome)
        assertEquals(refused, subject.applying(MemoryRequest.Delete(MemoryId("m1")), mine, false, 0).outcome)
        assertTrue(subject.applying(MemoryRequest.Delete(MemoryId("m1")), mine, isFromUser = true, now = 0).memories.isEmpty())
    }

    @Test
    fun `an unknown handle is refused`() {
        assertEquals(
            MemoryOutcome.Refused(MemoryRefusal.NOT_FOUND),
            subject.applying(MemoryRequest.Update(MemoryId("m9"), "x"), emptyList(), false, 0).outcome,
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StoreTests {

    private class Disk {
        val saved = mutableListOf<Conversation>()
        var isFailing = false
        val conversations = ConversationDataProvider(loadAll = { saved.toList() }, save = { saved += it }, delete = {})
        val memories = MemoryDataProvider(load = { emptyList() }, save = { if (isFailing) throw IOException("disk full") })
    }

    @Test
    fun `saving cannot undo a pin`() = runTest {
        val disk = Disk()
        val store = ConversationStore(disk.conversations)
        val conversation = Conversation(title = "A")
        store.save(conversation)
        store.setPinned(true, conversation.id)
        store.save(conversation.copy(title = "B"))
        assertEquals(true, store.conversation(conversation.id)?.isPinned)
        assertEquals("B", store.conversation(conversation.id)?.title)
    }

    @Test
    fun `the latest saved conversation comes first and renaming keeps the order`() = runTest {
        val store = ConversationStore(Disk().conversations)
        val first = Conversation(title = "first")
        val second = Conversation(title = "second")
        store.save(first)
        store.save(second)
        store.rename(first.id, "renamed")
        assertEquals(listOf("second", "renamed"), store.conversations.value.map { it.title })
        store.delete(second.id)
        assertNull(store.conversation(second.id))
    }

    @Test
    fun `a memory that cannot be written is not kept`() = runTest {
        val disk = Disk()
        val store = MemoryStore(disk.memories).also { it.load() }
        disk.isFailing = true
        assertEquals(MemoryOutcome.Refused(MemoryRefusal.NOT_STORED), store.apply(MemoryRequest.Save("Likes tea"), isFromUser = false))
        assertTrue(store.memories.value.isEmpty())
        disk.isFailing = false
        assertTrue(store.apply(MemoryRequest.Save("Likes tea"), isFromUser = false) is MemoryOutcome.Saved)
        assertEquals(1, store.memories.value.size)
    }

    @Test
    fun `a memory saved here while one from another device is being written is not lost`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var saveCount = 0
        // The first write, of the memory from the other device, waits; those after it do not.
        val store = MemoryStore(MemoryDataProvider(load = { emptyList() }, save = { if (saveCount++ == 0) gate.await() })).also { it.load() }
        val arriving = launch { store.applyRemote(remembered("Drinks tea", FIRST_ID)) }
        runCurrent()

        store.apply(MemoryRequest.Save("Lives by the sea"), isFromUser = true)
        gate.complete(Unit)
        arriving.join()

        assertEquals(listOf("Drinks tea", "Lives by the sea"), store.memories.value.map { it.text })
        assertEquals(listOf("m1", "m2"), store.memories.value.map { it.id.raw })
    }

    @Test
    fun `a write that fails does not undo a change made after it, which wrote the list itself`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val written = mutableListOf<List<String>>()
        var saveCount = 0
        // The first write, of the memory from the other device, waits and then fails; the one after it lands.
        val provider = MemoryDataProvider(load = { emptyList() }, save = { list ->
            if (saveCount++ == 0) {
                gate.await()
                throw IOException("disk full")
            }
            written += list.map { it.text }
        })
        val store = MemoryStore(provider).also { it.load() }
        val arriving = launch { assertFailsWith<IOException> { store.applyRemote(remembered("Drinks tea", FIRST_ID)) } }
        runCurrent()

        store.apply(MemoryRequest.Save("Lives by the sea"), isFromUser = true)
        gate.complete(Unit)
        arriving.join()

        // What is shown is what the later write left on disk.
        assertEquals(listOf("Drinks tea", "Lives by the sea"), store.memories.value.map { it.text })
        assertEquals(listOf(listOf("Drinks tea", "Lives by the sea")), written)
    }

    @Test
    fun `a memory from another device that cannot be written is not kept`() = runTest {
        val disk = Disk()
        val store = MemoryStore(disk.memories).also { it.load() }
        disk.isFailing = true

        assertFailsWith<IOException> { store.applyRemote(remembered("Drinks tea", FIRST_ID)) }

        assertTrue(store.memories.value.isEmpty())
    }

    /** A store holding one memory, and the deletions it tells sync of. */
    private suspend fun storeHolding(memory: Memory): Pair<MemoryStore, List<SyncItemKey>> {
        val store = MemoryStore(MemoryDataProvider(load = { listOf(memory) }, save = {}))
        store.load()
        val deleted = mutableListOf<SyncItemKey>()
        store.onLocalChange = { change -> if (change is SyncLocalChange.Deleted) deleted += change.key }
        return store to deleted
    }

    private fun remembered(text: String, syncId: String) = Memory(MemoryId("m1"), text, isFromUser = false, createdAt = 0, updatedAt = 0, syncId = syncId)

    @Test
    fun `of the same fact, the one the user wrote is kept whichever sorts first`() = runTest {
        // Held and written by the user, though it sorts last: the model's copy from elsewhere is passed over.
        val (holdingUsers, _) = storeHolding(remembered("Lives in Brisbane.", SECOND_ID).copy(isFromUser = true))
        holdingUsers.applyRemote(remembered("Lives in Brisbane.", FIRST_ID))
        assertEquals(listOf(true), holdingUsers.memories.value.map { it.isFromUser })
        assertEquals(listOf(SECOND_ID), holdingUsers.memories.value.map { it.syncId })

        // Held and written by the model, though it sorts first: the user's copy from elsewhere takes its place.
        val (holdingModels, deleted) = storeHolding(remembered("Lives in Brisbane.", FIRST_ID))
        holdingModels.applyRemote(remembered("Lives in Brisbane.", SECOND_ID).copy(isFromUser = true))
        assertEquals(listOf(true), holdingModels.memories.value.map { it.isFromUser })
        assertEquals(1, deleted.size)
    }

    @Test
    fun `the same fact from another device is passed over when the one held sorts first`() = runTest {
        val held = remembered("Lives in Brisbané.", FIRST_ID)
        val (store, deleted) = storeHolding(held)

        store.applyRemote(remembered("lives in brisbane.", SECOND_ID))

        assertEquals(listOf(held), store.memories.value)
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun `the same fact from another device replaces the one held when it sorts first, and sync hears of the loss`() = runTest {
        val held = remembered("Lives in Brisbane.", SECOND_ID)
        val (store, deleted) = storeHolding(held)

        store.applyRemote(remembered("Lives in Brisbane.", FIRST_ID).copy(id = MemoryId("")))

        assertEquals(listOf(FIRST_ID), store.memories.value.map { it.syncId })
        assertEquals(listOf(held.id), store.memories.value.map { it.id })
        assertEquals(listOf(SyncItemKey.memory(SECOND_ID)), deleted)
    }

    @Test
    fun `a different fact from another device is kept beside the one held`() = runTest {
        val (store, deleted) = storeHolding(remembered("Lives in Brisbane.", SECOND_ID))

        store.applyRemote(remembered("Drinks tea.", FIRST_ID).copy(id = MemoryId("")))

        assertEquals(listOf("Lives in Brisbane.", "Drinks tea."), store.memories.value.map { it.text })
        assertEquals(listOf("m1", "m2"), store.memories.value.map { it.id.raw })
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun `settings on a real disk are replaced whole, with nothing left beside them`() = runTest {
        val directory = Files.createTempDirectory("hearth").toFile()
        try {
            val settings = SettingsDataProvider.live(directory)
            assertNull(settings.load())
            settings.save("first")
            // What a save cut short would leave behind is never read as the settings, and the next save replaces it.
            File(directory, "settings.json.tmp").writeText("fir")
            assertEquals("first", settings.load())
            settings.save("second")
            assertEquals("second", settings.load())
            assertEquals(listOf("settings.json"), directory.list().orEmpty().toList())
            settings.clear()
            assertNull(settings.load())

            val sync = SyncStoreProvider.live(directory, readToken = { null }, writeToken = {})
            assertNull(sync.loadSettings())
            sync.saveSettings("one")
            sync.saveSettings("two")
            sync.saveJournal("journal")
            assertEquals("two", sync.loadSettings())
            assertEquals(listOf("journal.json", "settings.json"), File(directory, "Sync").list().orEmpty().sorted())
            sync.saveSettings(null)
            assertNull(sync.loadSettings())
            assertEquals("journal", sync.loadJournal())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `settings survive a round trip and bad data falls back`() = runTest {
        var stored: String? = null
        val provider = SettingsDataProvider(load = { stored }, save = { stored = it })
        val store = loadedSettings(ServerSettings(ollamaAddress = "a.example"), provider)
        store.update(store.settings.value.copy(thinkingLevel = ThinkingLevel.HIGH, isMemoryEnabled = false))
        val reloaded = loadedSettings(ServerSettings(), provider).settings.value
        assertEquals(ThinkingLevel.HIGH, reloaded.thinkingLevel)
        assertFalse(reloaded.isMemoryEnabled)
        assertEquals("https://a.example", reloaded.ollamaUrl)
        stored = "{not json"
        assertEquals("", loadedSettings(ServerSettings(), provider).settings.value.ollamaAddress)
    }

    @Test
    fun `models are sorted local first and failures are remapped`() = runTest {
        val models = listOf(ChatModel(ModelId("z:cloud"), isCloud = true), ChatModel(ModelId("b:latest")), ChatModel(ModelId("a")))
        val store = ModelStore { models }
        store.refresh(ServerSettings(ollamaAddress = "host.example"))
        assertEquals(listOf("a", "b", "z"), store.models.value.map { it.displayName })
        assertEquals(ServerReachability.REACHABLE, store.reachability.value)
        val failing = ModelStore { throw IOException("down") }
        val failure = runCatching { failing.refresh(ServerSettings(ollamaAddress = "host.example")) }.exceptionOrNull()
        assertEquals(ChatError.Unreachable, failure)
        assertEquals(ServerReachability.UNREACHABLE, failing.reachability.value)
    }

    @Test
    fun `an answer that cannot be read ends as a chat error and cancelling passes through`() = runTest {
        val settings = ServerSettings(ollamaAddress = "host.example")
        val unreadable = ModelStore { throw IllegalArgumentException("Unexpected JSON token") }
        val failure = runCatching { unreadable.refresh(settings) }.exceptionOrNull()
        assertEquals(ChatError.Server("Unexpected JSON token"), failure)
        assertEquals(ServerReachability.UNREACHABLE, unreadable.reachability.value)
        assertTrue(unreadable.models.value.isEmpty())
        val cancelled = ModelStore { throw CancellationException("stopped") }
        assertTrue(runCatching { cancelled.refresh(settings) }.exceptionOrNull() is CancellationException)
        assertEquals(ServerReachability.UNKNOWN, cancelled.reachability.value)
    }

    @Test
    fun `a damaged memory file is set aside and the app starts with none`() = runTest {
        val directory = Files.createTempDirectory("hearth").toFile()
        try {
            val file = File(directory, "Memory/memories.json")
            val provider = ListDataProvider.memories(directory)
            provider.save(listOf(Memory(MemoryId("m1"), "Likes tea", false, 1, 1)))
            assertEquals("Likes tea", provider.load().single().text)
            // Cut short, as by a full disk; then not JSON at all; then JSON of another shape.
            listOf(file.readText().dropLast(9), "", "\u0000\u0000", """{"memories":[]}""").forEach { damaged ->
                file.writeText(damaged)
                val store = MemoryStore(provider)
                store.load()
                assertTrue(store.memories.value.isEmpty(), damaged)
                assertFalse(file.exists(), damaged)
                assertEquals(damaged, File(directory, "Memory/memories.json.corrupt").readText())
            }
            // What is saved next leaves the copy alone, and the copy is not read back as memories.
            val store = MemoryStore(provider).also { it.load() }
            assertTrue(store.apply(MemoryRequest.Save("Likes coffee"), isFromUser = true) is MemoryOutcome.Saved)
            assertEquals("Likes coffee", provider.load().single().text)
            assertEquals("""{"memories":[]}""", File(directory, "Memory/memories.json.corrupt").readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `a damaged conversation file is skipped and the others are kept`() = runTest {
        val directory = Files.createTempDirectory("hearth").toFile()
        try {
            val provider = ConversationDataProvider.live(directory)
            val kept = Conversation(title = "kept")
            provider.save(kept)
            File(directory, "Conversations/damaged.json").writeText("{\"title\":\"cut sho")
            val store = ConversationStore(provider)
            store.load()
            assertEquals(listOf("kept"), store.conversations.value.map { it.title })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `a private conversation or memory switched off allows no memory`() {
        val settings = ServerSettings()
        assertTrue(settings.allowsMemory(Conversation()))
        assertFalse(settings.allowsMemory(Conversation(isPrivate = true)))
        assertFalse(settings.copy(isMemoryEnabled = false).allowsMemory(Conversation()))
    }

    @Test
    fun `only web links count as links`() {
        assertTrue(SearchSource.isWebLink("https://example.com/a"))
        listOf("tel:123", "javascript:alert(1)", "intent://x", "file:///a", "https://", "nonsense").forEach {
            assertFalse(SearchSource.isWebLink(it), it)
        }
    }

    private companion object {
        /** Two identifiers for sync, the first sorting before the second. */
        const val FIRST_ID = "00000000-0000-0000-0000-000000000001"
        const val SECOND_ID = "00000000-0000-0000-0000-000000000002"
    }
}

/** A settings store that has read what the provider holds, as the app's has by the time anything is drawn. */
internal suspend fun loadedSettings(defaults: ServerSettings, provider: SettingsDataProvider): SettingsStore =
    SettingsStore(defaults, provider).also { it.load() }
