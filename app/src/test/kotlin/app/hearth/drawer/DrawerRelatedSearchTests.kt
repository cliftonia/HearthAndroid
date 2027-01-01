package app.hearth.drawer

import app.hearth.domain.ChatSearchMatch
import app.hearth.domain.ChatSearchResult
import app.hearth.domain.ChatSearchSnippet
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationDataProvider
import app.hearth.domain.ConversationId
import app.hearth.domain.ConversationStore
import app.hearth.domain.Message
import app.hearth.domain.MessageRole
import app.hearth.domain.ProjectDataProvider
import app.hearth.domain.ProjectId
import app.hearth.domain.ProjectStore
import app.hearth.shared.UndoPresenter
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The chats found by what they mean, as the chat list shows them: apart from those the words found, after them, and
 * never for words that are no longer the ones typed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DrawerRelatedSearchTests {
    private val trip = said("Trip", "Where should we travel in summer?")
    private val money = said("Money", "When is the tax invoice due?")
    private val garden = said("Garden", "A holiday for the tomatoes.")

    private fun said(title: String, text: String) = Conversation(title = title, messages = listOf(Message(role = MessageRole.USER, text = text)))

    /** What the search by meaning was asked: the words, the project looked at, and the chats to leave out. */
    private val asked = mutableListOf<Triple<String, ProjectId?, Set<ConversationId>>>()

    /** Held shut, it keeps the search by meaning from answering the words given. */
    private var held: Pair<String, CompletableDeferred<Unit>>? = null

    /** Whether the search by meaning fails, as it does not when the server is merely off. */
    private var fails = false

    /** The chat about the trip as the search by meaning finds it, by its first message. */
    private val tripFound = trip.messages[0].let { said ->
        ChatSearchResult(trip.id, ChatSearchMatch(said.id, MessageRole.USER, ChatSearchSnippet(said.text, emptyList())))
    }

    /**
     * The chat list over the three chats. The words find a chat by its title or its message, as plainly as can be;
     * the search by meaning finds what [related] says for the words, less the chats it is told to leave out.
     */
    private suspend fun TestScope.makeTestSubject(
        related: (String) -> List<ChatSearchResult> = { if (it == "holiday") listOf(tripFound) else emptyList() },
    ): DrawerPresenter {
        val store = ConversationStore(ConversationDataProvider(loadAll = { listOf(trip, money, garden) }, save = {}, delete = {}))
        store.load()
        val projects = ProjectStore(ProjectDataProvider(loadAll = { emptyList() }, save = {}, delete = {}))
        projects.load()
        val search = DrawerSearch(
            results = { query, chats, _ ->
                chats.filter { chat -> chat.title.contains(query, ignoreCase = true) || chat.messages.any { it.text.contains(query, ignoreCase = true) } }
                    .map { ChatSearchResult(it.id, null) }
            },
            forget = {},
            related = { query, _, projectId, excluded ->
                asked += Triple(query, projectId, excluded)
                held?.takeIf { it.first == query }?.second?.await()
                if (fails) throw IOException("the search broke")
                related(query).filter { it.conversationId !in excluded }
            },
        )
        return DrawerPresenter(this, store, projects, UndoPresenter(), search = search)
    }

    private val DrawerPresenter.foundTitles get() = searchResults.value?.map { it.row.conversation.title }
    private val DrawerPresenter.relatedTitles get() = relatedResults.value.map { it.row.conversation.title }
    private val DrawerPresenter.listing get() = DrawerSearchListing(searchResults.value.orEmpty(), relatedResults.value, isRelatedPending.value)

    @Test
    fun `the related chats are listed apart with the message's line, and are asked for without the chats the words found`() = runTest {
        val subject = makeTestSubject()

        subject.queryAction("holiday")
        advanceUntilIdle()

        assertEquals(listOf("Garden"), subject.foundTitles)
        assertEquals(listOf("Trip"), subject.relatedTitles)
        val match = subject.relatedResults.value.first().match
        assertEquals(trip.messages[0].id, match?.messageId)
        assertEquals(MessageRole.USER, match?.role)
        assertEquals("Where should we travel in summer?", match?.snippet)
        // No word of the line was typed, so none is marked.
        assertEquals(true, match?.emphasis?.isEmpty())
        assertEquals(listOf<Triple<String, ProjectId?, Set<ConversationId>>>(Triple("holiday", null, setOf(garden.id))), asked)
        assertFalse(subject.listing.isEmpty)
    }

    @Test
    fun `the chats the words found are shown at once, as they always were, and the related ones when they come`() = runTest {
        val gate = CompletableDeferred<Unit>()
        held = "holiday" to gate
        val subject = makeTestSubject()

        subject.queryAction("holiday")
        advanceUntilIdle()
        assertEquals(listOf("Garden"), subject.foundTitles)
        assertTrue(subject.relatedTitles.isEmpty())
        assertTrue(subject.isRelatedPending.value)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("Garden"), subject.foundTitles)
        assertEquals(listOf("Trip"), subject.relatedTitles)
        assertFalse(subject.isRelatedPending.value)
    }

    @Test
    fun `with the server off or the search switched off there is no related group, and what the words found is unchanged`() = runTest {
        val subject = makeTestSubject(related = { emptyList() })

        subject.queryAction("holiday")
        advanceUntilIdle()

        assertEquals(listOf("Garden"), subject.foundTitles)
        assertTrue(subject.relatedTitles.isEmpty())
        assertFalse(subject.isRelatedPending.value)
    }

    @Test
    fun `a search by meaning that fails lists nothing, and what the words found is unchanged`() = runTest {
        fails = true
        val subject = makeTestSubject()

        subject.queryAction("holiday")
        advanceUntilIdle()

        assertEquals(listOf("Garden"), subject.foundTitles)
        assertTrue(subject.relatedTitles.isEmpty())
        assertFalse(subject.isRelatedPending.value)
    }

    @Test
    fun `what was related to words since typed over is never shown`() = runTest {
        val gate = CompletableDeferred<Unit>()
        held = "holiday" to gate
        val subject = makeTestSubject()
        subject.queryAction("holiday")
        advanceUntilIdle()
        assertTrue(subject.isRelatedPending.value)

        subject.queryAction("tax")
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("Money"), subject.foundTitles)
        assertTrue(subject.relatedTitles.isEmpty())
        assertEquals(listOf("holiday", "tax"), asked.map { it.first })
    }

    @Test
    fun `the related chats go when the field is emptied, and when other words are searched for`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val subject = makeTestSubject()
        subject.queryAction("holiday")
        advanceUntilIdle()
        assertEquals(listOf("Trip"), subject.relatedTitles)

        // Gone as soon as the other words' own chats are shown, before anything related to them has come.
        held = "tax" to gate
        subject.queryAction("tax")
        advanceUntilIdle()
        assertEquals(listOf("Money"), subject.foundTitles)
        assertTrue(subject.relatedTitles.isEmpty())
        gate.complete(Unit)
        advanceUntilIdle()

        subject.queryAction("holiday")
        advanceUntilIdle()
        assertEquals(listOf("Trip"), subject.relatedTitles)
        subject.queryAction("")
        assertTrue(subject.relatedTitles.isEmpty())
        assertEquals(null, subject.searchResults.value)
    }

    @Test
    fun `it is not said that no chat was found while the related chats are awaited, and it is once none came`() = runTest {
        val gate = CompletableDeferred<Unit>()
        held = "zebra" to gate
        val subject = makeTestSubject()

        subject.queryAction("zebra")
        advanceUntilIdle()
        assertEquals(emptyList(), subject.foundTitles)
        assertTrue(subject.isRelatedPending.value)
        assertFalse(subject.listing.isEmpty)

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(subject.isRelatedPending.value)
        assertTrue(subject.listing.isEmpty)
    }

    @Test
    fun `only related chats found is not no chat found`() = runTest {
        val subject = makeTestSubject(related = { listOf(tripFound) })

        subject.queryAction("zebra")
        advanceUntilIdle()

        assertEquals(emptyList(), subject.foundTitles)
        assertEquals(listOf("Trip"), subject.relatedTitles)
        assertFalse(subject.listing.isEmpty)
    }

    @Test
    fun `the waiting ends when the words are typed over or the field is emptied`() = runTest {
        held = "holiday" to CompletableDeferred()
        val subject = makeTestSubject()
        subject.queryAction("holiday")
        advanceUntilIdle()
        assertTrue(subject.isRelatedPending.value)

        subject.queryAction("holiday tax")
        assertFalse(subject.isRelatedPending.value)
        advanceUntilIdle()
        assertFalse(subject.isRelatedPending.value)

        subject.queryAction("holiday")
        advanceUntilIdle()
        assertTrue(subject.isRelatedPending.value)
        subject.queryAction("")
        assertFalse(subject.isRelatedPending.value)
        advanceUntilIdle()
        assertTrue(subject.relatedTitles.isEmpty())
    }
}
