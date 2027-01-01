package app.hearth.domain

import app.hearth.data.hearthJson
import app.hearth.domain.MeaningHarness.Companion.chat
import app.hearth.domain.MeaningHarness.Companion.file
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The projects' reference files in the search by meaning as the app keeps it: read after the chats, only where the
 * files are too long to give whole, and let go of with the chats' index.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DocumentPassageStoreTests {
    private val on = ServerSettings(ollamaAddress = "https://server.example", embeddingModel = MeaningHarness.TARGET.model, isMeaningSearchEnabled = true)
    private val book = file("book.txt", *Array(80) { if (it == 40) "A summer holiday by the sea." else "Line $it." })
    private val ledger = file("ledger.txt", "The tax invoice is due.")
    private val note = AttachedDocument(name = "note.txt", text = "A short note about a holiday.")

    /** A device with a project of long files and one of a short file, and the store over them. */
    private inner class Fixture(scope: TestScope, saved: ServerSettings) {
        val harness = MeaningHarness()
        private val savedFile = hearthJson.encodeToString(ServerSettings.serializer(), saved)
        val settings = SettingsStore(ServerSettings(), SettingsDataProvider(load = { savedFile }, save = {}))
        private val chats = listOf(chat("Trip", listOf("A holiday.")))
        val conversations = ConversationStore(ConversationDataProvider(loadAll = { chats }, save = {}, delete = {}, deleteAll = {}))
        val projectFiles = mutableMapOf<ProjectId, Project>()
        val projects = ProjectStore(
            ProjectDataProvider(loadAll = { projectFiles.values.toList() }, save = { projectFiles[it.id] = it }, delete = { projectFiles.remove(it) }),
        )
        @Volatile var isReplyStreaming = false
        val subject = MeaningSearchStore(
            scope,
            harness.provider,
            settings,
            conversations,
            MeaningSearchInteractor(harness.provider, StandardTestDispatcher(scope.testScheduler)),
            wait = { isReplyStreaming = false },
            documents = MeaningSearchDocuments.of(projects),
        ).also { store ->
            store.isReplyStreaming = { isReplyStreaming }
            projects.onDocumentsChange = { removed -> store.documentsChanged(removed) }
        }
        lateinit var library: Project
        lateinit var small: Project

        suspend fun load() = apply {
            settings.load()
            subject.settingsLoaded()
            conversations.load()
            subject.chatsLoaded()
            library = projects.save(Project(name = "Library", documents = listOf(book, ledger).map(ProjectDocument::describing)), listOf(book, ledger))
            small = projects.save(Project(name = "Small", documents = listOf(ProjectDocument.describing(note))), listOf(note))
        }

        suspend fun read() {
            subject.refresh()
            subject.waitForReading()
            subject.waitForReading()
        }

        fun kept(file: AttachedDocument): PassageIndex.File? = with(MeaningHarness) { harness.savedPassages?.file(file) }
    }

    private suspend fun TestScope.fixture(saved: ServerSettings = on) = Fixture(this, saved).load()

    @Test
    fun `nothing of the files is read, or let go of, before the saved projects have been read`() = runTest {
        val fixture = fixture()
        val earlier = PassageIndex(MeaningHarness.TARGET.model, MeaningIndex.fingerprint("https://server.example"))
        earlier.set(PassageIndex.File(1, 1, ByteArray(3)), checkNotNull(MeaningIndex.key("00000000-0000-0000-0000-00000000000a")), 3)
        fixture.harness.passagesFile = earlier.fileBytes()

        fixture.read()
        assertEquals(1, fixture.harness.texts.size)
        assertEquals(1, fixture.harness.savedPassages?.files?.size)

        fixture.subject.projectsLoaded()
        fixture.read()
        assertEquals(1 + 81, fixture.harness.texts.size)
        assertNull(fixture.harness.savedPassages?.files?.get(MeaningIndex.key("00000000-0000-0000-0000-00000000000a")))
    }

    @Test
    fun `only the files of projects too long to give whole are read, after the chats, and how far is shown`() = runTest {
        val fixture = fixture()
        fixture.subject.projectsLoaded()

        fixture.read()

        assertEquals("A holiday.", fixture.harness.texts.first())
        assertTrue(fixture.harness.texts.none { "short note" in it })
        assertNotNull(fixture.kept(book))
        assertNotNull(fixture.kept(ledger))
        assertNull(fixture.kept(note))
        assertEquals(mapOf(book.id to MeaningIndexProgress(80, 80), ledger.id to MeaningIndexProgress(1, 1)), fixture.subject.documentProgress.value)
    }

    @Test
    fun `the files wait while a reply is written, as the chats do`() = runTest {
        val fixture = fixture()
        fixture.subject.projectsLoaded()
        fixture.subject.refresh()
        fixture.subject.waitForReading()
        val read = fixture.harness.texts.size

        val more = file("more.txt", "Another holiday.")
        fixture.isReplyStreaming = true
        fixture.projects.save(fixture.library.copy(documents = fixture.library.documents + ProjectDocument.describing(more)), listOf(more))
        fixture.subject.waitForReading()

        // The wait ended the reply, and the reading went on to the new file.
        assertEquals(read + 1, fixture.harness.texts.size)
        assertNotNull(fixture.kept(more))
    }

    @Test
    fun `removing a file or its project lets go of just what was read of it`() = runTest {
        val fixture = fixture()
        fixture.subject.projectsLoaded()
        fixture.read()

        fixture.projects.save(fixture.library.copy(documents = fixture.library.documents.filter { it.id != ledger.id }))
        advanceUntilIdle()
        fixture.subject.waitForReading()
        assertNull(fixture.kept(ledger))
        assertNotNull(fixture.kept(book))
        assertEquals(setOf(book.id), fixture.subject.documentProgress.value.keys)

        fixture.projects.delete(fixture.library.id)
        advanceUntilIdle()
        fixture.subject.waitForReading()
        assertEquals(emptySet(), fixture.harness.savedPassages?.files?.keys)
        assertNotNull(fixture.harness.savedIndex)
    }

    @Test
    fun `the passages go with the chats' index when it is cleared, switched off, given another model or address, or erased`() = runTest {
        val changes = listOf<suspend (Fixture) -> Unit>(
            { it.subject.clear() },
            {
                it.settings.update(on.copy(isMeaningSearchEnabled = false))
                it.subject.settingsChanged()
            },
            {
                it.settings.update(on.copy(embeddingModel = "another-embedder"))
                it.subject.settingsChanged()
            },
            {
                it.settings.update(on.copy(ollamaAddress = "https://other.example"))
                it.subject.clear()
            },
            { it.subject.erase() },
        )
        for (change in changes) {
            val fixture = fixture()
            fixture.subject.projectsLoaded()
            fixture.read()
            assertNotNull(fixture.kept(book))
            val deletes = fixture.harness.deleteCount.get()

            change(fixture)
            fixture.subject.waitForReading()

            // Both files were removed together, or, for another model, what is kept was all made again with it.
            val isMadeAgain = fixture.harness.savedPassages?.model == "another-embedder" && fixture.harness.savedIndex?.model == "another-embedder"
            assertTrue(fixture.harness.deleteCount.get() > deletes || isMadeAgain)
        }
    }

    @Test
    fun `erasing leaves nothing of the files behind, and nothing is read again`() = runTest {
        val fixture = fixture()
        fixture.subject.projectsLoaded()
        fixture.read()

        fixture.subject.erase()
        fixture.projects.deleteAll()
        advanceUntilIdle()
        fixture.subject.waitForReading()

        assertNull(fixture.harness.passagesFile)
        assertNull(fixture.harness.file)
        assertTrue(fixture.subject.documentProgress.value.isEmpty())
        assertNull(fixture.projects.documents.load(fixture.library.id, book.id))
    }

    // Finding

    @Test
    fun `a chat is given the passages nearest its question once every file is read, and they fit the allowance`() = runTest {
        val fixture = fixture()
        fixture.subject.projectsLoaded()
        assertNull(fixture.subject.passages(fixture.library, "A holiday in summer"))
        fixture.read()

        val found = assertNotNull(fixture.subject.passages(fixture.library, "A holiday in summer"))

        assertEquals("book.txt" to 41, found.first().name to found.first().ordinal)
        assertTrue(found.sumOf { it.text.length } <= PromptBuilder.MAXIMUM_PROJECT_DOCUMENTS_LENGTH)
    }

    @Test
    fun `no passages are told while it is switched off, the address is being typed, the files are short, or a file cannot be read`() = runTest {
        val fixture = fixture()
        fixture.subject.projectsLoaded()
        fixture.read()
        val asked = fixture.harness.attemptCount.get()

        assertNull(fixture.subject.passages(fixture.small, "A holiday in summer"))
        fixture.settings.update(on.copy(ollamaAddress = "https://half-typed.exa"))
        assertNull(fixture.subject.passages(fixture.library, "A holiday in summer"))
        fixture.settings.update(on.copy(embeddingModel = "made-up-embedder:cloud"))
        assertNull(fixture.subject.passages(fixture.library, "A holiday in summer"))
        fixture.settings.update(on.copy(embeddingModel = "provider::made-up-embedder"))
        assertNull(fixture.subject.passages(fixture.library, "A holiday in summer"))
        fixture.settings.update(on.copy(isMeaningSearchEnabled = false))
        assertNull(fixture.subject.passages(fixture.library, "A holiday in summer"))
        assertEquals(asked, fixture.harness.attemptCount.get())

        // The best passage's file has lost its text: the others still give theirs.
        fixture.settings.update(on)
        fixture.projects.documents.delete(fixture.library.id, listOf(book.id))
        val found = fixture.subject.passages(fixture.library, "The tax invoice")
        assertEquals(listOf("ledger.txt"), found?.map { it.name })
    }
}
