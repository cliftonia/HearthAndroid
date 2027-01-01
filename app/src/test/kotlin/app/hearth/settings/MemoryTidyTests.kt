package app.hearth.settings

import app.hearth.domain.ChatDataProvider
import app.hearth.domain.ChatInteractor
import app.hearth.domain.ChatModel
import app.hearth.domain.MemoryDataProvider
import app.hearth.domain.MemoryRequest
import app.hearth.domain.MemoryStore
import app.hearth.domain.ModelId
import app.hearth.domain.ModelStore
import app.hearth.domain.SearchDataProvider
import app.hearth.domain.ServerSettings
import app.hearth.domain.SettingsDataProvider
import app.hearth.domain.SettingsStore
import app.hearth.domain.SyncLocalChange
import app.hearth.domain.tidyPlan
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import app.hearth.shared.Outcome
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Tidying the memories from the settings: the model proposes, the user approves, and only then does anything change. */
@OptIn(ExperimentalCoroutinesApi::class)
class MemoryTidyTests {
    /** Eight memories, two of which say the same thing and one of which a later one contradicts. */
    private val notes = listOf(
        "Likes tea.", "Lives in Perth.", "Has a dog.", "Likes green tea.", "Works from home.", "Lives in Hobart now.", "Cycles to the shops.",
        "How to write emails: short, no greeting.",
    )

    /** The same list tidied: the two about tea merged, and Perth dropped for Hobart. */
    private val tidied = "- Likes tea, green above all.\n- Has a dog.\n- Works from home.\n- Lives in Hobart now.\n" +
        "- Cycles to the shops.\n- How to write emails: short, no greeting."

    /**
     * The tidying of the memory page with the given memories saved, over a model that answers a side request with
     * [answer], or cannot be reached when there is none.
     *
     * @param unwritable A note that cannot be written: saving a list that holds it fails, as a full disk would.
     */
    private inner class Fixture(scope: TestScope, var answer: suspend () -> String? = { tidied }, unwritable: String? = null) {
        var isShowing = true
        var models = listOf(ChatModel(ModelId("m")))
        val settingsStore = SettingsStore(ServerSettings(ollamaAddress = "chat.example"), SettingsDataProvider(load = { null }, save = {}, clear = {}))
        val modelStore = ModelStore { models }
        val memoryStore = MemoryStore(
            MemoryDataProvider(load = { emptyList() }, save = { memories -> if (memories.any { it.text == unwritable }) throw IOException("disk full") }),
        ).also { runBlocking { it.load() } }
        private val chat = ChatInteractor(
            ChatDataProvider(
                fetchModels = { emptyList() },
                streamChat = { _, _ -> emptyFlow() },
                complete = { _, _ -> answer() ?: throw IOException("The server went away") },
            ),
            SearchDataProvider(search = { _, _ -> emptyList() }),
        )
        val subject = MemoryTidier(scope, memoryStore, settingsStore, modelStore, chat::tidyPlan) { isShowing }

        val texts get() = memoryStore.memories.value.map { it.text }

        suspend fun prepare(saved: List<String> = notes) {
            saved.forEach { memoryStore.apply(MemoryRequest.Save(it), isFromUser = false) }
            modelStore.refresh(settingsStore.settings.value)
        }

        fun isOffered() = MemoryTidier.isOffered(settingsStore.settings.value, memoryStore.memories.value.size, subject.status.value)
    }

    @Test
    fun `a proposal is shown for approval and changes nothing by itself`() = runTest {
        val fixture = Fixture(this).apply { prepare() }

        fixture.subject.tidyAction()
        assertEquals(Outcome.Checking, fixture.subject.status.value)
        advanceUntilIdle()

        val plan = fixture.subject.plan.value
        assertEquals(listOf("Likes tea.", "Lives in Perth.", "Likes green tea."), plan?.removed?.map { it.text })
        assertEquals(listOf("Likes tea, green above all."), plan?.added)
        assertEquals(5, plan?.unchangedCount)
        assertEquals(Outcome.Idle, fixture.subject.status.value)
        assertEquals(notes, fixture.texts)
    }

    @Test
    fun `Apply forgets what was marked removed, adds what is new, and tells sync of each`() = runTest {
        val fixture = Fixture(this).apply { prepare() }
        val changes = mutableListOf<SyncLocalChange>()
        fixture.memoryStore.onLocalChange = { changes += it }
        fixture.subject.tidyAction()
        advanceUntilIdle()

        fixture.subject.applyAction()
        advanceUntilIdle()

        assertEquals(
            listOf(
                "Has a dog.", "Works from home.", "Lives in Hobart now.", "Cycles to the shops.", "How to write emails: short, no greeting.",
                "Likes tea, green above all.",
            ),
            fixture.texts,
        )
        assertEquals(4, changes.size)
        assertNull(fixture.subject.plan.value)
        assertEquals(Outcome.Succeeded(MemoryTidyEndKind.DONE), fixture.subject.status.value)
        // With fewer than eight left the button keeps its place while it says how tidying went.
        assertTrue(!fixture.subject.canTidy && fixture.isOffered())
    }

    @Test
    fun `a new note that cannot be written leaves every memory as it was`() = runTest {
        val fixture = Fixture(this, unwritable = "Likes tea, green above all.").apply { prepare() }
        fixture.subject.tidyAction()
        advanceUntilIdle()

        fixture.subject.applyAction()
        advanceUntilIdle()

        assertEquals(notes, fixture.texts)
        assertEquals(Outcome.Failed(ErrorViewConfiguration(ErrorKind.MEMORY_TIDY_NOT_SAVED)), fixture.subject.status.value)
    }

    @Test
    fun `Cancel changes nothing`() = runTest {
        val fixture = Fixture(this).apply { prepare() }
        fixture.subject.tidyAction()
        advanceUntilIdle()

        fixture.subject.cancelAction()
        fixture.subject.applyAction()
        advanceUntilIdle()

        assertEquals(notes, fixture.texts)
        assertNull(fixture.subject.plan.value)
    }

    @Test
    fun `an empty answer, the same list and a longer one are refused as nothing to tidy`() = runTest {
        listOf("", notes.reversed().joinToString("\n"), (notes + "Owns a boat.").joinToString("\n")).forEach { answer ->
            val fixture = Fixture(this, answer = { answer }).apply { prepare() }

            fixture.subject.tidyAction()
            advanceUntilIdle()

            assertEquals(Outcome.Succeeded(MemoryTidyEndKind.NOTHING_TO_TIDY), fixture.subject.status.value)
            assertNull(fixture.subject.plan.value)
            assertEquals(notes, fixture.texts)
        }
    }

    @Test
    fun `a server that cannot be reached is said beneath the button, and nothing is shown for approval`() = runTest {
        val fixture = Fixture(this, answer = { null }).apply { prepare() }

        fixture.subject.tidyAction()
        advanceUntilIdle()

        assertEquals(ErrorKind.UNREACHABLE, (fixture.subject.status.value as? Outcome.Failed)?.reason?.kind)
        assertNull(fixture.subject.plan.value)
        assertEquals(notes, fixture.texts)
    }

    @Test
    fun `tidying is not offered for fewer than eight memories, nor while memory is off`() = runTest {
        val few = Fixture(this).apply { prepare(notes.take(7)) }
        val off = Fixture(this).apply { prepare() }
        off.settingsStore.update(off.settingsStore.settings.value.copy(isMemoryEnabled = false))

        few.subject.tidyAction()
        off.subject.tidyAction()
        advanceUntilIdle()

        assertTrue(!few.subject.canTidy && !few.isOffered())
        assertTrue(!off.subject.canTidy && !off.isOffered())
        assertTrue(few.subject.status.value == Outcome.Idle && off.subject.status.value == Outcome.Idle)
    }

    @Test
    fun `with no model to ask, that is said and nothing is asked`() = runTest {
        val fixture = Fixture(this)
        fixture.models = emptyList()
        fixture.prepare()

        fixture.subject.tidyAction()

        assertEquals(ErrorKind.NO_MODEL, (fixture.subject.status.value as? Outcome.Failed)?.reason?.kind)
    }

    @Test
    fun `a proposal that arrives after the memory page was left is dropped, and one request is made at a time`() = runTest {
        val held = CompletableDeferred<Unit>()
        var askedCount = 0
        val fixture = Fixture(this)
        fixture.answer = {
            askedCount += 1
            held.await()
            tidied
        }
        fixture.prepare()

        fixture.subject.tidyAction()
        runCurrent()
        fixture.subject.tidyAction()
        fixture.isShowing = false
        // Opening the page again while the model is asked leaves the request to finish.
        fixture.subject.reset()
        assertEquals(Outcome.Checking, fixture.subject.status.value)
        held.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, askedCount)
        assertNull(fixture.subject.plan.value)
        assertEquals(Outcome.Idle, fixture.subject.status.value)
        assertFalse(fixture.subject.status.value is Outcome.Failed)
    }
}
