package app.hearth.domain

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What keeps a project and the texts of its files whole: changes made one at a time, a text that is not the one that
 * was written never taken for it, and a project that could not be read neither synced round nor left behind.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProjectStoreSafetyTests {
    private val beds = AttachedDocument(name = "beds.txt", text = "Four raised beds.")
    private val soil = AttachedDocument(name = "soil.txt", text = "Sandy loam.")

    private val hiddenId = "0e0e0e0e-0000-4000-8000-00000000000a"
    private val hidden = """{"id":"$hiddenId","name":"Library","documents":[""" +
        """{"id":"1f1f1f1f-0000-4000-8000-00000000000b","name":"book.txt","text":"A long book."}],"createdAt":5,"updatedAt":77}"""

    private fun inFolder(test: suspend (File) -> Unit) = runTest {
        val directory = Files.createTempDirectory("hearth").toFile()
        try {
            test(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    /** The files of the device, whose texts cannot be written for the project still holding its own. */
    private fun unmovable(directory: File): ProjectDocumentProvider {
        val live = ProjectDocumentProvider.live(directory)
        return ProjectDocumentProvider(
            live.load,
            live.exists,
            save = { text, projectId, id -> if (projectId.raw == hiddenId) throw IOException("made-up full disk") else live.save(text, projectId, id) },
            live.delete,
            live.deleteProject,
            live.deleteAll,
        )
    }

    // One change at a time

    @Test
    fun `an edit saved while a copy from another device is being written is made to that copy, and is what is kept`() = runTest {
        val saved = mutableListOf<Project>()
        val memory = ProjectDocumentProvider.inMemory()
        val remoteTextMayLand = CompletableDeferred<Unit>()
        val documents = ProjectDocumentProvider(
            memory.load,
            memory.exists,
            save = { text, projectId, id ->
                // The text from the other device takes its time to reach the disk.
                if (id == soil.id) remoteTextMayLand.await()
                memory.save(text, projectId, id)
            },
            memory.delete,
            memory.deleteProject,
            memory.deleteAll,
        )
        var clock = 1_000L
        val provider = ProjectDataProvider(loadAll = { emptyList() }, save = { saved += it }, delete = {})
        val subject = ProjectStore(provider, now = { ++clock }, documents = documents)
        val mine = subject.save(Project(name = "Garden", documents = listOf(ProjectDocument.describing(beds))), listOf(beds))
        val theirs = mine.copy(name = "Theirs", documents = mine.documents + ProjectDocument.describing(soil), updatedAt = 5_000)

        launch { subject.applyRemote(theirs, listOf(beds, soil)) }
        advanceUntilIdle()
        // The user taps Done on the project as they had it open: renamed, with the one file.
        launch { subject.save(mine.copy(name = "Mine")) }
        advanceUntilIdle()
        remoteTextMayLand.complete(Unit)
        advanceUntilIdle()

        val kept = subject.projects.value.single()
        assertEquals("Mine", kept.name)
        assertEquals(kept, saved.last())
        assertTrue(kept.updatedAt > theirs.updatedAt)
        // No file is listed without its text, and no text is kept without being listed.
        assertEquals(listOf(beds), subject.files(kept))
        assertFalse(subject.hasText(kept.id, soil.id))
    }

    @Test
    fun `a project deleted while a copy of it from another device is being written is gone, texts and all`() = runTest {
        val saved = mutableMapOf<ProjectId, Project>()
        val memory = ProjectDocumentProvider.inMemory()
        val remoteTextMayLand = CompletableDeferred<Unit>()
        val documents = ProjectDocumentProvider(
            memory.load,
            memory.exists,
            save = { text, projectId, id ->
                if (id == soil.id) remoteTextMayLand.await()
                memory.save(text, projectId, id)
            },
            memory.delete,
            memory.deleteProject,
            memory.deleteAll,
        )
        val provider = ProjectDataProvider(loadAll = { emptyList() }, save = { saved[it.id] = it }, delete = { saved.remove(it) })
        val subject = ProjectStore(provider, documents = documents)
        val mine = subject.save(Project(name = "Garden", documents = listOf(ProjectDocument.describing(beds))), listOf(beds))

        val theirs = mine.copy(documents = mine.documents + ProjectDocument.describing(soil), updatedAt = mine.updatedAt + 5)
        launch { subject.applyRemote(theirs, listOf(beds, soil)) }
        advanceUntilIdle()
        launch { subject.delete(mine.id) }
        advanceUntilIdle()
        remoteTextMayLand.complete(Unit)
        advanceUntilIdle()

        assertTrue(subject.projects.value.isEmpty())
        assertTrue(saved.isEmpty())
        assertFalse(subject.hasText(mine.id, beds.id))
        assertFalse(subject.hasText(mine.id, soil.id))
    }

    // A text that is not the one that was written

    @Test
    fun `a text file that is empty, or cut short, is a text that cannot be read`() = inFolder { directory ->
        val subject = ProjectStore(ProjectDataProvider.live(directory), documents = ProjectDocumentProvider.live(directory))
        val project = subject.save(Project(name = "Garden", documents = listOf(beds, soil).map(ProjectDocument::describing)), listOf(beds, soil))
        val text = File(directory, "ProjectDocuments/${project.id.raw}/${beds.id}.txt")
        assertEquals(listOf(beds, soil), subject.files(project))

        // As when the power went after the project was written and before the text reached the disk.
        text.writeText("")
        assertNull(subject.files(project))
        assertEquals(listOf(soil), subject.readableFiles(project))

        text.writeText("Four raised")
        assertNull(subject.files(project))
        assertEquals(listOf(soil), subject.readableFiles(project))

        text.writeText(beds.text)
        assertEquals(listOf(beds, soil), subject.files(project))
    }

    // A project that could not be read

    @Test
    fun `a project whose files could not be moved is told as not all read, with the others shown, so that sync waits`() = inFolder { directory ->
        File(directory, "Projects").mkdirs()
        File(directory, "Projects/$hiddenId.json").writeText(hidden)
        ProjectStore(ProjectDataProvider.live(directory), documents = ProjectDocumentProvider.live(directory)).save(Project(name = "Garden"))
        val documents = unmovable(directory)
        val subject = ProjectStore(ProjectDataProvider.live(directory, documents), documents = documents)
        val logged = mutableListOf<String>()
        val loader = SavedDataLoader(
            ConversationStore(ConversationDataProvider(loadAll = { emptyList() }, save = {}, delete = {})),
            subject,
            MemoryStore(MemoryDataProvider(load = { emptyList() }, save = {})),
            TaskStore(TaskDataProvider(loadAll = { emptyList() }, save = {}, delete = {})),
            log = { logged += it },
        )

        assertFalse(loader.load())

        assertEquals(listOf("Garden"), subject.projects.value.map { it.name })
        assertEquals(listOf("Loading the saved projects failed: ProjectsNotAllReadException"), logged)
        assertEquals(hidden, File(directory, "Projects/$hiddenId.json").readText())
    }

    @Test
    fun `erasing everything removes a project that is on disk and not in the list, and every text`() = inFolder { directory ->
        File(directory, "Projects").mkdirs()
        File(directory, "Projects/$hiddenId.json").writeText(hidden)
        File(directory, "Projects/left-over.json.corrupt").writeText("{")
        val documents = unmovable(directory)
        val subject = ProjectStore(ProjectDataProvider.live(directory, documents), documents = documents)
        assertFailsWith<ProjectsNotAllReadException> { subject.load() }
        val shown = subject.save(Project(name = "Garden", documents = listOf(ProjectDocument.describing(beds))), listOf(beds))
        // A text listed by no project that is shown, as one written before a move was stopped.
        File(directory, "ProjectDocuments/$hiddenId").mkdirs()
        File(directory, "ProjectDocuments/$hiddenId/1f1f1f1f-0000-4000-8000-00000000000b.txt").writeText("A long book.")
        val told = mutableListOf<List<String>>()
        subject.onDocumentsChange = { told += it }

        subject.deleteAll()

        assertTrue(subject.projects.value.isEmpty())
        assertEquals(emptyList(), File(directory, "Projects").listFiles().orEmpty().map { it.name })
        assertEquals(emptyList(), File(directory, "ProjectDocuments").listFiles().orEmpty().map { it.name })
        assertEquals(listOf(listOf(beds.id)), told)
        assertFalse(subject.hasText(shown.id, beds.id))
        // Nothing of it comes back at the next launch.
        assertTrue(ProjectDataProvider.live(directory).loadAll().isEmpty())
    }
}
