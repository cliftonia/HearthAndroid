package app.hearth.domain

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test

/**
 * Syncing projects whose reference files are kept apart from them: what is sent is as it always was, a project with
 * a text that cannot be read is not sent, and one too large for the hub is kept here whatever another device sends.
 */
class SyncProjectFilesTests {
    private val beds = AttachedDocument(name = "beds.txt", text = "Four raised beds.")
    private val soil = AttachedDocument(name = "soil.txt", text = "Sandy loam.")

    private suspend fun SyncDevice.garden(vararg files: AttachedDocument): Project =
        projects.save(Project(name = "Garden", documents = files.map(ProjectDocument::describing)), files.toList())

    private fun FakeHub.project(id: ProjectId) = envelope(SyncItemKind.PROJECT, id.raw)

    @Test
    fun `what is sent of a project is its files with their texts, as it always was, and another device keeps them apart`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val project = device.garden(beds, soil)

        assertEquals(0, device.syncNow())

        val sent = assertNotNull(hub.project(project.id)?.body).getValue("documents").jsonArray.map { it.jsonObject }
        assertEquals(listOf(setOf("id", "name", "text"), setOf("id", "name", "text")), sent.map { it.keys })
        assertEquals(listOf(JsonPrimitive("Four raised beds."), JsonPrimitive("Sandy loam.")), sent.map { it["text"] })

        val other = SyncDevice(hub)
        other.syncNow()
        val received = assertNotNull(other.projects.project(project.id))
        assertEquals(project.documents, received.documents)
        assertEquals(listOf(beds, soil), other.projects.files(received))
        assertFalse("Four raised beds." in app.hearth.data.hearthJson.encodeToString(Project.serializer(), other.projectFiles.getValue(project.id)))
    }

    @Test
    fun `fields of a project this app does not know are given back when it is sent again`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val project = Project(name = "Garden", documents = listOf(ProjectDocument.describing(beds)))
        val body = JsonObject(SyncSamples.body(project, listOf(beds)) + ("colour" to JsonPrimitive("green")))
        hub.seed(SyncItemKey.project(project.id), at = 6, body = body)
        device.syncNow()

        device.projects.save(checkNotNull(device.projects.project(project.id)).copy(name = "Allotment"))
        device.syncNow()

        val sent = assertNotNull(hub.project(project.id)?.body)
        assertEquals(JsonPrimitive("green"), sent["colour"])
        assertEquals(JsonPrimitive("Allotment"), sent["name"])
        assertEquals(JsonPrimitive("Four raised beds."), sent.getValue("documents").jsonArray.single().jsonObject["text"])
    }

    @Test
    fun `a project with a text that cannot be read is not sent at all`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val project = device.garden(beds, soil)
        device.projects.documents.delete(project.id, listOf(soil.id))

        assertEquals(0, device.syncNow())

        assertNull(hub.project(project.id))
        assertTrue(hub.puts.isEmpty())
    }

    @Test
    fun `two files of one identifier in a received project are one file`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val project = Project(name = "Garden")
        val twice = JsonArray(SyncSamples.body(project, listOf(beds, beds.copy(text = "Other."))).getValue("documents").jsonArray)
        hub.seed(SyncItemKey.project(project.id), at = 6, body = JsonObject(SyncSamples.body(project) + ("documents" to twice)))

        device.syncNow()

        assertEquals(listOf(beds), device.projects.files(checkNotNull(device.projects.project(project.id))))
    }

    // Too large

    @Test
    fun `a project the hub refuses is kept here, whatever another device then sends of it`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val project = device.garden(beds)
        val key = SyncItemKey.project(project.id)
        val chat = SyncSamples.conversation("Beds").copy(projectId = project.id)
        device.conversations.save(chat)
        hub.tooLargeIds = setOf(project.id.raw)

        assertEquals(1, device.syncNow())
        assertTrue(device.sync.isKeptHere(key))
        assertTrue("\"keptHere\":[\"${key.path}\"]" in checkNotNull(device.journalFile))

        // Another device's later copy, without the file, and then its deletion.
        hub.seed(key, at = 9_000_000, body = SyncSamples.body(project.copy(name = "Theirs")))
        assertEquals(1, device.syncNow())
        assertEquals("Garden", device.projects.project(project.id)?.name)
        assertEquals(listOf(beds), device.projects.files(checkNotNull(device.projects.project(project.id))))
        assertEquals(SyncStamp(9_000_000, "other-device"), device.sync.journal.seen[key])

        hub.seed(key, at = 9_500_000, deleted = true)
        device.syncNow()
        assertNotNull(device.projects.project(project.id))
        assertEquals("Four raised beds.", device.projects.text(beds.id))
        assertEquals(project.id, device.conversations.conversation(chat.id)?.projectId)
        assertEquals(SyncStamp(9_500_000, "other-device"), device.sync.journal.seen[key])
    }

    @Test
    fun `it is remembered across a launch, and through a change of hub`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val project = device.garden(beds)
        val key = SyncItemKey.project(project.id)
        hub.tooLargeIds = setOf(project.id.raw)
        device.syncNow()

        val journal = assertNotNull(SyncJournal.decoded(checkNotNull(device.journalFile)))
        assertEquals(setOf(key), journal.keptHere)
        assertEquals(setOf(key), journal.forgettingHub().keptHere)
        assertEquals(emptySet(), assertNotNull(SyncJournal.decoded("""{"installId":"a"}""")).keptHere)

        device.sync.update(SyncSettings("https://other-hub.example", isEnabled = true))
        assertTrue(device.sync.isKeptHere(key))
        assertTrue(device.sync.tooLarge.isEmpty())
    }

    @Test
    fun `a project the hub refused is not built and sent again after a restart, until it changes`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val project = device.garden(beds)
        val key = SyncItemKey.project(project.id)
        hub.tooLargeIds = setOf(project.id.raw)
        device.syncNow()
        val refusedAt = assertNotNull(device.sync.tooLarge[key])

        // The app is started again: all it knows is what it wrote down.
        val relaunched = SyncStore(device.storeProvider).also { it.load() }
        assertEquals(refusedAt, relaunched.tooLarge[key])
        assertTrue(relaunched.isKeptHere(key))
        assertEquals(mapOf(key to refusedAt), assertNotNull(SyncJournal.decoded(checkNotNull(device.journalFile))).refused)
        // A journal written before the versions were kept reads as having none.
        assertEquals(emptyMap(), assertNotNull(SyncJournal.decoded("""{"installId":"a","keptHere":["${key.path}"]}""")).refused)

        // Another hub is asked afresh, the project still kept here; and the version goes when the project does.
        assertEquals(emptyMap(), relaunched.journal.forgettingHub().refused)
        device.projects.delete(project.id)
        assertNull(device.sync.tooLarge[key])
        assertFalse(device.sync.isKeptHere(key))
    }

    @Test
    fun `the mark goes when a later send is accepted, when the project is deleted here, and when sync is reset`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val project = device.garden(beds, soil)
        val key = SyncItemKey.project(project.id)
        hub.tooLargeIds = setOf(project.id.raw)
        device.syncNow()
        assertEquals(1, device.syncNow())
        assertEquals(1, hub.puts.count { it == key })

        // With a file fewer the hub takes it.
        hub.tooLargeIds = emptySet()
        device.projects.save(project.copy(documents = project.documents.take(1)))
        assertEquals(0, device.syncNow())
        assertFalse(device.sync.isKeptHere(key))
        assertNotNull(hub.project(project.id))

        hub.tooLargeIds = setOf(project.id.raw)
        device.projects.save(checkNotNull(device.projects.project(project.id)).copy(name = "Again"))
        device.syncNow()
        assertTrue(device.sync.isKeptHere(key))
        device.projects.delete(project.id)
        assertFalse(device.sync.isKeptHere(key))

        val other = device.garden(beds)
        hub.tooLargeIds = setOf(other.id.raw)
        device.syncNow()
        device.sync.reset()
        assertFalse(device.sync.isKeptHere(SyncItemKey.project(other.id)))
    }

    @Test
    fun `a project plainly too large is passed over before its texts are read, counted, and kept here`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        // What is kept of the file says it is more than the hub takes; no text of that length is ever asked for.
        val huge = ProjectDocument.describing(beds).copy(characterCount = 20 * 1024 * 1024 + 1)
        val project = device.projects.save(Project(name = "Library", documents = listOf(huge)), listOf(beds))
        val key = SyncItemKey.project(project.id)
        assertTrue(project.isPlainlyTooLargeToSync)
        assertFalse(project.copy(documents = listOf(huge.copy(characterCount = 20 * 1024 * 1024))).isPlainlyTooLargeToSync)

        assertEquals(1, device.syncNow())
        assertTrue(hub.puts.isEmpty())
        assertTrue(device.sync.isKeptHere(key))

        // Not yet marked, as on a device that has not tried to send it: a copy from elsewhere still does not replace it.
        device.sync.clearTooLarge(key)
        hub.seed(key, at = 9_000_000, body = SyncSamples.body(project.copy(name = "Theirs")))
        device.syncNow()
        assertEquals("Library", device.projects.project(project.id)?.name)
        assertEquals(SyncStamp(9_000_000, "other-device"), device.sync.journal.seen[key])
    }

    @Test
    fun `a project that is not kept here still takes a later copy and a deletion from another device`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val project = device.garden(beds)
        val key = SyncItemKey.project(project.id)
        device.syncNow()

        hub.seed(key, at = 9_000_000, body = SyncSamples.body(project.copy(name = "Theirs"), listOf(soil)))
        device.syncNow()
        assertEquals("Theirs", device.projects.project(project.id)?.name)
        assertEquals("Sandy loam.", device.projects.text(soil.id))
        assertNull(device.projects.text(beds.id))

        hub.seed(key, at = 9_500_000, deleted = true)
        device.syncNow()
        assertNull(device.projects.project(project.id))
        assertNull(device.projects.documents.load(project.id, soil.id))
    }
}
