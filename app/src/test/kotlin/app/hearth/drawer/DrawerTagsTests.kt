package app.hearth.drawer

import app.hearth.domain.ChatSearchIndex
import app.hearth.domain.ChatSearchInteractor
import app.hearth.domain.ChatSearchScope
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationDataProvider
import app.hearth.domain.ConversationStore
import app.hearth.domain.Message
import app.hearth.domain.MessageRole
import app.hearth.domain.Project
import app.hearth.domain.ProjectDataProvider
import app.hearth.domain.ProjectStore
import app.hearth.domain.TagCount
import app.hearth.domain.addTags
import app.hearth.domain.removeTag
import app.hearth.shared.UndoPresenter
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The tags in the chat list: which are listed and with what counts, narrowing the list to one tag's chats, the tag
 * letting go once no chat carries it, and searching by a tag and within one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DrawerTagsTests {
    private val garden = said("Garden", "Plant the tomatoes?", "Plants", "to do")
    private val herbs = said("Herbs", "Basil likes sun.", "plants", "kitchen", "later")
    private val boat = said("Boat", "Paint the hull before the tomatoes ripen.")
    private val secret = said("Surprise", "Tomatoes for her birthday.").copy(isPrivate = true)
    private val work = Project(name = "Work")

    private fun said(title: String, text: String, vararg tags: String) =
        Conversation(title = title, messages = listOf(Message(role = MessageRole.USER, text = text)), tags = tags.toList())

    private lateinit var store: ConversationStore

    /** What each search was given: how many chats, and where to look. */
    private val asked = mutableListOf<Pair<Int, ChatSearchScope>>()

    /** The chat list over the four saved chats, with the real search on the test's own clock. */
    private suspend fun TestScope.makeTestSubject(): DrawerPresenter {
        store = ConversationStore(ConversationDataProvider(loadAll = { listOf(garden, herbs, boat, secret) }, save = {}, delete = {}))
        store.load()
        val projects = ProjectStore(ProjectDataProvider(loadAll = { listOf(work) }, save = {}, delete = {}))
        projects.load()
        val interactor = ChatSearchInteractor(StandardTestDispatcher(testScheduler)) { chats, isCancelled -> ChatSearchIndex(chats, isCancelled = isCancelled) }
        val search = DrawerSearch(
            results = { query, conversations, scope ->
                asked += conversations.size to scope
                interactor.results(query, conversations, scope)
            },
            forget = interactor::forget,
        )
        return DrawerPresenter(this, store, projects, UndoPresenter(), search = search)
    }

    private fun TestScope.search(query: String, subject: DrawerPresenter) {
        if (subject.query.value == query) subject.searchAction() else subject.queryAction(query)
        advanceUntilIdle()
    }

    /** The titles of the chats the list is made from. */
    private val DrawerPresenter.titles get() = DrawerTags.chats(conversations.value, resolvedTag()).map { it.title }.sorted()
    private val DrawerPresenter.foundTitles get() = searchResults.value?.map { it.row.conversation.title }?.sorted()

    @Test
    fun `the tags in use are listed in order with their chats counted, and only those that match while searching`() = runTest {
        val subject = makeTestSubject()
        assertEquals(listOf(TagCount("kitchen", 1), TagCount("later", 1), TagCount("Plants", 2), TagCount("to do", 1)), subject.listedTags())

        subject.queryAction("LA")
        assertEquals(listOf("later", "Plants"), subject.listedTags().map { it.name })
        subject.queryAction("zebra")
        assertEquals(emptyList(), subject.listedTags())
        subject.queryAction("")
    }

    @Test
    fun `choosing a tag lists its chats alone, and choosing it again or letting it go lists every chat`() = runTest {
        val subject = makeTestSubject()

        subject.selectTagAction("Plants")
        assertEquals("Plants", subject.resolvedTag())
        assertEquals(listOf("Garden", "Herbs"), subject.titles)

        subject.selectTagAction("plants")
        assertNull(subject.resolvedTag())
        assertEquals(4, subject.titles.size)

        subject.selectTagAction("kitchen")
        assertEquals(listOf("Herbs"), subject.titles)
        subject.clearTagAction()
        assertEquals(4, subject.titles.size)
    }

    @Test
    fun `once the last chat with the tag loses it the list shows every chat again, and the tag stays let go`() = runTest {
        val subject = makeTestSubject()
        subject.selectTagAction("kitchen")

        store.removeTag("kitchen", herbs.id)
        assertNull(subject.resolvedTag())
        assertEquals(4, subject.titles.size)

        // The view tells the list that the tag has gone; given to a chat again later, it no longer narrows the list.
        subject.tagsChangedAction()
        store.addTags("kitchen", boat.id)
        assertNull(subject.resolvedTag())
        assertEquals(4, subject.titles.size)
    }

    @Test
    fun `a chat whose deletion can still be undone is not counted`() = runTest {
        val subject = makeTestSubject()

        subject.deleteAction(herbs.id)
        runCurrent()

        assertNotNull(subject.heldDelete.value)
        assertEquals(listOf(TagCount("Plants", 1), TagCount("to do", 1)), subject.tagsInUse())
        advanceUntilIdle()
    }

    @Test
    fun `looking at a project lets the tag go and lists no tags, and erasing everything lets it go too`() = runTest {
        val subject = makeTestSubject()
        subject.selectTagAction("Plants")

        subject.selectProjectAction(work.id)
        assertNull(subject.selectedTag.value)
        assertEquals(emptyList(), subject.listedTags())

        subject.allChatsAction()
        subject.selectTagAction("Plants")
        subject.resetAction()
        assertNull(subject.resolvedTag())
    }

    @Test
    fun `a chat found by a tag says which, and one found in a message too shows the message`() = runTest {
        val subject = makeTestSubject()

        search("kit", subject)
        val byTag = assertNotNull(subject.searchResults.value).single()
        assertEquals("Herbs", byTag.row.conversation.title)
        assertNull(byTag.match)
        assertEquals("kitchen", byTag.tag)

        store.addTags("tomatoes", boat.id)
        search("tomatoes", subject)
        val byBoth = assertNotNull(subject.searchResults.value?.first { it.row.conversation.title == "Boat" })
        assertEquals(boat.messages[0].id, byBoth.match?.messageId)
        assertNull(byBoth.tag)
    }

    @Test
    fun `while a tag's chats are listed only they are searched, the search being given every chat and told the tag`() = runTest {
        val subject = makeTestSubject()
        search("tomatoes", subject)
        assertEquals(listOf("Boat", "Garden", "Surprise"), subject.foundTitles)

        subject.selectTagAction("Plants")
        search("tomatoes", subject)

        assertEquals(listOf("Garden"), subject.foundTitles)
        assertEquals("Plants", subject.searchKey().tag)
        assertEquals(listOf(4 to ChatSearchScope.of(null, null), 4 to ChatSearchScope.of(null, "Plants")), asked)
    }

    @Test
    fun `a row is read out with the first two of its chat's tags`() {
        assertEquals(listOf("plants", "kitchen"), DrawerTags.spoken(herbs))
        assertEquals(emptyList(), DrawerTags.spoken(boat))
    }
}
