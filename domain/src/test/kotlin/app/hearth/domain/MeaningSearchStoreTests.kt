package app.hearth.domain

import app.hearth.data.hearthJson
import app.hearth.domain.MeaningHarness.Companion.chat
import java.io.IOException
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Searching by meaning as the app keeps it: read only while it is switched on and no reply is being written, and
 * deleted when it is switched off, the chat server is another, or everything is erased.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MeaningSearchStoreTests {
    private val trip = chat("Trip", listOf("Where should we travel in summer?"))
    private val money = chat("Money", listOf("When is the tax invoice due?"))
    private val off = ServerSettings(ollamaAddress = "https://server.example", embeddingModel = MeaningHarness.TARGET.model)
    private val on = off.copy(isMeaningSearchEnabled = true)

    /** The saved settings and chats of a device, and the store over them. */
    private inner class Fixture(scope: TestScope, saved: ServerSettings) {
        val harness = MeaningHarness()
        private val savedFile = hearthJson.encodeToString(ServerSettings.serializer(), saved)
        val settings = SettingsStore(ServerSettings(), SettingsDataProvider(load = { savedFile }, save = {}))
        val conversations = ConversationStore(ConversationDataProvider(loadAll = { listOf(trip, money) }, save = {}, delete = {}, deleteAll = {}))

        /** Whether a reply is being written; the first wait for it to end ends it. */
        @Volatile var isReplyStreaming = false

        /** Whether the phone is saving its battery. */
        @Volatile var isPowerSaving = false
        var waitCount = 0

        /** What happens while the reading waits for a reply to end. */
        var onWait: suspend () -> Unit = {}
        val logged = mutableListOf<String>()
        val subject = MeaningSearchStore(
            scope,
            harness.provider,
            settings,
            conversations,
            MeaningSearchInteractor(harness.provider, StandardTestDispatcher(scope.testScheduler)),
            wait = {
                waitCount += 1
                isReplyStreaming = false
                onWait()
            },
            isPowerSaving = { isPowerSaving },
            log = { logged += it },
        ).also { store -> store.isReplyStreaming = { isReplyStreaming } }

        /** Reads the settings and the chats as the app does when it starts, telling the store of each. */
        suspend fun load() = apply {
            loadSettings()
            conversations.load()
            subject.chatsLoaded()
        }

        /** Reads the settings alone, as the app stands before the saved chats have been read. */
        suspend fun loadSettings() = apply {
            settings.load()
            subject.settingsLoaded()
        }

        suspend fun related(query: String) = subject.related(query, conversations.conversations.value, null, emptySet()).map { it.conversationId }

        /** Begins a reading whose first request waits at the harness's gate, and returns once it does. */
        fun TestScope.beginHeldReading() {
            harness.heldModel = MeaningHarness.TARGET.model
            subject.refresh()
            runCurrent()
            assertEquals(1, harness.arrivalCount.get())
        }

        /** Lets the held request go, and waits for the reading and for one that followed it, if one did. */
        suspend fun endHeldReading() {
            harness.gate.complete(Unit)
            subject.waitForReading()
            subject.waitForReading()
        }

        /** Erases everything, the index among it. */
        suspend fun eraseAll() = EraseInteractor(
            EraseInteractor.Stores(
                conversations,
                ProjectStore(ProjectDataProvider(loadAll = { emptyList() }, save = {}, delete = {})),
                MemoryStore(MemoryDataProvider(load = { emptyList() }, save = {})),
                ProfileStore(ProfilePhotoProvider(load = { null }, save = {}, delete = {})),
                settings,
                emptyTasks(),
                promptStore(PromptDataProvider(load = { emptyList() }, save = {})),
                personaStore(PersonaDataProvider(load = { emptyList() }, save = {})),
            ),
            meaningSearch = subject,
        ).eraseAll()
    }

    private suspend fun TestScope.fixture(saved: ServerSettings = on) = Fixture(this, saved).load()

    @Test
    fun `switched off, nothing is read and nothing is found`() = runTest {
        val fixture = fixture(off)

        fixture.subject.refresh()
        fixture.subject.waitForReading()

        assertTrue(fixture.related("holiday ideas").isEmpty())
        assertTrue(fixture.harness.texts.isEmpty())
        assertNull(fixture.subject.progress.value)
    }

    @Test
    fun `switched on, the chats are read, how far is shown, and what is related is found`() = runTest {
        val fixture = fixture()

        fixture.subject.refresh()
        fixture.subject.waitForReading()

        assertEquals(MeaningIndexProgress(read = 2, total = 2), fixture.subject.progress.value)
        assertEquals(listOf(trip.id), fixture.related("holiday ideas"))
        fixture.subject.waitForReading()
    }

    @Test
    fun `without an address for the chat server nothing is read`() = runTest {
        val fixture = fixture(on.copy(ollamaAddress = " "))

        fixture.subject.refresh()
        fixture.subject.waitForReading()

        assertTrue(fixture.harness.texts.isEmpty())
        assertTrue(fixture.related("holiday ideas").isEmpty())
    }

    @Test
    fun `a cloud model chosen for it is never read with`() = runTest {
        listOf("made-up-embedder:cloud", "made-up-embedder-cloud", "openai::text-embedder", "").forEach { model ->
            val fixture = fixture(on.copy(embeddingModel = model))

            fixture.subject.refresh()
            fixture.subject.waitForReading()

            assertTrue(fixture.related("holiday ideas").isEmpty(), model)
            assertTrue(fixture.harness.texts.isEmpty(), model)
        }
    }

    @Test
    fun `nothing is asked of the server while a reply is being written, and the reading goes on once it is`() = runTest {
        val fixture = fixture()
        fixture.isReplyStreaming = true

        fixture.subject.refresh()
        fixture.subject.waitForReading()

        assertEquals(1, fixture.waitCount)
        assertEquals(MeaningIndexProgress(read = 2, total = 2), fixture.subject.progress.value)
    }

    @Test
    fun `a reading asked for while one runs is followed by exactly one more, however often it was asked for`() = runTest {
        val fixture = fixture()
        with(fixture) { beginHeldReading() }
        repeat(3) { fixture.subject.refresh() }
        // From here the server is off, so every reading tries the second chat once and stops there.
        fixture.harness.isOff = true

        fixture.endHeldReading()

        // The first chat's request, the second chat's in the same reading, and the second chat's in the one that followed.
        assertEquals(3, fixture.harness.attemptCount.get())
        assertEquals(1, fixture.harness.asked.size)
    }

    @Test
    fun `a server that is off leaves the index as it was, without a word, and the next reading goes on`() = runTest {
        val fixture = fixture()
        fixture.harness.isOff = true

        fixture.subject.refresh()
        fixture.subject.waitForReading()
        assertEquals(MeaningIndexProgress(read = 0, total = 2), fixture.subject.progress.value)
        assertTrue(fixture.related("holiday ideas").isEmpty())

        fixture.harness.isOff = false
        fixture.subject.waitForReading()
        fixture.subject.refresh()
        fixture.subject.waitForReading()
        assertEquals(MeaningIndexProgress(read = 2, total = 2), fixture.subject.progress.value)
    }

    @Test
    fun `switching it off deletes the index`() = runTest {
        val fixture = fixture()
        fixture.subject.refresh()
        fixture.subject.waitForReading()
        assertEquals(2, fixture.harness.savedIndex?.messageCount)

        fixture.settings.update(off)
        fixture.subject.settingsChanged()

        assertNull(fixture.harness.file)
        assertNull(fixture.subject.progress.value)
    }

    @Test
    fun `clearing deletes the index, and it is made again while searching by meaning is on`() = runTest {
        val fixture = fixture()
        fixture.subject.refresh()
        fixture.subject.waitForReading()

        fixture.subject.clear()
        assertEquals(1, fixture.harness.deleteCount.get())
        fixture.subject.waitForReading()

        assertEquals(4, fixture.harness.texts.size)
        assertEquals(2, fixture.harness.savedIndex?.messageCount)
    }

    @Test
    fun `another address for the chat server, acted on as the settings do, deletes the index and has it made again`() = runTest {
        val fixture = fixture()
        fixture.subject.refresh()
        fixture.subject.waitForReading()

        fixture.settings.update(on.copy(ollamaAddress = "https://other.example"))
        fixture.subject.clear()
        fixture.subject.waitForReading()

        assertEquals(1, fixture.harness.deleteCount.get())
        assertEquals(4, fixture.harness.texts.size)
    }

    @Test
    fun `before the saved chats have been read nothing is read and the index is left as it was`() = runTest {
        val earlier = fixture()
        earlier.subject.refresh()
        earlier.subject.waitForReading()
        val file = earlier.harness.file

        // The next launch, with the chats still to be read from disk: they look as if there were none.
        val fixture = Fixture(this, on).loadSettings()
        fixture.harness.file = file
        fixture.subject.refresh()
        fixture.subject.waitForReading()
        assertTrue(fixture.related("holiday ideas").isEmpty())
        fixture.subject.waitForReading()

        // Nothing was sent, and no chat was let go of.
        assertEquals(0, fixture.harness.attemptCount.get())
        assertContentEquals(file, fixture.harness.file)

        fixture.conversations.load()
        fixture.subject.chatsLoaded()
        assertEquals(listOf(trip.id), fixture.related("holiday ideas"))
        fixture.subject.waitForReading()
        // What was typed, and nothing of the chats, which were read before.
        assertEquals(1, fixture.harness.attemptCount.get())
    }

    @Test
    fun `nothing is sent to an address for the chat server that is still being typed`() = runTest {
        val fixture = fixture()
        fixture.subject.refresh()
        fixture.subject.waitForReading()
        assertEquals(2, fixture.harness.attemptCount.get())

        fixture.settings.update(on.copy(ollamaAddress = "https://serv"))
        fixture.conversations.save(chat("Garden", listOf("What grows well in the shade?")))
        fixture.subject.refresh()
        fixture.subject.waitForReading()
        assertTrue(fixture.related("holiday ideas").isEmpty())
        assertEquals(2, fixture.harness.attemptCount.get())

        // The page is left: the address as it stands is acted on, and only it is sent to.
        fixture.settings.update(on.copy(ollamaAddress = "https://server-two.example"))
        fixture.subject.clear()
        fixture.subject.waitForReading()
        assertEquals(listOf("https://server.example", "https://server-two.example"), fixture.harness.addresses.distinct())
    }

    @Test
    fun `a reading that waited for a reply does not go on to an address typed meanwhile`() = runTest {
        val fixture = fixture()
        fixture.isReplyStreaming = true
        fixture.onWait = { fixture.settings.update(on.copy(ollamaAddress = "https://serv")) }

        fixture.subject.refresh()
        fixture.subject.waitForReading()

        assertEquals(1, fixture.waitCount)
        assertEquals(0, fixture.harness.attemptCount.get())
    }

    @Test
    fun `a reading that fails is logged by its kind and ends, and the next goes on`() = runTest {
        val fixture = fixture()
        fixture.subject.isReplyStreaming = { error("made-up failure") }

        fixture.subject.refresh()
        fixture.subject.waitForReading()
        assertEquals(listOf("Reading the chats for search by meaning failed: IllegalStateException"), fixture.logged)

        fixture.subject.isReplyStreaming = { false }
        fixture.subject.refresh()
        fixture.subject.waitForReading()
        assertEquals(MeaningIndexProgress(read = 2, total = 2), fixture.subject.progress.value)
    }

    @Test
    fun `erasing everything deletes the index and the setting, once before the chats go and once after the settings have`() = runTest {
        val fixture = fixture()
        fixture.subject.refresh()
        fixture.subject.waitForReading()

        fixture.eraseAll()

        assertNull(fixture.harness.file)
        assertEquals(2, fixture.harness.deleteCount.get())
        assertFalse(fixture.settings.settings.value.isMeaningSearchEnabled)
        assertTrue(fixture.settings.settings.value.embeddingModel.isEmpty())
        fixture.subject.refresh()
        fixture.subject.waitForReading()
        assertEquals(2, fixture.harness.texts.size)
    }

    @Test
    fun `erasing while the chats are read, with another reading owed, sends nothing more and leaves no index`() = runTest {
        val fixture = fixture()
        with(fixture) { beginHeldReading() }
        fixture.subject.refresh()

        fixture.subject.erase()
        fixture.endHeldReading()
        fixture.subject.refresh()
        fixture.subject.waitForReading()

        assertEquals(1, fixture.harness.asked.size)
        assertNull(fixture.harness.file)
        assertNull(fixture.subject.progress.value)
    }

    @Test
    fun `erasing everything while the chats are read leaves no index, though the setting was still on as the chats went`() = runTest {
        val fixture = fixture()
        with(fixture) { beginHeldReading() }
        fixture.subject.refresh()

        fixture.eraseAll()
        fixture.endHeldReading()

        assertEquals(1, fixture.harness.asked.size)
        assertNull(fixture.harness.file)
    }

    @Test
    fun `once erased nothing is read until the settings are next changed`() = runTest {
        val fixture = fixture()
        fixture.subject.erase()
        fixture.subject.refresh()
        fixture.subject.waitForReading()
        assertTrue(fixture.harness.texts.isEmpty())

        fixture.subject.settingsChanged()
        fixture.subject.waitForReading()

        assertEquals(2, fixture.harness.texts.size)
    }

    @Test
    fun `an index that cannot be removed fails the erasing, and is only logged when it is switched off`() = runTest {
        val harness = MeaningHarness()
        val provider = MeaningSearchDataProvider(embed = harness.provider.embed, delete = { throw IOException("disk full") })
        val settings = SettingsStore(off, SettingsDataProvider(load = { null }, save = {}))
        val logged = mutableListOf<String>()
        val subject = MeaningSearchStore(
            this,
            provider,
            settings,
            ConversationStore(ConversationDataProvider(loadAll = { emptyList() }, save = {}, delete = {})),
            MeaningSearchInteractor(provider, StandardTestDispatcher(testScheduler)),
            log = { logged += it },
        )

        assertFailsWith<IOException> { subject.erase() }
        subject.settingsChanged()

        assertEquals(listOf("The index for search by meaning could not be removed: IOException"), logged)
    }

    @Test
    fun `another model chosen while the chats are read stops that reading, and the new model reads every chat`() = runTest {
        val fixture = fixture()
        with(fixture) { beginHeldReading() }

        fixture.settings.update(on.copy(embeddingModel = "another-embedder"))
        fixture.subject.settingsChanged()
        fixture.endHeldReading()

        assertEquals(listOf(MeaningHarness.TARGET.model, "another-embedder", "another-embedder"), fixture.harness.models)
        assertEquals("another-embedder", fixture.harness.savedIndex?.model)
        assertEquals(2, fixture.harness.savedIndex?.messageCount)
    }

    @Test
    fun `a chat made private while the chats are read is not sent`() = runTest {
        val fixture = fixture()
        with(fixture) { beginHeldReading() }
        // Whichever chat was not the first to be sent is made private before its turn comes.
        val first = fixture.harness.texts.first()
        val late = listOf(trip, money).first { it.messages[0].text != first }

        fixture.conversations.save(late.copy(isPrivate = true))
        fixture.endHeldReading()

        assertFalse(late.messages[0].text in fixture.harness.texts)
        assertNull(with(MeaningHarness) { fixture.harness.savedIndex?.chat(late) })
    }

    @Test
    fun `while the phone saves its battery no reading is begun, and what was read is still searched`() = runTest {
        val fixture = fixture()
        fixture.isPowerSaving = true

        fixture.subject.refresh()
        fixture.subject.waitForReading()
        assertTrue(fixture.harness.texts.isEmpty())

        fixture.isPowerSaving = false
        fixture.subject.refresh()
        fixture.subject.waitForReading()
        fixture.isPowerSaving = true

        assertEquals(listOf(trip.id), fixture.related("holiday ideas"))
        assertEquals(3, fixture.harness.texts.size)
    }

    @Test
    fun `battery saving switched on while the chats are read ends the reading without a wait`() = runTest {
        val fixture = fixture()
        with(fixture) { beginHeldReading() }

        fixture.isPowerSaving = true
        fixture.endHeldReading()

        assertEquals(1, fixture.harness.asked.size)
        assertEquals(0, fixture.waitCount)
        assertEquals(MeaningIndexProgress(read = 1, total = 2), fixture.subject.progress.value)
    }

    @Test
    fun `the embedding models are those the server lists, and none when it does not answer or has no address`() = runTest {
        val fixture = fixture()
        assertNull(fixture.subject.models.value)

        fixture.subject.loadModels()
        assertEquals(listOf(MeaningHarness.TARGET.model), fixture.subject.models.value)

        fixture.settings.update(on.copy(ollamaAddress = ""))
        fixture.subject.loadModels()
        assertNull(fixture.subject.models.value)
    }
}
