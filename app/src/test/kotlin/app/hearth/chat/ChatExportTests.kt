package app.hearth.chat

import app.hearth.domain.ChatFileKind
import app.hearth.domain.ChatFileProvider
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationHtmlExporter
import app.hearth.domain.Message
import app.hearth.domain.MessageRole
import app.hearth.domain.SharedChatFile
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test

/** What the pretend phone was asked while a chat's file was made, and how a test has it answer. */
internal class ChatFilesFixture {
    /** The pages handed to the printer, the files written by name, and the addresses of the files removed. */
    val printed = mutableListOf<String>()
    val written = mutableMapOf<String, ByteArray>()
    val removed = mutableListOf<String>()

    /** Whether the phone cannot print, or cannot write, as when its web view is missing or its disk is full. */
    var isPrintingFailing = false
    var isWritingFailing = false

    /** What laying the page out ends with on a phone it is too much for; `null` when it is not. */
    var layoutError: Error? = null

    /** What the printer, and the writing of the file, wait for before they finish; `null` finishes at once. */
    var printerHold: CompletableDeferred<Unit>? = null
    var writingHold: CompletableDeferred<Unit>? = null

    val provider = ChatFileProvider(
        wording = ConversationHtmlExporter.Wording(
            userLabel = "You",
            assistantLabel = "Hearth",
            untitled = "New chat",
            sources = "Sources",
            picture = "Picture",
            pictureLeftOut = "Picture left out",
            date = { "moment $it" },
            footer = { "Exported from Hearth on $it" },
        ),
        fallbackName = "Chat",
        renderPdf = { html, into ->
            layoutError?.let { throw it }
            printed += html
            printerHold?.await()
            if (isPrintingFailing) throw IOException("The page could not be printed")
            into.write(PDF)
        },
        write = { name, content ->
            val data = ByteArrayOutputStream().also { content(it) }.toByteArray()
            // A disk finishes what it has begun, whether or not the file is still wanted.
            withContext(NonCancellable) { writingHold?.await() }
            if (isWritingFailing) throw IOException("The disk is full")
            written[name] = data
            address(name)
        },
        remove = { removed += it },
    )

    companion object {
        val PDF = "%PDF-test".toByteArray()

        /** Where the pretend phone keeps a file of the given name. */
        fun address(name: String) = "content://files/exports/$name"
    }
}

/** Sharing the open chat as a file, from Share in its menu. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatExportTests {
    private val tea = Conversation(
        title = "Tea: a/b",
        messages = listOf(Message(role = MessageRole.USER, text = "Which tea?"), Message(role = MessageRole.ASSISTANT, text = "**Green.**")),
    )

    /** The chat presenter open on a chat, over a phone whose printing and writing a test watches and sets. */
    private suspend fun TestScope.opened(chat: Conversation = tea): ChatPresenterFixture {
        val fixture = ChatPresenterFixture(this, stored = listOf(chat))
        fixture.load()
        fixture.subject.selectConversationAction(chat.id)
        return fixture
    }

    private val ChatPresenterFixture.shown get() = subject.viewModel.value

    @Test
    fun `a web page is written as the chat's page, under a name made from its title, and shared`() = runTest {
        val fixture = opened()

        fixture.subject.shareChatFileAction(ChatFileKind.WEB_PAGE)
        advanceUntilIdle()

        val page = fixture.files.written.getValue("Tea a b.html").decodeToString()
        assertTrue("<h1>Tea: a/b</h1>" in page)
        assertTrue("<p><strong>Green.</strong></p>" in page)
        // The fixture's clock stands at nothing.
        assertTrue("<p>Exported from Hearth on moment 0</p>" in page)
        assertTrue(fixture.files.printed.isEmpty())
        assertEquals(SharedChatFile(ChatFilesFixture.address("Tea a b.html"), ChatFileKind.WEB_PAGE), fixture.shown.sharedChatFile)
        assertFalse(fixture.shown.isMakingChatFile)
        assertNull(fixture.shown.error)
    }

    @Test
    fun `a PDF is printed from the same page, and what the printer made is written and shared`() = runTest {
        val fixture = opened()

        fixture.subject.shareChatFileAction(ChatFileKind.PDF)
        advanceUntilIdle()

        assertEquals(1, fixture.files.printed.size)
        assertTrue("<h1>Tea: a/b</h1>" in fixture.files.printed.single())
        assertEquals(setOf("Tea a b.pdf"), fixture.files.written.keys)
        assertContentEquals(ChatFilesFixture.PDF, fixture.files.written["Tea a b.pdf"])
        assertEquals(SharedChatFile(ChatFilesFixture.address("Tea a b.pdf"), ChatFileKind.PDF), fixture.shown.sharedChatFile)
    }

    @Test
    fun `a chat with no title, a private one included, is shared under the fallback name`() = runTest {
        val fixture = opened(Conversation(messages = tea.messages, isPrivate = true, isImported = true))

        fixture.subject.shareChatFileAction(ChatFileKind.WEB_PAGE)
        advanceUntilIdle()

        assertEquals(setOf("Chat.html"), fixture.files.written.keys)
    }

    @Test
    fun `a file that cannot be written is said so, with no retry, and nothing is shared`() = runTest {
        val fixture = opened()
        fixture.files.isWritingFailing = true

        fixture.subject.shareChatFileAction(ChatFileKind.PDF)
        advanceUntilIdle()

        assertEquals(ErrorViewConfiguration(ErrorKind.EXPORT_FAILED), fixture.shown.error)
        assertEquals(false, fixture.shown.error?.canRetry)
        assertNull(fixture.shown.sharedChatFile)
        assertFalse(fixture.shown.isMakingChatFile)
    }

    @Test
    fun `a chat that is more than the phone can lay out is said so like any other failure, and the app carries on`() = runTest {
        val fixture = opened()

        listOf(StackOverflowError(), OutOfMemoryError()).forEach { error ->
            fixture.files.layoutError = error
            fixture.subject.dismissErrorAction()
            fixture.subject.shareChatFileAction(ChatFileKind.PDF)
            advanceUntilIdle()

            assertEquals(ErrorViewConfiguration(ErrorKind.EXPORT_FAILED), fixture.shown.error)
            assertFalse(fixture.shown.isMakingChatFile)
            assertTrue(fixture.files.written.isEmpty())
        }
    }

    @Test
    fun `a page that cannot be printed is said so, nothing is written, and another file can be asked for`() = runTest {
        val fixture = opened()
        fixture.files.isPrintingFailing = true

        fixture.subject.shareChatFileAction(ChatFileKind.PDF)
        advanceUntilIdle()

        assertEquals(ErrorViewConfiguration(ErrorKind.EXPORT_FAILED), fixture.shown.error)
        assertTrue(fixture.files.written.isEmpty())
        assertTrue(fixture.shown.canShareChatFile)

        fixture.subject.shareChatFileAction(ChatFileKind.WEB_PAGE)
        advanceUntilIdle()

        assertEquals(setOf("Tea a b.html"), fixture.files.written.keys)
    }

    @Test
    fun `while a file is being made the menu is told, and asking again makes no second file`() = runTest {
        val fixture = opened()
        val hold = CompletableDeferred<Unit>().also { fixture.files.printerHold = it }

        fixture.subject.shareChatFileAction(ChatFileKind.PDF)
        advanceUntilIdle()
        assertTrue(fixture.shown.isMakingChatFile)
        assertFalse(fixture.shown.canShareChatFile)
        fixture.subject.shareChatFileAction(ChatFileKind.WEB_PAGE)
        fixture.subject.shareChatFileAction(ChatFileKind.PDF)
        hold.complete(Unit)
        advanceUntilIdle()

        assertEquals(setOf("Tea a b.pdf"), fixture.files.written.keys)
        assertEquals(1, fixture.files.printed.size)
        assertFalse(fixture.shown.isMakingChatFile)
    }

    @Test
    fun `while a file waits for the share sheet no other is made, and once the sheet has it one can be`() = runTest {
        val fixture = opened()
        fixture.subject.shareChatFileAction(ChatFileKind.WEB_PAGE)
        advanceUntilIdle()
        val file = checkNotNull(fixture.shown.sharedChatFile)
        assertFalse(fixture.shown.canShareChatFile)

        fixture.subject.shareChatFileAction(ChatFileKind.PDF)
        advanceUntilIdle()
        assertEquals(setOf("Tea a b.html"), fixture.files.written.keys)

        fixture.subject.chatFileSharedAction(file, hasOpened = true)
        advanceUntilIdle()
        // The app chosen may not have read the file yet, so it is left where it is.
        assertTrue(fixture.files.removed.isEmpty())
        assertNull(fixture.shown.sharedChatFile)
        fixture.subject.shareChatFileAction(ChatFileKind.PDF)
        advanceUntilIdle()

        assertEquals(setOf("Tea a b.html", "Tea a b.pdf"), fixture.files.written.keys)
    }

    @Test
    fun `a file the share sheet could not be opened for is removed`() = runTest {
        val fixture = opened()
        fixture.subject.shareChatFileAction(ChatFileKind.WEB_PAGE)
        advanceUntilIdle()
        val file = checkNotNull(fixture.shown.sharedChatFile)

        fixture.subject.chatFileSharedAction(file, hasOpened = false)
        advanceUntilIdle()

        assertNull(fixture.shown.sharedChatFile)
        assertEquals(listOf(ChatFilesFixture.address("Tea a b.html")), fixture.files.removed)
    }

    @Test
    fun `opening another chat gives the file up, nothing is shared or written, and a file of the new chat can be made`() = runTest {
        val fixture = opened()
        val hold = CompletableDeferred<Unit>().also { fixture.files.printerHold = it }

        fixture.subject.shareChatFileAction(ChatFileKind.PDF)
        advanceUntilIdle()
        fixture.subject.newChatAction()
        // At once, before the printer has let go.
        assertFalse(fixture.shown.isMakingChatFile)
        hold.complete(Unit)
        advanceUntilIdle()

        assertNull(fixture.shown.sharedChatFile)
        assertNull(fixture.shown.error)
        assertTrue(fixture.files.written.isEmpty())
        assertFalse(fixture.shown.isMakingChatFile)

        fixture.files.printerHold = null
        fixture.subject.shareChatFileAction(ChatFileKind.WEB_PAGE)
        advanceUntilIdle()

        assertEquals(setOf("Chat.html"), fixture.files.written.keys)
        assertFalse(fixture.shown.isMakingChatFile)
    }

    @Test
    fun `a file given up while it is being written is removed, and a file asked for meanwhile is made after it`() = runTest {
        val fixture = opened()
        val hold = CompletableDeferred<Unit>().also { fixture.files.writingHold = it }

        fixture.subject.shareChatFileAction(ChatFileKind.WEB_PAGE)
        advanceUntilIdle()
        fixture.subject.newChatAction()
        fixture.subject.shareChatFileAction(ChatFileKind.WEB_PAGE)
        advanceUntilIdle()
        // The new chat's file waits for the one given up to be out of the way.
        assertTrue(fixture.shown.isMakingChatFile)
        assertTrue(fixture.files.written.isEmpty())
        hold.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(ChatFilesFixture.address("Tea a b.html")), fixture.files.removed)
        assertEquals(SharedChatFile(ChatFilesFixture.address("Chat.html"), ChatFileKind.WEB_PAGE), fixture.shown.sharedChatFile)
        assertFalse(fixture.shown.isMakingChatFile)
    }

    @Test
    fun `quieting the chat ahead of an erase gives the file up and waits until nothing more is written`() = runTest {
        val fixture = opened()
        fixture.files.printerHold = CompletableDeferred()

        fixture.subject.shareChatFileAction(ChatFileKind.PDF)
        advanceUntilIdle()
        fixture.subject.quietAction()

        assertFalse(fixture.shown.isMakingChatFile)
        assertEquals(true, fixture.subject.chatFileJob?.isCompleted)
        assertTrue(fixture.files.written.isEmpty())
    }
}
