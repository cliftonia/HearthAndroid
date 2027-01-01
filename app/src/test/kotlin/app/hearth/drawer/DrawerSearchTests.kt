package app.hearth.drawer

import app.hearth.domain.ChatSearchIndex
import app.hearth.domain.ChatSearchInteractor
import app.hearth.domain.ChatSearchResult
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationDataProvider
import app.hearth.domain.ConversationId
import app.hearth.domain.ConversationStore
import app.hearth.domain.Message
import app.hearth.domain.MessageId
import app.hearth.domain.MessageRole
import app.hearth.domain.Project
import app.hearth.domain.ProjectDataProvider
import app.hearth.domain.ProjectId
import app.hearth.domain.ProjectStore
import app.hearth.shared.UndoPresenter
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Searching the chats from the chat list: waiting for the typing to pause, what is listed, and asking for a chat to
 * be opened at the message that was found.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DrawerSearchTests {
    private val garden = Conversation(
        title = "Garden",
        messages = listOf(
            Message(role = MessageRole.USER, text = "When do I plant tomatoes?"),
            Message(role = MessageRole.ASSISTANT, text = "Plant the tomatoes in spring, once the frost has passed."),
        ),
    )
    private val secret = said("Surprise", "Tomatoes for her birthday.").copy(isPrivate = true)
    private val imported = said("Tomato history", "Old notes.").copy(isImported = true)
    private val boat = said("Boat", "Paint the hull.")

    private fun said(title: String, text: String) = Conversation(title = title, messages = listOf(Message(role = MessageRole.USER, text = text)))

    private var isOnScreen = true
    private val undo = UndoPresenter()
    private lateinit var store: ConversationStore

    /** What the search was asked for, and how often it was told to give up what it kept. */
    private val asked = mutableListOf<Pair<String, ProjectId?>>()
    private var forgottenCount = 0

    /** How often the chats were read for the search. */
    private var readingCount = 0

    /** The real search, reading and searching on the test's own clock, with a note of what it is asked. */
    private fun TestScope.liveSearch(): DrawerSearch {
        val interactor = ChatSearchInteractor(StandardTestDispatcher(testScheduler)) { chats, isCancelled ->
            readingCount += 1
            ChatSearchIndex(chats, isCancelled = isCancelled)
        }
        return DrawerSearch(
            results = { query, conversations, scope ->
                asked += query to scope.projectId
                interactor.results(query, conversations, scope)
            },
            forget = {
                forgottenCount += 1
                interactor.forget()
            },
        )
    }

    /** A search that finds the given chats whatever it is asked. */
    private fun fixedSearch(found: List<ConversationId>) = DrawerSearch(results = { _, _, _ -> found.map { ChatSearchResult(it, null) } }, forget = {})

    /** The chat list over the saved chats. */
    private suspend fun TestScope.makeTestSubject(
        chats: List<Conversation> = listOf(garden, secret, imported, boat),
        projects: List<Project> = emptyList(),
        search: DrawerSearch = liveSearch(),
    ): DrawerPresenter {
        store = ConversationStore(ConversationDataProvider(loadAll = { chats }, save = {}, delete = {}))
        store.load()
        val projectStore = ProjectStore(ProjectDataProvider(loadAll = { projects }, save = {}, delete = {}))
        projectStore.load()
        return DrawerPresenter(this, store, projectStore, undo, search = search, isOnScreen = { isOnScreen })
    }

    /** Types the words and waits for the search they start. */
    private fun TestScope.search(query: String, subject: DrawerPresenter) {
        // Typing starts the search; the same words again are searched for as the view asks when a chat changes.
        if (subject.query.value == query) subject.searchAction() else subject.queryAction(query)
        advanceUntilIdle()
    }

    private val DrawerPresenter.foundTitles get() = searchResults.value?.map { it.row.conversation.title }

    @Test
    fun `what is found is listed best first, with who said the matching message and the words marked`() = runTest {
        val subject = makeTestSubject()

        search(" tomato ", subject)

        val found = checkNotNull(subject.searchResults.value)
        // A title that matches comes first and has no line; private and imported chats are searched like any other.
        assertEquals(listOf("Tomato history", "Surprise", "Garden"), subject.foundTitles)
        assertEquals(listOf(null, MessageRole.USER, MessageRole.USER), found.map { it.match?.role })
        assertEquals(garden.messages[0].id, found.last().match?.messageId)
        assertEquals("…do I plant tomatoes?", found.last().match?.snippet)
        assertEquals(listOf(12 until 20), found.last().match?.emphasis)

        // A reply that matches is said to be the app's.
        search("frost", subject)
        assertEquals(listOf(MessageRole.ASSISTANT), subject.searchResults.value?.map { it.match?.role })
    }

    @Test
    fun `nothing typed shows the list as it always is, at once, and a search that finds nothing an empty one`() = runTest {
        val subject = makeTestSubject()
        assertNull(subject.searchResults.value)

        search("zebra", subject)
        assertEquals(emptyList<DrawerSearchResult>(), subject.searchResults.value)

        subject.queryAction("   ")
        assertNull(subject.searchResults.value)
        assertEquals(DrawerSearchKey("", null, tag = null, isOnScreen = true, stamps = emptyList()), subject.searchKey())
    }

    @Test
    fun `clearing the field gives up what the search kept in memory`() = runTest {
        val subject = makeTestSubject()
        search("boat", subject)
        assertEquals(0, forgottenCount)

        subject.toggleSearchAction()

        assertEquals("", subject.query.value)
        assertNull(subject.searchResults.value)
        assertEquals(1, forgottenCount)
    }

    @Test
    fun `the search waits for the typing to pause, the list staying as it was, and a letter typed meanwhile takes its place`() = runTest {
        val subject = makeTestSubject()

        subject.queryAction("boa")
        advanceTimeBy(DrawerSearch.DEBOUNCE_MILLIS / 2)
        subject.queryAction("boat")
        advanceTimeBy(DrawerSearch.DEBOUNCE_MILLIS - 1)
        // Nothing is searched for, or shown, while the typing has not paused.
        assertTrue(asked.isEmpty())
        assertNull(subject.searchResults.value)
        advanceUntilIdle()

        assertEquals(DrawerSearch.DEBOUNCE_MILLIS * 3 / 2, currentTime)
        assertEquals(listOf("boat"), asked.map { it.first })
        assertEquals(listOf("Boat"), subject.foundTitles)
    }

    @Test
    fun `the search is told which project's chats are being looked at`() = runTest {
        val project = Project(name = "Garden")
        val subject = makeTestSubject(projects = listOf(project))

        search("boat", subject)
        subject.selectProjectAction(project.id)
        assertEquals(project.id, subject.searchKey().projectId)
        search("boat", subject)

        assertEquals(listOf("boat" to null, "boat" to project.id), asked)
        assertEquals(emptyList<DrawerSearchResult>(), subject.searchResults.value)
    }

    @Test
    fun `a chat that has gone since it was found, or is being deleted, is not listed`() = runTest {
        val subject = makeTestSubject(search = fixedSearch(listOf(ConversationId.new(), boat.id, garden.id)))
        subject.deleteAction(garden.id)

        search("anything", subject)

        assertEquals(listOf("Boat"), subject.foundTitles)
        undo.dropAction()
    }

    @Test
    fun `nothing is searched for while the list is out of sight, and it is searched afresh once it is seen`() = runTest {
        val subject = makeTestSubject(chats = listOf(garden, boat))
        search("boat", subject)
        isOnScreen = false
        val hidden = subject.searchKey()

        // A chat saved meanwhile neither changes what the search is run for nor is searched.
        store.rename(boat.id, "Dinghy")
        assertEquals(hidden, subject.searchKey())
        search("boat", subject)
        assertEquals(listOf("Boat"), subject.foundTitles)
        assertEquals(1, asked.size)

        isOnScreen = true
        assertNotEquals(hidden, subject.searchKey())
        search("boat", subject)
        assertEquals(emptyList<DrawerSearchResult>(), subject.searchResults.value)
    }

    @Test
    fun `words typed are searched for even if the list is thought to be out of sight`() = runTest {
        val subject = makeTestSubject()
        isOnScreen = false

        search("hull", subject)

        assertEquals(listOf("Boat"), subject.foundTitles)
    }

    @Test
    fun `the chats are searched again when one of them changes, after the same pause, and only while something is searched for`() = runTest {
        val subject = makeTestSubject(chats = listOf(garden, boat))
        val idle = subject.searchKey()
        store.rename(boat.id, "Dinghy")
        assertEquals(idle, subject.searchKey())

        search("mast", subject)
        val before = subject.searchKey()
        val searchedAt = currentTime
        assertEquals(emptyList<DrawerSearchResult>(), subject.searchResults.value)
        val rigged = checkNotNull(store.conversation(boat.id))
        store.save(rigged.copy(messages = rigged.messages + Message(role = MessageRole.ASSISTANT, text = "Step the mast first.")))

        assertNotEquals(before, subject.searchKey())
        search("mast", subject)
        assertEquals(listOf("Dinghy"), subject.foundTitles)
        // A change of the chats is waited on as a change of the words is.
        assertEquals(searchedAt + DrawerSearch.DEBOUNCE_MILLIS, currentTime)
    }

    @Test
    fun `chats changing many times over while something is searched for are read once, when they come to rest`() = runTest {
        val subject = makeTestSubject(chats = listOf(garden, boat))
        search("mast", subject)
        assertEquals(1, readingCount)

        // A reply being written saves its chat again and again, and the view asks for a search each time.
        repeat(40) { count ->
            val rigged = checkNotNull(store.conversation(boat.id))
            store.save(rigged.copy(messages = rigged.messages + Message(role = MessageRole.ASSISTANT, text = "Step the mast, $count.")))
            subject.searchAction()
            runCurrent()
            advanceTimeBy(DrawerSearch.DEBOUNCE_MILLIS / 4)
        }
        assertEquals(1, readingCount)
        advanceUntilIdle()

        assertEquals(2, readingCount)
        assertEquals(listOf("mast", "mast"), asked.map { it.first })
        assertEquals(listOf("Boat"), subject.foundTitles)
    }

    @Test
    fun `a search that fails lists nothing and upsets nothing, and the next search is made as ever`() = runTest {
        var failure: Throwable? = IllegalStateException("Plant the tomatoes.")
        val failing = DrawerSearch(results = { _, _, _ -> failure?.let { throw it } ?: listOf(ChatSearchResult(boat.id, null)) }, forget = {})
        val subject = makeTestSubject(search = failing)

        search("boat", subject)
        assertEquals(emptyList<DrawerSearchResult>(), subject.searchResults.value)
        // An error is no more let through than an exception is.
        failure = StackOverflowError()
        search("boa", subject)
        assertEquals(emptyList<DrawerSearchResult>(), subject.searchResults.value)

        failure = null
        search("boats", subject)
        assertEquals(listOf("Boat"), subject.foundTitles)
    }

    @Test
    fun `choosing a chat that was found asks for it to be opened at the message found`() = runTest {
        val subject = makeTestSubject()
        val opened = mutableListOf<Pair<ConversationId, MessageId?>>()
        subject.delegate = object : DrawerPresenterDelegate {
            override fun drawerPresenterDidSelect(id: ConversationId, messageId: MessageId?) {
                opened += id to messageId
            }
            override fun drawerPresenterDidDelete(id: ConversationId) = Unit
            override fun drawerPresenterDidRename(id: ConversationId, title: String) = Unit
            override fun drawerPresenterDidRequestNewChat(projectId: ProjectId?) = Unit
            override fun drawerPresenterDidRequestSettings() = Unit
            override fun drawerPresenterDidRequestTasks() = Unit
            override fun drawerPresenterDidRequestEditing(projectId: ProjectId) = Unit
            override fun drawerPresenterDidRequestProject(id: ConversationId) = Unit
        }
        search("frost", subject)
        val found = checkNotNull(subject.searchResults.value).first()

        subject.selectAction(found.row.conversation.id, found.match?.messageId)
        subject.selectAction(boat.id)

        assertEquals(listOf(garden.id to garden.messages[1].id, boat.id to null), opened)
        assertFalse(found.row.isInProject)
    }
}
