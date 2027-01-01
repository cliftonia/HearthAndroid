package app.hearth.domain

import app.hearth.data.SyncUnknownFieldsDto
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

/** Tags that a build from before tags kept for a chat without knowing them, read into the chat by a build that does. */
class SyncTagAdoptionTests {
    private val hub = FakeHub()
    private val tagged = SyncSamples.conversation("Garden").copy(tags = listOf("Plants", "to do"))
    private val key = SyncItemKey.conversation(tagged.id)
    private val mood = SyncUnknownFieldsDto(body = mapOf("mood" to JsonPrimitive("curious")))

    /** Run once, before the next body is built or read away from the main thread. */
    private var whileReading: (suspend () -> Unit)? = null

    /** Stands in for the thread bodies are read on: what the test asks for happens, once, before the reading does. */
    private val reading = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            whileReading?.also { whileReading = null }?.let { change -> runBlocking { change() } }
            block.run()
        }
    }

    private fun texts(vararg tags: String) = JsonArray(tags.map(::JsonPrimitive))

    /**
     * A device holding the chat as a build from before tags left it: the chat without tags, and those another device
     * gave it kept unread in the journal, at the stamp the hub holds so that it is not pulled again.
     */
    private suspend fun makeTestSubject(): SyncDevice {
        hub.seed(key, at = 5, body = SyncSamples.body(tagged))
        val device = SyncDevice(hub, background = reading)
        device.syncNow()
        val held = assertNotNull(device.conversations.conversation(tagged.id))
        device.conversations.applyRemote(held.copy(tags = emptyList()))
        val kept = SyncUnknownFieldsDto(body = mapOf("tags" to texts("Plants", "to do"), "mood" to JsonPrimitive("curious")))
        device.sync.updateJournal { it.copy(unknownFields = it.unknownFields + (key to kept)) }
        return device
    }

    @Test
    fun `tags an older build kept unread are read into the chat, without counting as a change, and outlast its next change`() = runTest {
        val device = makeTestSubject()
        val before = assertNotNull(device.conversations.conversation(tagged.id))

        device.syncNow()

        val adopted = assertNotNull(device.conversations.conversation(tagged.id))
        assertEquals(listOf("Plants", "to do"), adopted.tags)
        assertEquals(before.modifiedAt, adopted.modifiedAt)
        assertEquals(mood, device.sync.journal.unknownFields[key])
        assertTrue(device.reported.isEmpty())

        device.conversations.rename(tagged.id, "Kitchen garden")
        device.syncNow()

        val uploaded = assertNotNull(hub.envelope(SyncItemKind.CONVERSATION, tagged.id.raw)?.body)
        assertEquals(JsonPrimitive("Kitchen garden"), uploaded["title"])
        assertEquals(JsonPrimitive("curious"), uploaded["mood"])
        assertEquals(texts("Plants", "to do"), uploaded["tags"])
    }

    @Test
    fun `a chat tagged here since the update carries its own tags and the kept ones, its own first, and the hub is sent both`() = runTest {
        val device = makeTestSubject()
        device.conversations.addTags("seeds, PLANTS", tagged.id)
        val tagging = assertNotNull(device.conversations.conversation(tagged.id)).modifiedAt

        device.syncNow()

        val joined = assertNotNull(device.conversations.conversation(tagged.id))
        assertEquals(listOf("seeds", "PLANTS", "to do"), joined.tags)
        // Joining them is a change made here: stamped anew, and sent.
        assertTrue(joined.modifiedAt > tagging)
        assertEquals(mood, device.sync.journal.unknownFields[key])
        val uploaded = assertNotNull(hub.envelope(SyncItemKind.CONVERSATION, tagged.id.raw)?.body)
        assertEquals(texts("seeds", "PLANTS", "to do"), uploaded["tags"])
        assertEquals(JsonPrimitive("curious"), uploaded["mood"])
    }

    @Test
    fun `a chat that carries eight tags of its own takes none of the kept ones, and they leave the journal all the same`() = runTest {
        val device = makeTestSubject()
        device.conversations.addTags("a,b,c,d,e,f,g,h", tagged.id)

        device.syncNow()

        assertEquals(listOf("a", "b", "c", "d", "e", "f", "g", "h"), device.conversations.conversation(tagged.id)?.tags)
        assertEquals(mood, device.sync.journal.unknownFields[key])
    }

    @Test
    fun `a chat changed while its kept fields were being read is left as it was changed, and reads them at the next run`() = runTest {
        val device = makeTestSubject()
        // The user renames the chat just as the kept fields are put together away from the main thread.
        whileReading = { device.conversations.rename(tagged.id, "Renamed meanwhile") }

        device.interactor.adoptNewlyKnownFields()

        val untouched = assertNotNull(device.conversations.conversation(tagged.id))
        assertEquals("Renamed meanwhile", untouched.title)
        assertTrue(untouched.tags.isEmpty())
        assertNotNull(device.sync.journal.unknownFields[key]?.body?.get("tags"))

        device.interactor.adoptNewlyKnownFields()

        val adopted = assertNotNull(device.conversations.conversation(tagged.id))
        assertEquals("Renamed meanwhile", adopted.title)
        assertEquals(listOf("Plants", "to do"), adopted.tags)
    }
}
