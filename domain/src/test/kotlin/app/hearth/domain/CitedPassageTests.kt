package app.hearth.domain

import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** What a cited passage's sheet is given: the passage, or why only its beginning can be shown. */
class CitedPassageTests {
    // Lines of emoji, each two UTF-16 units to a character: text that this app and the iPhone app cut at different places.
    private val book = AttachedDocument(name = "book.txt", text = (1..400).joinToString("\n") { "Line $it 🙂🙂🙂🙂🙂🙂🙂🙂🙂🙂" })

    private suspend fun store(): Pair<ProjectStore, Project> {
        val store = ProjectStore(ProjectDataProvider(loadAll = { emptyList() }, save = {}, delete = {}))
        return store to store.save(Project(name = "Library", documents = listOf(ProjectDocument.describing(book))), listOf(book))
    }

    @Test
    fun `a passage found at its place is shown whole`() = runTest {
        val (store, _) = store()
        val passages = DocumentPassage.all(book)
        assertTrue(passages.size > 2)
        val cited = DocumentSource.citing(4, passages[1])

        assertEquals(CitedPassage.Whole(passages[1].text.trim()), store.citedPassage(cited, EmptyCoroutineContext))
    }

    @Test
    fun `a passage numbered by a device that cuts the text elsewhere is not found, and the file is not said to be gone`() = runTest {
        val (store, _) = store()
        val passages = DocumentPassage.all(book)
        // As the other device kept it: the same words, under the number its own cutting gave them.
        val cited = DocumentSource.citing(4, passages[1]).copy(ordinal = passages[1].ordinal + 1)

        assertEquals(CitedPassage.Elsewhere, store.citedPassage(cited, EmptyCoroutineContext))
        // What the sheet then shows is what was kept with the reply.
        assertTrue(cited.excerpt.isNotEmpty() && passages[1].text.collapsingWhitespace.startsWith(cited.excerpt))
    }

    @Test
    fun `a passage of a file taken out of its project is one whose file has gone`() = runTest {
        val (store, project) = store()
        val cited = DocumentSource.citing(4, DocumentPassage.all(book)[1])
        store.save(project.copy(documents = emptyList()))

        assertEquals(CitedPassage.FileGone, store.citedPassage(cited, EmptyCoroutineContext))
    }
}
