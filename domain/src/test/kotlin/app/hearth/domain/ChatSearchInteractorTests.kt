package app.hearth.domain

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Reading the saved chats for a search: once for each state of them, shared by the searches that overlap. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatSearchInteractorTests {
    private val moment = 1_800_000_000_000
    private val readings = AtomicInteger()

    /** A chat with the given title and messages, the user's and the app's by turns. */
    private fun chat(title: String, texts: List<String>): Conversation {
        val messages = texts.mapIndexed { place, text -> Message(role = if (place % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT, text = text) }
        return Conversation(title = title, messages = messages, createdAt = moment, updatedAt = moment)
    }

    private val garden = chat("Garden", listOf("Plant the tomatoes."))

    /** Counts a reading as it begins, for a test that must act while the chats are being read. */
    private val begun = Semaphore(0)

    /** Holds every reading back until the test lets them go. */
    private val gate = CountDownLatch(1)

    /** The search on threads of its own, each reading held at the gate. */
    private fun makeGatedSubject() = ChatSearchInteractor(Dispatchers.Default) { chats, isCancelled ->
        readings.incrementAndGet()
        begun.release()
        gate.await()
        ChatSearchIndex(chats, isCancelled = isCancelled)
    }

    @Test
    fun `the chats are read once for searches that overlap, kept until a chat changes, and given up when asked`() = runTest {
        val subject = ChatSearchInteractor(StandardTestDispatcher(testScheduler)) { chats, _ ->
            readings.incrementAndGet()
            ChatSearchIndex(chats)
        }

        val first = async { subject.results("tomatoes", listOf(garden), ChatSearchScope()) }
        val second = async { subject.results("garden", listOf(garden), ChatSearchScope()) }
        assertEquals(listOf(garden.id), first.await().map { it.conversationId })
        assertEquals(listOf(garden.id), second.await().map { it.conversationId })
        assertTrue(subject.results("basil", listOf(garden), ChatSearchScope()).isEmpty())
        assertEquals(1, readings.get())

        val changed = garden.copy(messages = garden.messages + Message(role = MessageRole.ASSISTANT, text = "And the basil."), modifiedAt = moment + 1)
        assertEquals(changed.messages[1].id, subject.results("basil", listOf(changed), ChatSearchScope()).first().match?.messageId)
        assertEquals(2, readings.get())

        subject.forget()
        assertEquals(1, subject.results("basil", listOf(changed), ChatSearchScope()).size)
        assertEquals(3, readings.get())
    }

    @Test
    fun `giving up what was read while the chats are being read upsets neither the search waiting nor the next`() = runBlocking {
        val subject = makeGatedSubject()

        val waiting = async(Dispatchers.Default) { subject.results("tomatoes", listOf(garden), ChatSearchScope()) }
        begun.acquire()
        subject.forget()
        val next = async(Dispatchers.Default) { subject.results("plant", listOf(garden), ChatSearchScope()) }
        begun.acquire()
        gate.countDown()

        assertEquals(listOf(10 until 18), waiting.await().first().match?.snippet?.emphasis)
        assertEquals(listOf(0 until 5), next.await().first().match?.snippet?.emphasis)
        // What the later reading gave is kept: a third search reads nothing.
        assertEquals(1, subject.results("garden", listOf(garden), ChatSearchScope()).size)
        assertEquals(2, readings.get())
    }

    @Test
    fun `a search that was cancelled gives nothing and does not stop the reading, which answers the next one`() = runBlocking {
        val subject = makeGatedSubject()

        val overtaken = async(Dispatchers.Default) { subject.results("tomatoes", listOf(garden), ChatSearchScope()) }
        begun.acquire()
        overtaken.cancelAndJoin()
        gate.countDown()

        assertTrue(overtaken.isCancelled)
        assertEquals(listOf(garden.id), subject.results("tomatoes", listOf(garden), ChatSearchScope()).map { it.conversationId })
        assertEquals(1, readings.get())
    }

    @Test
    fun `a reading that fails is not kept, and the next search reads again`() = runTest {
        val subject = ChatSearchInteractor(StandardTestDispatcher(testScheduler)) { chats, _ ->
            if (readings.incrementAndGet() == 1) error("The chats could not be read.")
            ChatSearchIndex(chats)
        }

        // Both searches that waited for the reading are told of its failure.
        val first = async { runCatching { subject.results("tomatoes", listOf(garden), ChatSearchScope()) } }
        val second = async { runCatching { subject.results("garden", listOf(garden), ChatSearchScope()) } }
        assertTrue(first.await().exceptionOrNull() is IllegalStateException)
        assertTrue(second.await().exceptionOrNull() is IllegalStateException)
        assertEquals(1, readings.get())

        assertEquals(listOf(garden.id), subject.results("tomatoes", listOf(garden), ChatSearchScope()).map { it.conversationId })
        assertEquals(listOf(garden.id), subject.results("garden", listOf(garden), ChatSearchScope()).map { it.conversationId })
        assertEquals(2, readings.get())
    }

    @Test
    fun `of the chats changing many times over, only as they last stand are they read`() = runTest {
        val subject = ChatSearchInteractor(StandardTestDispatcher(testScheduler)) { chats, _ ->
            readings.incrementAndGet()
            ChatSearchIndex(chats)
        }

        val searches = (1L..40L).map { change -> async { subject.results("tomatoes", listOf(garden.copy(modifiedAt = moment + change)), ChatSearchScope()) } }
        testScheduler.advanceUntilIdle()

        assertEquals(1, readings.get())
        assertTrue(searches.dropLast(1).all { it.isCancelled })
        assertEquals(listOf(garden.id), searches.last().await().map { it.conversationId })
    }

    @Test
    fun `a reading under way is told to stop when the chats are asked for in another state`() = runBlocking {
        val stopped = CountDownLatch(1)
        val subject = ChatSearchInteractor(Dispatchers.Default) { chats, isCancelled ->
            // The first reading goes on until it is told to stop, as one over many chats would.
            if (readings.incrementAndGet() == 1) {
                begun.release()
                while (!isCancelled()) Thread.sleep(1)
                stopped.countDown()
            }
            ChatSearchIndex(chats, isCancelled = isCancelled)
        }
        val changed = garden.copy(title = "Orchard", modifiedAt = moment + 1)

        val overtaken = async(Dispatchers.Default) { runCatching { subject.results("garden", listOf(garden), ChatSearchScope()) } }
        begun.acquire()
        val next = subject.results("orchard", listOf(changed), ChatSearchScope())

        assertTrue(stopped.await(5, TimeUnit.SECONDS))
        assertTrue(overtaken.await().exceptionOrNull() is CancellationException)
        assertEquals(listOf(changed.id), next.map { it.conversationId })
        // What the later reading gave is kept: nothing is read for the same chats again.
        assertEquals(1, subject.results("orchard", listOf(changed), ChatSearchScope()).size)
        assertEquals(2, readings.get())
    }
}
