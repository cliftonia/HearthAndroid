package app.hearth.drawer

import app.hearth.domain.ChatSearchResult
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationDataProvider
import app.hearth.domain.ConversationStore
import app.hearth.domain.Message
import app.hearth.domain.MessageRole
import app.hearth.domain.Project
import app.hearth.domain.ProjectDataProvider
import app.hearth.domain.ProjectStore
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test

/** That the chat list never rests on what a search found for words other than those in the field. */
@OptIn(ExperimentalCoroutinesApi::class)
class DrawerSearchStaleTests {
    private val garden = Conversation(title = "Garden", messages = listOf(Message(role = MessageRole.USER, text = "A soothing habit.")))
    private val boat = Conversation(title = "Boat", messages = listOf(Message(role = MessageRole.USER, text = "Paint the hull.")))

    /** What was searched for, in order, and the searches still held back. */
    private val asked = mutableListOf<String>()
    private val held = mutableListOf<CompletableDeferred<Unit>>()

    /**
     * A search that answers only when the test lets it, with a different chat for each thing searched for, and
     * whether or not it was cancelled meanwhile, as the worst search would.
     */
    private fun slowSearch(answers: Map<String, Conversation>) = DrawerSearch(
        results = { query, _, _ ->
            asked += query
            val gate = CompletableDeferred<Unit>().also { held += it }
            withContext(NonCancellable) { gate.await() }
            listOfNotNull(answers[query]).map { ChatSearchResult(it.id, null) }
        },
        forget = {},
    )

    /** Lets every search that is held back answer. */
    private fun TestScope.release() {
        held.forEach { it.complete(Unit) }
        held.clear()
        runCurrent()
    }

    /** Lets the typing's pause pass, so that the search for what is in the field begins. */
    private fun TestScope.pause() {
        advanceTimeBy(DrawerSearch.DEBOUNCE_MILLIS)
        runCurrent()
    }

    /** The chat list over the two saved chats. */
    private suspend fun TestScope.makeTestSubject(search: DrawerSearch, projects: List<Project> = emptyList()): DrawerPresenter {
        val store = ConversationStore(ConversationDataProvider(loadAll = { listOf(garden, boat) }, save = {}, delete = {}))
        store.load()
        val projectStore = ProjectStore(ProjectDataProvider(loadAll = { projects }, save = {}, delete = {}))
        projectStore.load()
        return DrawerPresenter(this, store, projectStore, search = search)
    }

    private val DrawerPresenter.foundTitles get() = searchResults.value?.map { it.row.conversation.title }

    @Test
    fun `letters typed while the first search after an empty field is still reading are the ones answered`() = runTest {
        val subject = makeTestSubject(slowSearch(mapOf("Ooth" to garden, "Oothin" to boat)))
        subject.queryAction("soothing")
        subject.queryAction("")

        subject.queryAction("Ooth")
        pause()
        subject.queryAction("Oothi")
        subject.queryAction("Oothin")
        pause()
        assertEquals(listOf("Ooth", "Oothin"), asked)
        release()
        advanceUntilIdle()

        assertEquals(listOf("Ooth", "Oothin"), asked)
        assertEquals(listOf("Boat"), subject.foundTitles)
    }

    @Test
    fun `a search overtaken while it runs shows nothing of its own`() = runTest {
        val subject = makeTestSubject(slowSearch(mapOf("boat" to boat)))

        subject.queryAction("boat")
        pause()
        subject.queryAction("")
        release()
        advanceUntilIdle()

        assertEquals(listOf("boat"), asked)
        assertNull(subject.searchResults.value)
    }

    @Test
    fun `what a search found for other chats than are now looked at is not shown, and the search is made again`() = runTest {
        val project = Project(name = "Garden")
        val subject = makeTestSubject(slowSearch(mapOf("Ooth" to garden)), projects = listOf(project))
        subject.queryAction("Ooth")
        pause()

        // Nothing overtakes the search under way, yet what it will find is no longer what is wanted.
        subject.selectProjectAction(project.id)
        release()

        assertNull(subject.searchResults.value)
        pause()
        assertEquals(listOf("Ooth", "Ooth"), asked)
        release()
        advanceUntilIdle()

        assertEquals(listOf("Garden"), subject.foundTitles)
    }
}
