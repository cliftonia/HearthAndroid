package app.hearth.domain

import app.hearth.data.hearthJson
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test

/** Where the texts of a project's reference files are kept, in what order they are written, and how they got there. */
class ProjectFilesStoreTests {
    private val beds = AttachedDocument(name = "beds.txt", text = "Four raised beds.")
    private val soil = AttachedDocument(name = "soil.txt", text = "Sandy loam.\u000C")

    private fun record(file: AttachedDocument) = ProjectDocument.describing(file)

    /** A store whose every write is noted in order, and can be made to fail. */
    private class Fixture {
        val writes = mutableListOf<String>()
        val saved = mutableMapOf<ProjectId, Project>()
        var failsProject = false
        var failsText: String? = null
        var removed = mutableListOf<List<String>>()
        private val memory = ProjectDocumentProvider.inMemory()
        val documents = ProjectDocumentProvider(
            load = memory.load,
            exists = memory.exists,
            save = { text, projectId, id ->
                if (id == failsText) throw IOException("made-up full disk")
                writes += "text"
                memory.save(text, projectId, id)
            },
            delete = { projectId, ids ->
                writes += "delete"
                memory.delete(projectId, ids)
            },
            deleteProject = { projectId ->
                writes += "delete project"
                memory.deleteProject(projectId)
            },
            deleteAll = {
                writes += "delete all"
                memory.deleteAll()
            },
        )
        var clock = 1_000L
        val subject = ProjectStore(
            ProjectDataProvider(
                loadAll = { saved.values.toList() },
                save = {
                    if (failsProject) throw IOException("made-up full disk")
                    writes += "project"
                    saved[it.id] = it
                },
                delete = {
                    writes += "project gone"
                    saved.remove(it)
                },
            ),
            now = { ++clock },
            documents = documents,
        ).also { store -> store.onDocumentsChange = { removed += it } }
    }

    // Saving

    @Test
    fun `new texts are written before the project, and removed ones deleted after it`() = runTest {
        val fixture = Fixture()
        val project = fixture.subject.save(Project(name = "Garden", documents = listOf(record(beds), record(soil))), listOf(beds, soil))
        assertEquals(listOf("text", "text", "project"), fixture.writes)
        assertEquals(listOf(beds, soil), fixture.subject.files(project))
        assertEquals("Sandy loam.\u000C", fixture.subject.text(soil.id))

        fixture.writes.clear()
        val fewer = fixture.subject.save(project.copy(documents = listOf(record(soil))))
        assertEquals(listOf("project", "delete"), fixture.writes)
        assertEquals(listOf(soil), fixture.subject.files(fewer))
        assertNull(fixture.subject.text(beds.id))
        assertEquals(listOf(emptyList(), listOf(beds.id)), fixture.removed)
    }

    @Test
    fun `what the project keeps of a file is light, and device-local`() = runTest {
        val fixture = Fixture()
        fixture.subject.save(Project(name = "Garden", documents = listOf(record(soil))), listOf(soil))
        val json = hearthJson.encodeToJsonElement(Project.serializer(), fixture.saved.values.single()).jsonObject
        val kept = json.getValue("documents").jsonArray.single().jsonObject
        assertEquals(setOf("id", "name", "characterCount", "wordCount", "pageCount", "fingerprint"), kept.keys)
        assertFalse("text" in kept)
    }

    @Test
    fun `a save that fails leaves the list as it was, and may be tried again under the same identifier`() = runTest {
        val fixture = Fixture()
        val project = Project(name = "Garden", documents = listOf(record(beds)))
        fixture.failsProject = true
        assertFailsWith<IOException> { fixture.subject.save(project, listOf(beds)) }
        assertTrue(fixture.subject.projects.value.isEmpty())
        assertNull(fixture.documents.load(project.id, beds.id))

        fixture.failsProject = false
        fixture.failsText = beds.id
        assertFailsWith<IOException> { fixture.subject.save(project, listOf(beds)) }
        assertTrue(fixture.saved.isEmpty())

        fixture.failsText = null
        fixture.subject.save(project, listOf(beds))
        assertEquals(listOf(project.id), fixture.subject.projects.value.map { it.id })
        assertEquals("Four raised beds.", fixture.documents.load(project.id, beds.id))
    }

    @Test
    fun `a listed file that is neither new nor has a text kept is left out of what is saved`() = runTest {
        val fixture = Fixture()
        val project = fixture.subject.save(Project(name = "Garden", documents = listOf(record(beds), record(soil))), listOf(beds, soil))
        // Another device's copy arrived while the sheet was open, without the first file.
        fixture.documents.delete(project.id, listOf(beds.id))
        val seeds = AttachedDocument(name = "seeds.txt", text = "Beans.")

        val saved = fixture.subject.save(project.copy(documents = listOf(record(beds), record(soil), record(seeds))), listOf(seeds))

        assertEquals(listOf("soil.txt", "seeds.txt"), saved.documents.map { it.name })
        assertEquals(listOf(soil, seeds), fixture.subject.files(saved))
    }

    @Test
    fun `a chat is given the files that can be read, and sync is given none when one cannot`() = runTest {
        val fixture = Fixture()
        val project = fixture.subject.save(Project(name = "Garden", documents = listOf(record(beds), record(soil))), listOf(beds, soil))
        fixture.documents.delete(project.id, listOf(beds.id))
        assertNull(fixture.subject.files(project))
        assertEquals(listOf(soil), fixture.subject.readableFiles(project))
        assertFalse(fixture.subject.hasText(project.id, beds.id))
    }

    // Deleting

    @Test
    fun `deleting a project removes its texts after the project, and erasing removes every text`() = runTest {
        val fixture = Fixture()
        val garden = fixture.subject.save(Project(name = "Garden", documents = listOf(record(beds))), listOf(beds))
        val boat = fixture.subject.save(Project(name = "Boat", documents = listOf(record(soil))), listOf(soil))
        fixture.writes.clear()

        fixture.subject.delete(garden.id)
        assertEquals(listOf("project gone", "delete project"), fixture.writes)
        assertNull(fixture.documents.load(garden.id, beds.id))
        assertNotNull(fixture.documents.load(boat.id, soil.id))

        fixture.subject.deleteAll()
        assertEquals("delete all", fixture.writes.last())
        assertNull(fixture.documents.load(boat.id, soil.id))
        assertEquals(listOf(soil.id), fixture.removed.last())
    }

    @Test
    fun `a project's chats are released before its texts go`() = runTest {
        val fixture = Fixture()
        val garden = fixture.subject.save(Project(name = "Garden", documents = listOf(record(beds))), listOf(beds))
        val chat = Conversation(title = "Beds", projectId = garden.id)
        val order = mutableListOf<String>()
        val conversations = ConversationStore(
            ConversationDataProvider(loadAll = { listOf(chat) }, save = { order += "chat released" }, delete = {}, deleteAll = {}),
        ).also { it.load() }
        fixture.writes.clear()

        ProjectInteractor(fixture.subject, conversations).delete(garden.id)

        assertEquals(listOf("chat released", "project gone", "delete project"), order + fixture.writes)
    }

    // From another device

    @Test
    fun `a copy from another device writes only the texts whose record changed, before the project`() = runTest {
        val fixture = Fixture()
        val project = fixture.subject.save(Project(name = "Garden", documents = listOf(record(beds), record(soil))), listOf(beds, soil))
        fixture.writes.clear()
        val changed = soil.copy(text = "Clay.")
        val remote = project.copy(documents = listOf(record(beds), record(changed)), updatedAt = 9_000)

        fixture.subject.applyRemote(remote, listOf(beds, changed))

        assertEquals(listOf("text", "project"), fixture.writes)
        assertEquals(listOf(beds, changed), fixture.subject.files(remote))
    }

    @Test
    fun `a file counts as unchanged only if its text is in fact kept`() = runTest {
        val fixture = Fixture()
        val project = fixture.subject.save(Project(name = "Garden", documents = listOf(record(beds))), listOf(beds))
        fixture.documents.delete(project.id, listOf(beds.id))
        fixture.writes.clear()

        fixture.subject.applyRemote(project.copy(updatedAt = 9_000), listOf(beds))

        assertEquals(listOf("text", "project"), fixture.writes)
        assertEquals("Four raised beds.", fixture.subject.text(beds.id))
    }

    @Test
    fun `a file another device removed loses its text here, and a project it deleted loses them all`() = runTest {
        val fixture = Fixture()
        val project = fixture.subject.save(Project(name = "Garden", documents = listOf(record(beds), record(soil))), listOf(beds, soil))

        fixture.subject.applyRemote(project.copy(documents = listOf(record(soil)), updatedAt = 9_000), listOf(soil))
        assertNull(fixture.documents.load(project.id, beds.id))

        fixture.subject.deleteRemote(project.id)
        assertNull(fixture.documents.load(project.id, soil.id))
        assertEquals(listOf(soil.id), fixture.removed.last())
    }

    // On the device

    private fun inFolder(test: suspend (File) -> Unit) = runTest {
        val directory = Files.createTempDirectory("hearth").toFile()
        try {
            test(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `each text is a UTF-8 file named after its document, in a folder named after its project`() = inFolder { directory ->
        val provider = ProjectDocumentProvider.live(directory)
        val project = ProjectId("0E0E0E0E-0000-4000-8000-00000000000A")
        val id = "1F1F1F1F-0000-4000-8000-00000000000B"
        provider.save("Naïve 🙂\u000C", project, id)

        val file = File(directory, "ProjectDocuments/${project.raw.lowercase()}/${id.lowercase()}.txt")
        assertEquals("Naïve 🙂\u000C", file.readText(Charsets.UTF_8))
        assertEquals("Naïve 🙂\u000C", provider.load(project, id))
        assertTrue(provider.exists(project, id))
        assertNull(provider.load(project, "2f2f2f2f-0000-4000-8000-00000000000c"))

        provider.delete(project, listOf(id, "2f2f2f2f-0000-4000-8000-00000000000c"))
        assertFalse(provider.exists(project, id))
        provider.save("again", project, id)
        provider.deleteProject(project)
        assertFalse(file.parentFile.exists())
        provider.save("again", project, id)
        provider.deleteAll()
        assertNull(provider.load(project, id))
    }

    @Test
    fun `an identifier that is not one names no file, and cannot lead out of the folder`() = inFolder { directory ->
        val provider = ProjectDocumentProvider.live(directory)
        val project = ProjectId.new()
        assertFailsWith<IOException> { provider.save("x", project, "../../escape") }
        assertFailsWith<IOException> { provider.save("x", ProjectId("../escape"), "1f1f1f1f-0000-4000-8000-00000000000b") }
        assertNull(provider.load(ProjectId(".."), "1f1f1f1f-0000-4000-8000-00000000000b"))
        assertFalse(provider.exists(project, "../x"))
        assertEquals(emptyList(), directory.walk().filter { it.isFile }.toList())
    }

    // Moving the texts out of projects saved with them inside

    private val embedded = """{"id":"0e0e0e0e-0000-4000-8000-00000000000a","name":"Garden","instructions":"Metric.","documents":[""" +
        """{"id":"1f1f1f1f-0000-4000-8000-00000000000b","name":"beds.txt","text":"Four raised beds."},""" +
        """{"id":"not-an-identifier","name":"soil.txt","text":"Sandy loam."}],"createdAt":5,"updatedAt":77}"""

    @Test
    fun `a project saved with its texts inside has them written out, then is saved again without them, under the stamp it had`() = inFolder { directory ->
        val projects = File(directory, "Projects").apply { mkdirs() }
        val file = File(projects, "0e0e0e0e-0000-4000-8000-00000000000a.json").apply { writeText(embedded) }

        val loaded = ProjectDataProvider.live(directory).loadAll().single()

        assertEquals(77, loaded.updatedAt)
        assertEquals(listOf("beds.txt", "soil.txt"), loaded.documents.map { it.name })
        assertEquals(listOf(17, 11), loaded.documents.map { it.characterCount })
        val texts = ProjectDocumentProvider.live(directory)
        assertEquals("Four raised beds.", texts.load(loaded.id, "1f1f1f1f-0000-4000-8000-00000000000b"))
        assertEquals("Sandy loam.", texts.load(loaded.id, loaded.documents[1].id))
        assertFalse("\"text\"" in file.readText())
        assertTrue("\"updatedAt\":77" in file.readText())
        // Read again, nothing is moved and nothing changes.
        val before = file.readText()
        assertEquals(loaded, ProjectDataProvider.live(directory).loadAll().single())
        assertEquals(before, file.readText())
    }

    @Test
    fun `a move that fails leaves the project's file untouched and hides the project for that launch`() = inFolder { directory ->
        val projects = File(directory, "Projects").apply { mkdirs() }
        val file = File(projects, "0e0e0e0e-0000-4000-8000-00000000000a.json").apply { writeText(embedded) }
        val memory = ProjectDocumentProvider.inMemory()
        var writes = 0
        val failing = ProjectDocumentProvider(
            memory.load,
            memory.exists,
            save = { text, projectId, id -> if (++writes == 2) throw IOException("made-up full disk") else memory.save(text, projectId, id) },
            memory.delete,
            memory.deleteProject,
            memory.deleteAll,
        )
        val logged = mutableListOf<String>()

        // What was read is not all there is, and whoever asked is told so.
        assertTrue(assertFailsWith<ProjectsNotAllReadException> { ProjectDataProvider.live(directory, failing) { logged += it }.loadAll() }.read.isEmpty())
        assertEquals(embedded, file.readText())
        assertEquals(listOf("A project's files could not be moved: IOException"), logged)

        // The next launch does the same work again, over what the first left, and finishes it.
        val loaded = ProjectDataProvider.live(directory, memory).loadAll().single()
        assertEquals("Four raised beds.", memory.load(loaded.id, "1f1f1f1f-0000-4000-8000-00000000000b"))
        assertFalse("\"text\"" in file.readText())
    }

    @Test
    fun `a crash after the texts were written and before the project was saved again is finished by the next launch`() = runTest {
        val texts = mutableListOf<String>()
        var saved: Project? = null
        val interrupted = ProjectDocumentMigration(saveText = { text, _, _ -> texts += text }, saveProject = { throw IOException("made-up crash") })
        assertNull(interrupted.project(embedded))

        val finishing = ProjectDocumentMigration(saveText = { text, _, _ -> texts += text }, saveProject = { saved = it })
        val project = assertNotNull(finishing.project(embedded))
        assertEquals(project, saved)
        assertEquals(listOf("Four raised beds.", "Sandy loam.", "Four raised beds.", "Sandy loam."), texts)
        // A project already moved is passed over.
        val moved = hearthJson.encodeToString(Project.serializer(), project)
        assertEquals(project, ProjectDocumentMigration(saveText = { _, _, _ -> error("moved twice") }, saveProject = { error("saved twice") }).project(moved))
        assertNull(finishing.project("not a project"))
    }
}
