package app.hearth.domain

import java.io.IOException
import java.io.InputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Bringing the chats of an export into the store: where they land, what sync is told, and what is left alone. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatImportInteractorTests {
    /** A store that holds the given chats, the interactor over it, and a record of what was written and told. */
    private class Fixture(scope: TestScope, stored: List<Conversation> = emptyList()) {
        val saved = mutableListOf<Conversation>()
        val changes = mutableListOf<SyncLocalChange>()

        /** The file that is "chosen", whatever address is given; `null` for one that cannot be opened. */
        var file: String? = "[]"

        /** How large the device says the file is; `null` for its true size. */
        var byteCount: Long? = null
        var maximumHeap = 512L * 1024 * 1024

        /** How many more chats can be written before the disk is full; `null` for a disk with room. */
        var room: Int? = null

        /** Reads the chosen file, in place of its text, when set. */
        var open: (() -> InputStream)? = null

        /** Called as each chat is written. */
        var onSaved: () -> Unit = {}
        val store = ConversationStore(
            ConversationDataProvider(
                loadAll = { stored },
                save = {
                    room?.let { left ->
                        if (left <= 0) throw IOException("disk full")
                        room = left - 1
                    }
                    saved += it
                    onSaved()
                },
                delete = {},
            ),
            now = { NOW },
        )
        val subject = ChatImportInteractor(
            store = store,
            pictureLabel = "[picture]",
            maximumHeap = { maximumHeap },
            file = { _ ->
                val text = file ?: throw IOException("gone")
                ChatImportFile(byteCount ?: text.length.toLong()) { open?.invoke() ?: text.byteInputStream() }
            },
            now = { NOW },
            dispatcher = StandardTestDispatcher(scope.testScheduler),
        )

        suspend fun prepare() {
            store.load()
            store.onLocalChange = { changes += it }
        }

        val titles get() = store.conversations.value.map { it.title }
    }

    /** A chat of one question and one answer, last active at the given time. */
    private fun chat(id: String, updated: Int): String =
        """
        {"title": "$id", "create_time": ${updated - 10}, "update_time": $updated, "conversation_id": "$id", "current_node": "a",
         "mapping": {
          "u": {"parent": null, "children": ["a"], "message": {"author": {"role": "user"}, "content": {"content_type": "text", "parts": ["Hi"]}}},
          "a": {"parent": "u", "children": [], "message": {"author": {"role": "assistant"}, "content": {"content_type": "text", "parts": ["Hello"]}}}
         }}
        """

    private fun file(vararg chats: String) = "[${chats.joinToString(",")}]"

    @Test
    fun `imported chats are written, listed by their own dates, stamped as changed now, and sync is told once`() = runTest {
        val fixture = Fixture(this, stored = listOf(Conversation(title = "Mine", updatedAt = 200_000))).apply { prepare() }
        fixture.file = file(chat("old", updated = 100), chat("new", updated = 300), "7")

        val outcome = fixture.subject.importChatGpt(ADDRESS)

        assertEquals(ChatImportOutcome(importedCount = 2, unreadableCount = 1), outcome)
        assertEquals(listOf("new", "Mine", "old"), fixture.titles)
        assertEquals(listOf("old", "new"), fixture.saved.map { it.title })
        assertTrue(fixture.saved.all { it.modifiedAt == NOW && !it.isPrivate && it.modelId == null && it.isImported })
        assertEquals(1, fixture.changes.size)
    }

    @Test
    fun `importing the same file again adds nothing and changes no chat that is held`() = runTest {
        val fixture = Fixture(this).apply { prepare() }
        fixture.file = file(chat("one", updated = 100), chat("two", updated = 200))
        fixture.subject.importChatGpt(ADDRESS)
        fixture.store.rename(fixture.store.conversations.value.last().id, "Renamed here")
        val held = fixture.store.conversations.value

        val outcome = fixture.subject.importChatGpt(ADDRESS)

        assertEquals(ChatImportOutcome(importedCount = 0, alreadyHereCount = 2), outcome)
        assertEquals(held, fixture.store.conversations.value)
        assertEquals(3, fixture.saved.size)
    }

    @Test
    fun `the largest file read is as large as the memory the app may use, and never more than the limit for any device`() = runTest {
        val megabyte = 1024L * 1024
        assertEquals(256 * megabyte, ChatImportInteractor.maximumFileBytes(256 * megabyte))
        assertEquals(400 * megabyte, ChatImportInteractor.maximumFileBytes(512 * megabyte))

        val fixture = Fixture(this).apply { prepare() }
        fixture.file = file(chat("one", updated = 100))
        fixture.byteCount = 1024
        fixture.maximumHeap = 1023
        assertEquals(ChatImportErrorKind.FILE_TOO_LARGE, assertFailsWith<ChatImportError> { fixture.subject.importChatGpt(ADDRESS) }.kind)
        assertTrue(fixture.titles.isEmpty())

        fixture.maximumHeap = 1024
        assertEquals(1, fixture.subject.importChatGpt(ADDRESS).importedCount)
    }

    @Test
    fun `a file with more text than an eighth of the app's memory is taken a part at a time, each time it is chosen`() = runTest {
        val fixture = Fixture(this).apply { prepare() }
        // Each chat keeps seven characters, "Hi" and "Hello"; fourteen may be taken at once.
        fixture.file = file(chat("one", updated = 100), chat("two", updated = 200), chat("three", updated = 300), chat("four", updated = 400))
        fixture.byteCount = 1
        fixture.maximumHeap = 8 * 14

        assertEquals(ChatImportOutcome(importedCount = 2, isCapped = true), fixture.subject.importChatGpt(ADDRESS))
        assertEquals(listOf("two", "one"), fixture.titles)

        assertEquals(ChatImportOutcome(importedCount = 2, alreadyHereCount = 2), fixture.subject.importChatGpt(ADDRESS))
        assertEquals(listOf("four", "three", "two", "one"), fixture.titles)
    }

    @Test
    fun `a file there is no room to read is said to be too large, and nothing is added`() = runTest {
        val fixture = Fixture(this).apply { prepare() }
        fixture.open = { throw OutOfMemoryError("no room") }

        assertEquals(ChatImportErrorKind.FILE_TOO_LARGE, assertFailsWith<ChatImportError> { fixture.subject.importChatGpt(ADDRESS) }.kind)
        assertTrue(fixture.titles.isEmpty())
    }

    @Test
    fun `a file that is not an export, or cannot be read, is refused and nothing is added`() = runTest {
        val fixture = Fixture(this).apply { prepare() }

        listOf("{\"hello\": true}", "[]", "not json at all", "", "[${chat("one", updated = 100)}, {").forEach { text ->
            fixture.file = text
            assertEquals(ChatImportErrorKind.NOT_AN_EXPORT, assertFailsWith<ChatImportError>(text) { fixture.subject.importChatGpt(ADDRESS) }.kind)
        }
        fixture.file = null
        assertEquals(ChatImportErrorKind.UNREADABLE_FILE, assertFailsWith<ChatImportError> { fixture.subject.importChatGpt(ADDRESS) }.kind)

        assertTrue(fixture.titles.isEmpty())
        assertTrue(fixture.changes.isEmpty())
    }

    @Test
    fun `when the disk fills part of the way, what was written is kept and listed, and trying again carries on`() = runTest {
        val fixture = Fixture(this).apply { prepare() }
        fixture.file = file(chat("one", updated = 100), chat("two", updated = 200))
        fixture.room = 1

        assertEquals(ChatImportErrorKind.SAVE_FAILED, assertFailsWith<ChatImportError> { fixture.subject.importChatGpt(ADDRESS) }.kind)
        assertEquals(listOf("one"), fixture.titles)

        fixture.room = null
        val outcome = fixture.subject.importChatGpt(ADDRESS)
        assertEquals(ChatImportOutcome(importedCount = 1, alreadyHereCount = 1), outcome)
        assertEquals(listOf("two", "one"), fixture.titles)
    }

    @Test
    fun `an import given up while the file is read adds nothing`() = runTest {
        val fixture = Fixture(this).apply { prepare() }
        val text = file(chat("one", updated = 100))
        lateinit var importing: Job
        // It is given up as the file is opened, and the file is read to its end all the same.
        fixture.open = {
            importing.cancel()
            text.byteInputStream()
        }

        importing = launch { fixture.subject.importChatGpt(ADDRESS) }
        importing.join()

        assertTrue(fixture.saved.isEmpty())
        assertTrue(fixture.titles.isEmpty())
    }

    @Test
    fun `an import given up part of the way writes no more chats, lists those written and tells sync nothing`() = runTest {
        val fixture = Fixture(this).apply { prepare() }
        val chats = listOf("one", "two", "three").map { Conversation(title = it, isImported = true) }
        lateinit var importing: Job
        fixture.onSaved = { importing.cancel() }

        importing = launch { fixture.store.addImported(chats) }
        importing.join()

        assertEquals(listOf("one"), fixture.saved.map { it.title })
        assertEquals(listOf("one"), fixture.titles)
        assertTrue(fixture.changes.isEmpty())
    }

    @Test
    fun `an imported chat keeps its mark through sync, and one that was not is written without it`() {
        val imported = Conversation(title = "Trip", isImported = true)

        assertEquals(true, conversationBody(imported).isImported)
        assertEquals(null, conversationBody(imported.copy(isImported = false)).isImported)
        assertTrue(conversationFrom(conversationBody(imported), imported.id, modifiedAt = NOW).isImported)
        assertTrue("isImported" !in conversationJson(imported.copy(isImported = false)))
    }

    private companion object {
        const val NOW = 2_000_000_000_000L
        const val ADDRESS = "content://files/conversations.json"
    }
}
