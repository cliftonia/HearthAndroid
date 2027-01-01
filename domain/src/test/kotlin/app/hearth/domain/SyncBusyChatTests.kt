package app.hearth.domain

import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Sync beside a chat that is being written, renamed or streamed while a sync runs: the copy here is never lost to it. */
class SyncBusyChatTests {
    @Test
    fun `a chat whose reply is streaming is neither replaced nor sent until it is finished`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val chat = SyncSamples.conversation("Open")
        device.conversations.save(chat)
        device.syncNow()
        hub.seed(SyncItemKey.conversation(chat.id), at = 9_000_000, body = SyncSamples.body(chat.copy(title = "Renamed elsewhere")))
        device.busy = setOf(chat.id)

        device.syncNow()
        assertEquals("Open", device.conversations.conversation(chat.id)?.title)
        assertTrue(device.sync.journal.cursor < hub.latestSeq)

        device.busy = emptySet()
        device.syncNow()
        assertEquals("Renamed elsewhere", device.conversations.conversation(chat.id)?.title)
        assertEquals(hub.latestSeq, device.sync.journal.cursor)
    }

    @Test
    fun `a chat renamed here while earlier changes of the page were applied is not overwritten`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val chat = SyncSamples.conversation("Open")
        device.conversations.save(chat)
        device.syncNow()
        val arriving = SyncSamples.conversation("Arriving")
        hub.seed(SyncItemKey.conversation(arriving.id), at = 1_400_000, body = SyncSamples.body(arriving))
        hub.seed(SyncItemKey.conversation(chat.id), at = 1_500_000, body = SyncSamples.body(chat.copy(title = "Renamed elsewhere")))
        // The rename is made here, later than the one on the hub, while the first change of the page is written.
        device.onConversationSaved = { saved ->
            if (saved.id == arriving.id) {
                device.now = 2_000_000
                device.conversations.rename(chat.id, "Renamed here")
            }
        }

        device.syncNow()

        assertEquals("Renamed here", device.conversations.conversation(chat.id)?.title)
        assertEquals("Renamed here", SyncSamples.conversation(hub.envelope(SyncItemKind.CONVERSATION, chat.id.raw)).title)
        assertNotNull(device.conversations.conversation(arriving.id))
    }

    @Test
    fun `a hub changed while a sync runs stops the run, and nothing is counted as held by the new hub`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        device.conversations.save(SyncSamples.conversation("One"))
        device.conversations.save(SyncSamples.conversation("Two"))
        val arriving = SyncSamples.conversation("Arriving")
        hub.seed(SyncItemKey.conversation(arriving.id), at = 1_400_000, body = SyncSamples.body(arriving))
        // The address is changed while the pull writes what it received, before anything is pushed.
        device.onConversationSaved = { saved ->
            if (saved.id == arriving.id) device.sync.update(SyncSettings("https://other.example", isEnabled = true))
        }

        assertFailsWith<kotlinx.coroutines.CancellationException> { device.syncNow() }

        assertTrue(hub.puts.isEmpty())
        assertTrue(device.sync.journal.seen.isEmpty())
        assertEquals(null, device.sync.journal.hubId)

        device.onConversationSaved = null
        val other = FakeHub().also { it.hubId = "hub-two" }
        device.hub = other
        device.syncNow()

        assertEquals(3, other.all.size)
    }

    @Test
    fun `a chat renamed here while its received copy was read is not overwritten`() = runTest {
        val hub = FakeHub()
        var whileReading: (suspend () -> Unit)? = null
        // Stands in for the thread bodies are read on: what the test asks for happens, once, before the reading does.
        val reading = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                whileReading?.also { whileReading = null }?.let { change -> runBlocking { change() } }
                block.run()
            }
        }
        val device = SyncDevice(hub, background = reading)
        val chat = SyncSamples.conversation("Open")
        device.conversations.save(chat)
        device.syncNow()
        hub.seed(SyncItemKey.conversation(chat.id), at = 1_500_000, body = SyncSamples.body(chat.copy(title = "Renamed elsewhere")))
        // The rename is made here, later than the one on the hub, after that one was chosen and while it is read.
        whileReading = {
            device.now = 2_000_000
            device.conversations.rename(chat.id, "Renamed here")
        }

        device.syncNow()

        assertEquals("Renamed here", device.conversations.conversation(chat.id)?.title)
        assertEquals("Renamed here", SyncSamples.conversation(hub.envelope(SyncItemKind.CONVERSATION, chat.id.raw)).title)
        assertTrue(device.appliedRemotely.isEmpty())
    }

    @Test
    fun `a chat begun to be written while earlier changes of the page were applied waits, and the cursor with it`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val chat = SyncSamples.conversation("Open")
        device.conversations.save(chat)
        device.syncNow()
        val arriving = SyncSamples.conversation("Arriving")
        hub.seed(SyncItemKey.conversation(arriving.id), at = 1_400_000, body = SyncSamples.body(arriving))
        hub.seed(SyncItemKey.conversation(chat.id), at = 1_500_000, body = SyncSamples.body(chat.copy(title = "Renamed elsewhere")))
        device.onConversationSaved = { saved -> if (saved.id == arriving.id) device.busy = setOf(chat.id) }

        device.syncNow()
        assertEquals("Open", device.conversations.conversation(chat.id)?.title)
        assertEquals(hub.latestSeq - 1, device.sync.journal.cursor)

        device.busy = emptySet()
        device.syncNow()
        assertEquals("Renamed elsewhere", device.conversations.conversation(chat.id)?.title)
    }

    @Test
    fun `a busy chat changed here is not sent until it is finished`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val chat = SyncSamples.conversation("Open")
        device.conversations.save(chat)
        device.busy = setOf(chat.id)

        device.syncNow()
        assertTrue(hub.all.isEmpty())

        device.busy = emptySet()
        device.syncNow()
        assertEquals(1, hub.all.size)
    }
}
