package app.hearth.project

import app.hearth.domain.AttachedDocument
import app.hearth.domain.ConversationDataProvider
import app.hearth.domain.ConversationStore
import app.hearth.domain.FileRefusalKind
import app.hearth.domain.MeaningIndexProgress
import app.hearth.domain.Project
import app.hearth.domain.ProjectDataProvider
import app.hearth.domain.ProjectDocument
import app.hearth.domain.ProjectId
import app.hearth.domain.ProjectInteractor
import app.hearth.domain.ProjectStore
import app.hearth.domain.SyncItemKey
import app.hearth.domain.files
import app.hearth.integrations.FileRefusal
import app.hearth.shared.ErrorKind
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The reference files in the project sheet: what is added and kept, what is said of each, and what is said of sync. */
@OptIn(ExperimentalCoroutinesApi::class)
class ProjectFilesTests {
    private val beds = AttachedDocument(name = "beds.txt", text = "Four raised beds.")
    private val book = AttachedDocument(name = "book.pdf", text = "word ".repeat(13_000) + "\u000C\nend\u000C")

    /** The sheet over a store whose saves can be made to fail, with what was closed. */
    private class Fixture(scope: TestScope, status: ProjectFileStatus = ProjectFileStatus()) : ProjectPresenterDelegate {
        val saved = mutableListOf<Project>()
        var failsSave = false
        val outcomes = mutableListOf<ProjectOutcome>()
        val projectStore = ProjectStore(
            ProjectDataProvider(
                loadAll = { emptyList() },
                save = { if (failsSave) throw IOException("made-up full disk") else saved += it },
                delete = {},
            ),
        )
        private val conversationStore = ConversationStore(ConversationDataProvider(loadAll = { emptyList() }, save = {}, delete = {}))
        val subject = ProjectPresenter(scope, projectStore, conversationStore, ProjectInteractor(projectStore, conversationStore), status = status)
            .also { it.delegate = this }

        override fun projectPresenterDidFinish(outcome: ProjectOutcome) {
            outcomes += outcome
        }

        val viewModel get() = subject.viewModel.value
    }

    // Adding and keeping

    @Test
    fun `a file added is listed by what is in it, and its text is kept when the project is saved`() = runTest {
        val fixture = Fixture(this)
        fixture.subject.begin()
        fixture.subject.nameAction("Garden")
        fixture.subject.addDocumentsAction(listOf(beds, book))

        assertEquals(listOf(3 to null, 13_001 to 2), fixture.viewModel.documents.map { it.wordCount to it.pageCount })
        fixture.subject.saveAction()
        advanceUntilIdle()

        val project = fixture.projectStore.projects.value.single()
        assertEquals(listOf(beds, book), fixture.projectStore.files(project))
        assertEquals(listOf<ProjectOutcome>(ProjectOutcome.Created(project.id, null)), fixture.outcomes)
    }

    @Test
    fun `a file added and taken off again, or thrown away with the draft, is not kept`() = runTest {
        val fixture = Fixture(this)
        fixture.subject.begin()
        fixture.subject.nameAction("Garden")
        fixture.subject.addDocumentsAction(listOf(beds, book))
        fixture.subject.removeDocumentAction(book.id)
        fixture.subject.saveAction()
        advanceUntilIdle()
        val project = fixture.projectStore.projects.value.single()
        assertEquals(listOf(beds), fixture.projectStore.files(project))

        fixture.subject.begin(editing = project.id)
        fixture.subject.addDocumentsAction(listOf(book))
        fixture.subject.discardAction()
        assertEquals(project.documents, fixture.viewModel.documents)
        assertFalse(fixture.viewModel.hasChanges)
    }

    @Test
    fun `a new project keeps one identifier however often saving it is tried`() = runTest {
        val fixture = Fixture(this)
        fixture.subject.begin()
        fixture.subject.nameAction("Garden")
        fixture.subject.addDocumentsAction(listOf(beds))
        val id = fixture.viewModel.draftId

        fixture.failsSave = true
        fixture.subject.saveAction()
        advanceUntilIdle()
        assertEquals(ErrorKind.PROJECT_SAVE_FAILED, fixture.viewModel.error?.kind)
        assertTrue(fixture.outcomes.isEmpty())

        fixture.failsSave = false
        fixture.subject.saveAction()
        advanceUntilIdle()
        assertEquals(listOf(id), fixture.saved.map { it.id })
        assertEquals(listOf<ProjectOutcome>(ProjectOutcome.Created(id, null)), fixture.outcomes)
        assertEquals(listOf(beds), fixture.projectStore.files(fixture.saved.single()))

        // The next new project is another.
        fixture.subject.begin()
        assertTrue(fixture.viewModel.draftId != id)
        fixture.subject.begin(editing = id)
        assertEquals(id, fixture.viewModel.draftId)
    }

    @Test
    fun `the files that were not taken in are told once, the first five by name`() = runTest {
        val fixture = Fixture(this)
        val refusals = FileRefusalKind.entries.map { FileRefusal("$it.bin", it) } + FileRefusal("sixth.bin", FileRefusalKind.NOT_TEXT)
        fixture.subject.begin()
        fixture.subject.addDocumentsAction(listOf(beds), refusals)

        assertEquals(refusals, fixture.viewModel.refusals)
        assertEquals(listOf("beds.txt"), fixture.viewModel.documents.map { it.name })
        assertEquals(5, NAMED_REFUSAL_COUNT)
        assertNull(fixture.viewModel.error)
        fixture.subject.dismissRefusalsAction()
        assertTrue(fixture.viewModel.refusals.isEmpty())
    }

    // What is said of each file

    @Test
    fun `how a file's reading stands is said only when the files are too long and are being read`() {
        val small = ProjectDocument.describing(beds)
        val large = ProjectDocument.describing(book)
        val opened = ProjectViewModel(documents = listOf(small, large), openedDocuments = listOf(small, large), isReadingFiles = true)

        assertNull(opened.copy(isReadingFiles = false).readingState(large, emptyMap()))
        assertNull(opened.copy(documents = listOf(small)).readingState(small, emptyMap()))
        assertEquals(FileReadingState.Waiting, opened.readingState(large, emptyMap()))
        assertEquals(FileReadingState.Reading(120, 480), opened.readingState(large, mapOf(large.id to MeaningIndexProgress(120, 480))))
        assertEquals(FileReadingState.Ready, opened.readingState(large, mapOf(large.id to MeaningIndexProgress(480, 480))))
        // A short file beside a long one is read too, and one just added waits whatever is known of its identifier.
        assertEquals(FileReadingState.Waiting, opened.readingState(small, emptyMap()))
        assertEquals(FileReadingState.Waiting, opened.copy(openedDocuments = listOf(small)).readingState(large, mapOf(large.id to MeaningIndexProgress(1, 1))))
    }

    // Sync

    @Test
    fun `that the project stays on this device is said when sync is on and the hub refused it or it is plainly too large`() = runTest {
        var isSyncOn = true
        val refused = mutableSetOf<SyncItemKey>()
        val fixture = Fixture(this, ProjectFileStatus(isReading = { true }, isSyncOn = { isSyncOn }, wasRefused = { it in refused }))
        val garden = fixture.projectStore.save(Project(name = "Garden", documents = listOf(ProjectDocument.describing(beds))), listOf(beds))

        fixture.subject.begin(editing = garden.id)
        assertFalse(fixture.viewModel.isTooLargeToSync)
        assertTrue(fixture.viewModel.isReadingFiles)

        refused += SyncItemKey.project(garden.id)
        fixture.subject.begin(editing = garden.id)
        assertTrue(fixture.viewModel.isTooLargeToSync)
        fixture.subject.begin(editing = ProjectId.new())
        assertFalse(fixture.viewModel.isTooLargeToSync)

        val huge = ProjectDocument.describing(beds).copy(id = "huge", characterCount = 20 * 1024 * 1024 + 1)
        assertTrue(ProjectViewModel(documents = listOf(huge), isSyncOn = true).isTooLargeToSync)
        assertFalse(ProjectViewModel(documents = listOf(huge), isSyncOn = false).isTooLargeToSync)

        isSyncOn = false
        fixture.subject.begin(editing = garden.id)
        assertFalse(fixture.viewModel.isTooLargeToSync)
    }
}
