package app.hearth.tags

import app.hearth.domain.Conversation
import app.hearth.domain.ConversationDataProvider
import app.hearth.domain.ConversationStore
import app.hearth.domain.TagRule
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The sheet that tags a chat: what it lists, and how typing and tapping change the chat's tags. */
@OptIn(ExperimentalCoroutinesApi::class)
class TagsPresenterTests {
    private val garden = Conversation(title = "Garden", tags = listOf("to do", "Plants"))
    private val herbs = Conversation(title = "Herbs", tags = listOf("plants", "kitchen", "Archive"))
    private val boat = Conversation(title = "Boat")

    /** Whether every save fails, as on a full disk. */
    private var failsWrites = false

    /** A save waits for this before it is done, when a test holds one back. */
    private var gate: CompletableDeferred<Unit>? = null
    private var isClosed = false
    private lateinit var store: ConversationStore

    /** The sheet opened for the garden chat, over the three saved chats. */
    private suspend fun TestScope.makeTestSubject(): TagsPresenter {
        val provider = ConversationDataProvider(
            loadAll = { listOf(garden, herbs, boat) },
            save = {
                gate?.await()
                if (failsWrites) throw IOException("the disk is full")
            },
            delete = {},
        )
        store = ConversationStore(provider)
        store.load()
        val subject = TagsPresenter(this, store)
        subject.delegate = object : TagsPresenterDelegate {
            override fun tagsPresenterDidFinish() {
                isClosed = true
            }
        }
        subject.begin(garden.id)
        return subject
    }

    private val TagsPresenter.draft get() = viewModel.value.draft
    private val gardenTags get() = store.conversation(garden.id)?.tags

    private fun row(name: String, count: Int, isOn: Boolean) = TagRowViewConfiguration(name, count, isOn)

    @Test
    fun `every tag in use is listed with its chats counted, the chat's own first, each in the order of the tags in use`() = runTest {
        val subject = makeTestSubject()

        assertEquals(
            listOf(row("Plants", 2, true), row("to do", 1, true), row("Archive", 1, false), row("kitchen", 1, false)),
            subject.rows(),
        )
    }

    @Test
    fun `a comma cuts the field at once, before anything is saved, so what is typed meanwhile is kept`() = runTest {
        val subject = makeTestSubject()
        gate = CompletableDeferred()

        subject.draftAction("#Seeds")
        assertEquals("#Seeds", subject.draft)

        subject.draftAction("#Seeds,")
        // The field is already cut and nothing has been waited for: the letters typed next land in it and stay.
        assertEquals("", subject.draft)
        subject.draftAction(" dri")
        advanceUntilIdle()
        subject.draftAction(" drinks")
        gate?.complete(Unit)
        advanceUntilIdle()

        assertEquals(" drinks", subject.draft)
        assertEquals(listOf("to do", "Plants", "Seeds"), gardenTags)
    }

    @Test
    fun `Done on the keyboard empties the field at once and adds what was typed, and a pasted list adds all but what follows its last comma`() = runTest {
        val subject = makeTestSubject()

        subject.draftAction("#Seeds")
        subject.submitAction()
        assertEquals("", subject.draft)
        advanceUntilIdle()
        assertEquals(listOf("to do", "Plants", "Seeds"), gardenTags)

        // Nothing typed adds nothing.
        subject.draftAction(" # ")
        subject.submitAction()
        advanceUntilIdle()
        assertEquals(listOf("to do", "Plants", "Seeds"), gardenTags)

        subject.draftAction("KITCHEN, soil,spa")
        assertEquals("spa", subject.draft)
        advanceUntilIdle()

        assertEquals("spa", subject.draft)
        assertEquals(listOf("to do", "Plants", "Seeds", "kitchen", "soil"), gardenTags)
    }

    @Test
    fun `a tap gives the chat a tag or takes it away at once, and no row moves or goes while the sheet is open`() = runTest {
        val subject = makeTestSubject()

        listOf(2, 0, 1).forEach { index ->
            subject.toggleAction(subject.rows()[index])
            advanceUntilIdle()
        }

        assertEquals(listOf("Archive"), gardenTags)
        // The rows stand where they stood: "to do", which no chat carries now, stays, unticked, with no chats.
        assertEquals(
            listOf(row("plants", 1, false), row("to do", 0, false), row("Archive", 2, true), row("kitchen", 1, false)),
            subject.rows(),
        )

        // A row with no chats gives the tag back, and the sheet opened again lists what is then in use.
        subject.toggleAction(subject.rows()[1])
        advanceUntilIdle()
        assertEquals(row("to do", 1, true), subject.rows()[1])
        subject.toggleAction(subject.rows()[1])
        advanceUntilIdle()
        subject.begin(garden.id)
        assertEquals(listOf("Archive", "kitchen", "plants"), subject.rows().map { it.name })
    }

    @Test
    fun `a tag typed that was not listed is listed first, and one that was is ticked where it stands`() = runTest {
        val subject = makeTestSubject()

        subject.draftAction("seeds, KITCHEN,")
        advanceUntilIdle()
        subject.draftAction("soil")
        subject.submitAction()
        advanceUntilIdle()

        assertEquals(listOf("soil", "seeds", "Plants", "to do", "Archive", "kitchen"), subject.rows().map { it.name })
        assertEquals(listOf(true, true, true, true, false, true), subject.rows().map { it.isOn })
    }

    @Test
    fun `at eight tags the sheet says the chat is full, and Done closes it`() = runTest {
        val subject = makeTestSubject()
        assertFalse(subject.isFull)

        subject.draftAction("a,b,c,d,e,f,g,")
        advanceUntilIdle()

        assertTrue(subject.isFull)
        assertEquals(TagRule.MAXIMUM_COUNT, gardenTags?.size)

        subject.closeAction()
        assertTrue(isClosed)
    }

    @Test
    fun `Done, the back button and a swipe add a tag that was typed and not entered`() = runTest {
        val subject = makeTestSubject()

        subject.draftAction("seeds")
        subject.closeAction()
        // The tag is saved before the sheet goes.
        assertFalse(isClosed)
        advanceUntilIdle()

        assertTrue(isClosed)
        assertEquals("", subject.draft)
        assertEquals(listOf("to do", "Plants", "seeds"), gardenTags)
        assertEquals(0, subject.viewModel.value.refusedClosings)
    }

    @Test
    fun `the sheet stays open, with what was typed, when the tag cannot be saved`() = runTest {
        val subject = makeTestSubject()
        failsWrites = true

        subject.draftAction("seeds")
        subject.closeAction()
        advanceUntilIdle()

        assertFalse(isClosed)
        assertNotNull(subject.viewModel.value.error)
        assertEquals("seeds", subject.draft)
        // The view, which a swipe had put away, is told to come up again.
        assertEquals(1, subject.viewModel.value.refusedClosings)
        assertEquals(listOf("to do", "Plants"), gardenTags)
        assertEquals(listOf("to do", "Plants"), subject.rows().filter { it.isOn }.map { it.name }.reversed())

        subject.dismissErrorAction()
        assertNull(subject.viewModel.value.error)
    }

    @Test
    fun `a tap that cannot be saved says so and changes nothing`() = runTest {
        val subject = makeTestSubject()
        failsWrites = true

        subject.toggleAction(subject.rows()[2])
        advanceUntilIdle()

        assertNotNull(subject.viewModel.value.error)
        assertEquals(listOf("to do", "Plants"), gardenTags)
        assertFalse(isClosed)
    }

    @Test
    fun `the sheet closes once its chat has gone, and changes nothing`() = runTest {
        val subject = makeTestSubject()
        subject.chatChangedAction()
        assertFalse(subject.isChatGone)
        assertFalse(isClosed)

        store.delete(garden.id)
        assertTrue(subject.isChatGone)
        subject.draftAction("seeds")
        subject.chatChangedAction()

        assertTrue(isClosed)
        assertEquals("", subject.draft)
        assertTrue(subject.rows().none { it.isOn })
    }

    @Test
    fun `a tap or a tag typed after the chat has gone closes the sheet`() = runTest {
        val subject = makeTestSubject()
        val row = subject.rows()[2]
        store.delete(garden.id)

        subject.toggleAction(row)
        advanceUntilIdle()

        assertTrue(isClosed)
        assertEquals(listOf("Archive", "kitchen", "plants"), store.tags.map { it.name })

        isClosed = false
        subject.draftAction("seeds,")
        advanceUntilIdle()
        assertTrue(isClosed)
        assertEquals(listOf("Archive", "kitchen", "plants"), store.tags.map { it.name })
    }

    @Test
    fun `a private chat is given no tags`() = runTest {
        val subject = makeTestSubject()
        val secret = Conversation(title = "Secret", isPrivate = true)
        store.save(secret)
        subject.begin(secret.id)

        subject.draftAction("seeds,")
        advanceUntilIdle()

        assertEquals(emptyList(), store.conversation(secret.id)?.tags)
        assertTrue(subject.rows().none { it.isOn })
    }

    @Test
    fun `Done waits for a tag entered just before, and closes once it is saved`() = runTest {
        val subject = makeTestSubject()
        gate = CompletableDeferred()

        subject.draftAction("seeds,")
        subject.closeAction()
        advanceUntilIdle()
        assertFalse(isClosed)

        gate?.complete(Unit)
        advanceUntilIdle()
        assertTrue(isClosed)
        assertEquals(listOf("to do", "Plants", "seeds"), gardenTags)
    }

    @Test
    fun `Done leaves the sheet open, with what was typed, when a tag entered just before cannot be saved`() = runTest {
        val subject = makeTestSubject()
        gate = CompletableDeferred()
        failsWrites = true

        subject.draftAction("seeds,")
        subject.closeAction()
        gate?.complete(Unit)
        advanceUntilIdle()

        assertFalse(isClosed)
        assertEquals("seeds", subject.draft)
        assertNotNull(subject.viewModel.value.error)
        assertEquals(1, subject.viewModel.value.refusedClosings)
    }

    @Test
    fun `a sheet opened for another chat is not closed by the one before it, nor given its text`() = runTest {
        val subject = makeTestSubject()
        gate = CompletableDeferred()
        failsWrites = true

        subject.draftAction("seeds")
        subject.closeAction()
        advanceUntilIdle()
        // A second Done while the first still waits does nothing.
        subject.closeAction()
        assertFalse(isClosed)
        subject.begin(boat.id)
        gate?.complete(Unit)
        advanceUntilIdle()

        assertFalse(isClosed)
        assertEquals("", subject.draft)
        assertTrue(subject.rows().none { it.isOn })
    }
}
