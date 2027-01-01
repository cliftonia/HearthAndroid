package app.hearth.project

import app.hearth.domain.AttachedDocument
import app.hearth.domain.ConversationDataProvider
import app.hearth.domain.ConversationStore
import app.hearth.domain.FileRefusalKind
import app.hearth.domain.ProjectDataProvider
import app.hearth.domain.ProjectDocument
import app.hearth.domain.ProjectInteractor
import app.hearth.domain.ProjectStore
import app.hearth.domain.files
import app.hearth.integrations.FileRefusal
import app.hearth.integrations.ProjectFileLoader
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The project sheet while the files that were picked are being read: what it says, and what it will not do meanwhile. */
@OptIn(ExperimentalCoroutinesApi::class)
class ProjectFileReadingTests {
    private val beds = AttachedDocument(name = "beds.txt", text = "Four raised beds.")

    /** The sheet over a reader of files that answers when the test lets it, and a record of what it was asked to read. */
    private class Fixture(scope: TestScope) : ProjectPresenterDelegate {
        val asked = mutableListOf<List<String>>()
        val readings = mutableListOf<CompletableDeferred<ProjectFileLoader.Picked>>()
        val outcomes = mutableListOf<ProjectOutcome>()
        val projectStore = ProjectStore(ProjectDataProvider(loadAll = { emptyList() }, save = {}, delete = {}))
        private val conversationStore = ConversationStore(ConversationDataProvider(loadAll = { emptyList() }, save = {}, delete = {}))
        val subject = ProjectPresenter(
            scope,
            projectStore,
            conversationStore,
            ProjectInteractor(projectStore, conversationStore),
            readFiles = { addresses ->
                asked += addresses
                CompletableDeferred<ProjectFileLoader.Picked>().also { readings += it }.await()
            },
        ).also { it.delegate = this }

        override fun projectPresenterDidFinish(outcome: ProjectOutcome) {
            outcomes += outcome
        }

        val viewModel get() = subject.viewModel.value
    }

    @Test
    fun `while picked files are read the sheet says so and cannot be saved, and then lists them as they were measured`() = runTest {
        val fixture = Fixture(this)
        fixture.subject.begin()
        fixture.subject.nameAction("Garden")
        assertTrue(fixture.viewModel.canSave)

        fixture.subject.pickedFilesAction(listOf("content://files/1"))
        advanceUntilIdle()

        assertEquals(listOf(listOf("content://files/1")), fixture.asked)
        assertTrue(fixture.viewModel.isAddingFiles)
        assertFalse(fixture.viewModel.canSave)
        // Done does nothing until the files are there: the project is not saved without them.
        fixture.subject.saveAction()
        advanceUntilIdle()
        assertTrue(fixture.outcomes.isEmpty() && fixture.projectStore.projects.value.isEmpty())

        // The record comes made by whoever read the file, and is listed as it came.
        val record = ProjectDocument.describing(beds).copy(wordCount = 38_838)
        val refusals = listOf(FileRefusal("scan.pdf", FileRefusalKind.SCANNED))
        fixture.readings.single().complete(ProjectFileLoader.Picked(listOf(beds), refusals, listOf(record)))
        advanceUntilIdle()

        assertFalse(fixture.viewModel.isAddingFiles)
        assertEquals(listOf(record), fixture.viewModel.documents)
        assertEquals(refusals, fixture.viewModel.refusals)
        fixture.subject.saveAction()
        advanceUntilIdle()
        assertEquals(listOf(beds), fixture.projectStore.files(fixture.projectStore.projects.value.single()))
    }

    @Test
    fun `two readings at once are both waited for`() = runTest {
        val fixture = Fixture(this)
        fixture.subject.begin()
        fixture.subject.nameAction("Garden")
        fixture.subject.pickedFilesAction(listOf("content://files/1"))
        fixture.subject.pickedFilesAction(listOf("content://files/2"))
        fixture.subject.pickedFilesAction(emptyList())
        advanceUntilIdle()
        assertEquals(2, fixture.readings.size)

        fixture.readings[1].complete(ProjectFileLoader.Picked(emptyList(), emptyList()))
        advanceUntilIdle()
        assertTrue(fixture.viewModel.isAddingFiles)

        fixture.readings[0].complete(ProjectFileLoader.Picked(listOf(beds), emptyList()))
        advanceUntilIdle()
        assertFalse(fixture.viewModel.isAddingFiles)
        assertEquals(listOf(beds.id), fixture.viewModel.documents.map { it.id })
    }

    @Test
    fun `a reading still going on when the sheet is closed is stopped, and adds nothing to the next draft`() = runTest {
        val fixture = Fixture(this)
        fixture.subject.begin()
        fixture.subject.pickedFilesAction(listOf("content://files/1"))
        advanceUntilIdle()

        // Nothing was changed yet, so the sheet may go.
        assertTrue(fixture.subject.dismissRequestAction())
        fixture.subject.cancelAction()
        advanceUntilIdle()
        assertFalse(fixture.viewModel.isAddingFiles)

        fixture.subject.begin()
        fixture.readings.single().complete(ProjectFileLoader.Picked(listOf(beds), emptyList()))
        advanceUntilIdle()
        assertTrue(fixture.viewModel.documents.isEmpty())
        assertFalse(fixture.viewModel.isAddingFiles)
    }

    @Test
    fun `a file's words and pages are written with their thousands set apart, as the reader's country writes them`() {
        assertEquals("38,838", groupedCount(38_838, Locale.US))
        assertEquals("38.838", groupedCount(38_838, Locale.GERMANY))
        assertEquals("7", groupedCount(7, Locale.US))
    }
}
