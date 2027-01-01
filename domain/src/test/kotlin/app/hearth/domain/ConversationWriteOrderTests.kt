package app.hearth.domain

import java.io.IOException
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Test

/**
 * Writes and deletions of one chat reach the disk in the order they were asked for, a copy from another device
 * included, though each is encoded and written on other threads.
 *
 * The store is changed from one thread, as in the app, and its real files are used: the order is kept by
 * `FileStoreService`, whose one queue for the folder each write joins as it is asked for, before any of its work
 * moves to another thread. Nothing here looks at a clock: every change is begun before the first has finished, and
 * what the disk is left with is read once all are done.
 */
class ConversationWriteOrderTests {
    /** A chat large enough that encoding it takes far longer than asking for the next change does. */
    private val garden = Conversation(
        title = "Garden",
        messages = (1..200).map { Message(role = MessageRole.USER, text = "Plant the tomatoes. ".repeat(500)) },
        updatedAt = 100,
    )
    private val boat = Conversation(title = "Boat", updatedAt = 200)

    /** Runs the test over a store whose files are in a folder of their own, already holding the two chats. */
    private fun withStore(test: suspend (ConversationStore, ConversationDataProvider) -> Unit) {
        val directory = Files.createTempDirectory("hearth-order").toFile()
        try {
            runBlocking {
                val provider = ConversationDataProvider.live(directory)
                provider.save(garden)
                provider.save(boat)
                val store = ConversationStore(provider)
                store.load()
                test(store, provider)
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun ConversationDataProvider.onDisk(id: ConversationId): Conversation? = loadAll().firstOrNull { it.id == id }

    @Test
    fun `a rename, a tag and a pin of one chat reach the disk in order, each begun before the one before it was written`() = withStore { store, provider ->
        val id = garden.id

        coroutineScope {
            val changes = listOf(
                launch { store.rename(id, "Kitchen garden") },
                launch { store.addTags("plants", id) },
                launch { store.setPinned(true, id) },
                // A change to another chat in between takes its own turn and disturbs neither.
                launch { store.addTags("hull", boat.id) },
                launch { store.addTags("to do", id) },
                launch { store.removeTag("plants", id) },
                launch { store.rename(id, "Beds") },
            )
            changes.joinAll()
        }

        val kept = assertNotNull(store.conversation(id))
        assertEquals("Beds", kept.title)
        assertEquals(listOf("to do"), kept.tags)
        assertEquals(true, kept.isPinned)
        // What the disk was left with is the chat as the store holds it: the last change asked for, not an earlier one.
        assertEquals(kept, provider.onDisk(id))
        assertEquals(store.conversation(boat.id), provider.onDisk(boat.id))
        assertEquals(listOf("hull"), provider.onDisk(boat.id)?.tags)
    }

    @Test
    fun `a change from another device waits behind a save of the same chat that is under way`() = withStore { store, provider ->
        val remote = garden.copy(title = "From the other device", tags = listOf("theirs"), modifiedAt = 5_000_000_000_000)

        coroutineScope {
            val local = launch { store.addTags("mine", garden.id) }
            val received = launch { store.applyRemote(remote) }
            joinAll(local, received)
        }

        assertEquals(remote, provider.onDisk(garden.id))
        assertEquals(remote, store.conversation(garden.id))
    }

    @Test
    fun `a deletion asked for after a tag is not undone by the tag's write`() = withStore { store, provider ->
        coroutineScope {
            val tagged = launch { store.addTags("plants", garden.id) }
            val deleted = launch { store.delete(garden.id) }
            joinAll(tagged, deleted)
        }

        assertEquals(null, store.conversation(garden.id))
        assertEquals(null, provider.onDisk(garden.id))
        assertEquals(listOf(boat.id), provider.loadAll().map { it.id })
    }

    @Test
    fun `a tag given while a copy from another device is being written is given to that copy, in the list and on disk`() = withStore { store, provider ->
        val remote = garden.copy(title = "From the other device", modifiedAt = 5_000_000_000_000)

        coroutineScope {
            val received = launch { store.applyRemote(remote) }
            val tagged = launch { store.addTags("mine", garden.id) }
            joinAll(received, tagged)
        }

        val kept = assertNotNull(store.conversation(garden.id))
        assertEquals("From the other device", kept.title)
        assertEquals(listOf("mine"), kept.tags)
        assertEquals(kept, provider.onDisk(garden.id))
    }

    @Test
    fun `a tag given to one chat while another device's deleted project lets its chats go one by one is kept`() = withStore { store, provider ->
        val project = ProjectId("garden-work")
        store.setProject(project, garden.id)
        store.setProject(project, boat.id)

        coroutineScope {
            val released = launch { store.releaseRemote(project) }
            // The newest chat is being written; the other, whose turn has not come, is tagged.
            val tagged = launch { store.addTags("plants", garden.id) }
            joinAll(released, tagged)
        }

        val kept = assertNotNull(store.conversation(garden.id))
        assertEquals(listOf("plants"), kept.tags)
        assertEquals(null, kept.projectId)
        assertEquals(kept, provider.onDisk(garden.id))
    }

    @Test
    fun `a write that fails does not undo a later change of the same chat`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val store = ConversationStore(
            ConversationDataProvider(
                loadAll = { listOf(boat) },
                save = {
                    gate.await()
                    if (it.title == "Boat") throw IOException("the disk is full")
                },
                delete = {},
            ),
        )
        store.load()

        val failing = async { runCatching { store.addTags("hull", boat.id) } }
        val later = launch { store.rename(boat.id, "Dinghy") }
        yield()
        gate.complete(Unit)
        later.join()

        assertEquals(true, failing.await().isFailure)
        // The later change was made to the chat as tagged, so its write holds both.
        assertEquals("Dinghy", store.conversation(boat.id)?.title)
        assertEquals(listOf("hull"), store.conversation(boat.id)?.tags)
    }
}
