package app.hearth.domain

import app.hearth.data.SearchResultDto
import java.io.IOException
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** A question about the news is answered with what is new. */
class NewsSearchTests {
    private val today = LocalDate.of(2027, 1, 2)
    private val old = story("SpaceX launches its first crew", "2024-12-19T03:07:29")
    private val new = story("SpaceX plans a moon network", "2026-12-30T02:41:32")
    private val other = story("Car prices will go up", "2026-12-30T15:16:06")
    private val page = story("SpaceX launch schedule")

    private fun story(title: String, published: String? = null) = SearchResultDto(title, "https://news.example/${title.hashCode()}", null, published)

    @Test
    fun `old stories, undated ones and those about something else are left out`() {
        assertEquals(listOf(new), NewsSelector("latest SpaceX news", today).fresh(listOf(old, new, other, page)))
    }

    @Test
    fun `a question with no subject of its own takes every recent story`() {
        assertEquals(listOf(new, other), NewsSelector("What's the latest news today?", today).fresh(listOf(old, new, other)))
    }

    @Test
    fun `news and this week's pages are taken in turn, each address once`() {
        assertEquals(listOf(new, page, other), NewsSelector.alternating(listOf(new), listOf(page, new, other)))
    }

    @Test
    fun `the news and the week's web are both asked`() = runTest {
        val found = SearchDataProvider.news("SpaceX", today) { category, range ->
            if (category == "news") listOf(old, new) else listOf(page).filter { range == "week" }
        }
        assertEquals(listOf(new, page), found)
    }

    @Test
    fun `one search that fails is done without`() = runTest {
        assertEquals(listOf(page), SearchDataProvider.news("SpaceX", today) { category, _ -> if (category == null) listOf(page) else throw IOException() })
        assertEquals(listOf(new), SearchDataProvider.news("SpaceX", today) { category, _ -> if (category != null) listOf(new) else throw IOException() })
    }

    @Test
    fun `with nothing new, the web at any time is asked, and its failure is told`() = runTest {
        val found = SearchDataProvider.news("SpaceX", today) { category, range -> listOf(page).filter { category == null && range == null } }
        assertEquals(listOf(page), found)
        assertFailsWith<IOException> { SearchDataProvider.news("SpaceX", today) { _, _ -> throw IOException() } }
    }
}
