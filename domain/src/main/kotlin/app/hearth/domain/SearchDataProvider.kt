package app.hearth.domain

import app.hearth.data.OllamaTools
import app.hearth.data.PageService
import app.hearth.data.SearchResultDto
import app.hearth.data.SearchService
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** The web as the domain sees it: a search engine to ask, and pages to read. */
class SearchDataProvider(
    /** The raw HTML of a page, for reading what a result actually says. */
    val fetchPage: suspend (String) -> String = { "" },
    /** The results for a request, given the search server's address. */
    val search: suspend (String, SearchRequest) -> List<SearchSource>,
) {
    companion object {
        /** The provider that asks a real SearXNG server and fetches real pages. */
        fun live(): SearchDataProvider = live(SearchService(), PageService())

        internal fun live(service: SearchService, pages: PageService, today: () -> LocalDate = LocalDate::now): SearchDataProvider = SearchDataProvider(
            fetchPage = { address -> pages.fetchHtml(address) },
            search = { baseUrl, request ->
                val results = when (request.kind) {
                    SearchKind.GENERAL -> service.search(baseUrl, request.query)
                    SearchKind.NEWS -> news(request.query, today()) { category, range -> service.search(baseUrl, request.query, category, range) }
                }
                results.mapNotNull { result ->
                    // Results whose link is missing or is not a web page are dropped.
                    val url = result.url?.takeIf(SearchSource::isWebLink) ?: return@mapNotNull null
                    SearchSource(title = result.title ?: url, url = url, snippet = result.content.orEmpty())
                }
            },
        )

        /**
         * The news on a subject. A search server's news engines are often out of order, and then answer with stories
         * years old, so the general web is asked as well for what is new this week, and the two are taken in turn. The
         * web at any time is asked only when neither found anything. One that fails is done without; where both do,
         * that last search says what is wrong.
         *
         * @param search Searches a category, `null` for the general web, over a range of time.
         */
        internal suspend fun news(
            query: String,
            today: LocalDate,
            search: suspend (category: String?, timeRange: String?) -> List<SearchResultDto>,
        ): List<SearchResultDto> = coroutineScope {
            val stories = async { orNone { NewsSelector(query, today).fresh(search(OllamaTools.NEWS_CATEGORY, null)) } }
            val pages = async { orNone { search(null, "week") } }
            NewsSelector.alternating(stories.await(), pages.await()).ifEmpty { search(null, null) }
        }

        private suspend fun orNone(search: suspend () -> List<SearchResultDto>): List<SearchResultDto> = try {
            search()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }
}
