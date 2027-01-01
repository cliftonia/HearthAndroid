package app.hearth.domain

import app.hearth.domain.MeaningHarness.Companion.file
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Reading the projects' reference files into the index of passages, and finding passages by their meaning. */
@OptIn(ExperimentalCoroutinesApi::class)
class DocumentPassageReadingTests {
    private val harness = MeaningHarness()
    private val target = MeaningHarness.TARGET
    private var clock = MeaningHarness.MOMENT
    private val texts = mutableMapOf<String, String>()

    private val travel = file("travel.txt", "A summer holiday by the sea.", "How to travel light.", "Nothing of note.")
    private val money = file("money.txt", "The tax invoice is due.", "A budget for the year.")
    private val finished = MeaningSearchInteractor.PassEndKind.FINISHED

    private fun TestScope.makeTestSubject() = MeaningSearchInteractor(harness.provider, StandardTestDispatcher(testScheduler), now = { clock })

    /** What a project keeps of a file, whose text is kept for the reading to ask for. */
    private fun record(file: AttachedDocument): ProjectDocument {
        texts[file.id] = file.text
        return ProjectDocument.describing(file)
    }

    private fun hooks(
        isPaused: () -> Boolean = { false },
        isWanted: (String) -> Boolean = { true },
        onProgress: suspend (String, MeaningIndexProgress) -> Unit = { _, _ -> },
    ) = DocumentHooks(isPaused, { texts[it] }, isWanted, onProgress)

    /** A file of the given number of passages, each a line about nothing in particular. */
    private fun long(count: Int, name: String = "long.txt") = file(name, *Array(count) { "Line $it." })

    private fun kept(file: AttachedDocument): PassageIndex.File? = with(MeaningHarness) { harness.savedPassages?.file(file) }

    // Reading

    @Test
    fun `a file is read sixteen passages to a request, each on one line, and told how far`() = runTest {
        val subject = makeTestSubject()
        val file = long(20)
        val told = mutableListOf<MeaningIndexProgress>()

        assertEquals(finished, subject.updateDocuments(listOf(record(file)), target, hooks(onProgress = { _, progress -> told += progress })))

        assertEquals(listOf(16, 4), harness.asked.map { it.size })
        assertTrue(harness.texts.all { "\n" !in it && it.startsWith("Line ") })
        assertEquals(listOf(MeaningIndexProgress(16, 20), MeaningIndexProgress(20, 20)), told)
        assertEquals(20, kept(file)?.passageCount)
        assertEquals(20 * 3, kept(file)?.length)
        assertEquals(MeaningIndex.fingerprint(file.text), kept(file)?.fingerprint)
    }

    @Test
    fun `a passage is told to be a document where the model wants telling, and a blank one is sent as a dash`() = runTest {
        val subject = makeTestSubject()
        val nomic = MeaningSearchInteractor.Target(target.baseUrl, "nomic-embed-text")
        val file = AttachedDocument(name = "gaps.txt", text = "Words.\n" + "x".repeat(1190) + "\n".repeat(1300) + "End.")

        subject.updateDocuments(listOf(record(file)), nomic, hooks())

        assertTrue(harness.texts.all { it.startsWith("search_document: ") })
        assertTrue("search_document: -" in harness.texts)
        assertEquals(PassageFinder().passages(file.text).size, harness.texts.size)
    }

    @Test
    fun `a file already read is not read again, and one whose text changed is read from the start`() = runTest {
        val subject = makeTestSubject()
        subject.updateDocuments(listOf(record(travel), record(money)), target, hooks())
        assertEquals(5, harness.texts.size)

        subject.updateDocuments(listOf(record(travel), record(money)), target, hooks())
        assertEquals(5, harness.texts.size)

        val changed = travel.copy(text = travel.text + "\nAnd one more line about a holiday.")
        subject.updateDocuments(listOf(record(changed), record(money)), target, hooks())
        assertEquals(5 + 3, harness.texts.size)
        assertEquals(MeaningIndex.fingerprint(changed.text), kept(changed)?.fingerprint)
    }

    @Test
    fun `a reading the server broke off is taken up where it stopped, by another launch too`() = runTest {
        val file = long(40)
        val first = makeTestSubject()
        val end = first.updateDocuments(listOf(record(file)), target, hooks(onProgress = { _, progress -> harness.isOff = progress.read == 16 }))
        assertEquals(MeaningSearchInteractor.PassEndKind.STOPPED, end)
        assertEquals(16 * 3, kept(file)?.length)
        assertEquals(40, kept(file)?.passageCount)

        harness.isOff = false
        assertEquals(finished, makeTestSubject().updateDocuments(listOf(record(file)), target, hooks()))
        assertEquals(listOf(16, 16, 8), harness.asked.map { it.size })
        assertEquals("Line 16. " + "filler ".repeat(120).trim(), harness.asked[1].first())
        assertEquals(40 * 3, kept(file)?.length)
    }

    @Test
    fun `a file the server refuses is passed over until it changes, and three in a row end the reading`() = runTest {
        val subject = makeTestSubject()
        harness.refusedText = "Line 0. " + "filler ".repeat(120).trim()
        val refused = (1..4).map { long(1, "refused-$it.txt") }
        val files = listOf(record(travel)) + refused.take(1).map(::record) + listOf(record(money)) + refused.drop(1).map(::record)

        assertEquals(MeaningSearchInteractor.PassEndKind.STOPPED, subject.updateDocuments(files, target, hooks()))
        // The one refused between two that were read did not end it; the three after them did, the last never asked about.
        assertEquals(6, harness.attemptCount.get())
        assertNotNull(kept(money))
        assertNull(kept(refused[0]))

        subject.updateDocuments(files.take(3), target, hooks())
        assertEquals(6, harness.attemptCount.get())
    }

    @Test
    fun `nothing is sent while the reading is to wait, and what was read by then is kept`() = runTest {
        val subject = makeTestSubject()
        val file = long(20)
        var isPaused = true
        assertEquals(MeaningSearchInteractor.PassEndKind.PAUSED, subject.updateDocuments(listOf(record(file)), target, hooks(isPaused = { isPaused })))
        assertTrue(harness.texts.isEmpty())

        isPaused = false
        val end = subject.updateDocuments(listOf(record(file)), target, hooks(isPaused = { isPaused }, onProgress = { _, _ -> isPaused = true }))
        assertEquals(MeaningSearchInteractor.PassEndKind.PAUSED, end)
        assertEquals(16 * 3, kept(file)?.length)
    }

    @Test
    fun `of a file removed while the server was asked nothing is kept, and no more of it is sent`() = runTest {
        val subject = makeTestSubject()
        val file = long(40)
        var isWanted = true

        val hooks = hooks(isWanted = { it != file.id || isWanted.also { isWanted = false } })
        val end = subject.updateDocuments(listOf(record(file), record(money)), target, hooks)

        assertEquals(finished, end)
        // One request answered and kept; the second answered after the file had gone.
        assertEquals(listOf(16, 16, 2), harness.asked.map { it.size })
        assertNull(kept(file))
        assertNotNull(kept(money))
    }

    @Test
    fun `a file no longer listed is let go of, and so is one forgotten by name`() = runTest {
        val subject = makeTestSubject()
        subject.updateDocuments(listOf(record(travel), record(money)), target, hooks())

        subject.forgetDocuments(listOf(travel.id.uppercase(), "not-an-identifier"))
        assertNull(kept(travel))
        assertNotNull(kept(money))

        subject.updateDocuments(emptyList(), target, hooks())
        assertEquals(emptySet(), harness.savedPassages?.files?.keys)
    }

    @Test
    fun `the file is written as a long reading goes, a minute after it was last, and when the reading ends`() = runTest {
        val subject = makeTestSubject()
        val file = long(64)
        val saves = mutableListOf<Int>()

        subject.updateDocuments(
            listOf(record(file)),
            target,
            hooks(onProgress = { _, progress ->
                saves += harness.passageSaveCount.get()
                // A minute goes by during the third request.
                if (progress.read == 32) clock += MeaningSearchInteractor.SAVE_INTERVAL_MILLIS
            }),
        )

        assertEquals(listOf(0, 0, 1, 1), saves)
        assertEquals(2, harness.passageSaveCount.get())
        assertEquals(64 * 3, kept(file)?.length)
    }

    @Test
    fun `what was read and not yet written is written when asked, and clearing removes both files`() = runTest {
        val subject = makeTestSubject()
        val file = long(40)
        subject.updateDocuments(listOf(record(file)), target, hooks(isPaused = { harness.asked.size == 1 }))
        harness.passagesFile = null

        subject.saveUnsaved()
        assertNull(harness.passagesFile)

        subject.update(listOf(MeaningHarness.chat("Trip", listOf("A holiday."))), target)
        subject.updateDocuments(listOf(record(file)), target, hooks())
        assertNotNull(harness.file)
        assertNotNull(harness.passagesFile)
        subject.clear()
        assertNull(harness.file)
        assertNull(harness.passagesFile)
    }

    @Test
    fun `passages made with another model are not kept for this one`() = runTest {
        val subject = makeTestSubject()
        subject.updateDocuments(listOf(record(money)), target, hooks())

        val other = target.copy(model = "another-embedder")
        subject.updateDocuments(listOf(record(money)), other, hooks())

        assertEquals(listOf(target.model, other.model), harness.models)
        assertEquals("another-embedder", harness.savedPassages?.model)
    }

    // Finding

    private suspend fun MeaningSearchInteractor.nearest(question: String, files: List<AttachedDocument>) =
        nearestPassages(question, files.map(::record), target) { texts[it] }

    @Test
    fun `the passages nearest in meaning are found, nearest first, with their places`() = runTest {
        val subject = makeTestSubject()
        subject.updateDocuments(listOf(record(travel), record(money)), target, hooks())

        val found = assertNotNull(subject.nearest("Where shall we travel\n this summer for a holiday?", listOf(travel, money)))

        assertEquals(listOf("travel.txt" to 1, "travel.txt" to 2), found.map { it.name to it.ordinal })
        assertTrue(found[0].text.startsWith("A summer holiday by the sea."))
        assertEquals("Where shall we travel this summer for a holiday?", harness.texts.last())
        // The question was sent and kept nowhere: the file holds vectors alone.
        assertEquals(5 * 3, harness.savedPassages?.files?.values?.sumOf { it.length })
    }

    @Test
    fun `nothing is told while a file is not wholly read, the server is off, or the question says nothing`() = runTest {
        val subject = makeTestSubject()
        subject.updateDocuments(listOf(record(travel)), target, hooks())

        assertNull(subject.nearest("A holiday in summer", listOf(travel, money)))
        assertNull(subject.nearest("?", listOf(travel)))
        val asked = harness.attemptCount.get()
        harness.isOff = true
        assertNull(subject.nearest("A holiday in summer", listOf(travel)))
        assertEquals(asked + 1, harness.attemptCount.get())
        // A file changed since it was read is not whole as it stands.
        harness.isOff = false
        assertNull(subject.nearest("A holiday in summer", listOf(travel.copy(text = travel.text + " More."))))
    }

    @Test
    fun `a question that takes the server more than eight seconds is given up`() = runTest {
        var isSlow = false
        val slow = MeaningSearchDataProvider(
            embed = { _, _, texts ->
                if (isSlow) delay(8_001)
                texts.map { MeaningHarness.vector(it, 3) }
            },
        )
        val subject = MeaningSearchInteractor(slow, StandardTestDispatcher(testScheduler))
        subject.updateDocuments(listOf(record(travel)), target, hooks())
        assertNotNull(subject.nearest("A holiday in summer", listOf(travel)))

        isSlow = true
        assertNull(subject.nearest("A holiday in summer", listOf(travel)))
    }
}
