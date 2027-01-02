package app.hearth.domain

import app.hearth.data.SearchResultDto
import java.time.LocalDate

/** Keeps, of what a search server's news engines give, only what is new and on the subject asked about. */
internal class NewsSelector(query: String, today: LocalDate) {
    private val words = words(query) - COMMON_WORDS
    private val oldest = today.minusDays(MAXIMUM_AGE_DAYS)

    /**
     * The stories that say when they were published, and were lately, and share a word with the question. A question
     * with no subject of its own, such as "latest news", takes every recent story.
     */
    fun fresh(stories: List<SearchResultDto>): List<SearchResultDto> = stories.filter { story ->
        // The day is enough: the time has no zone, and some servers leave it out.
        val published = story.publishedDate?.let { runCatching { LocalDate.parse(it.take(ISO_DAY_LENGTH)) }.getOrNull() }
        published != null && published >= oldest && (words.isEmpty() || words("${story.title} ${story.content}").any { it in words })
    }

    companion object {
        private const val MAXIMUM_AGE_DAYS = 14L
        private const val ISO_DAY_LENGTH = 10
        private const val MINIMUM_WORD_LENGTH = 3

        /** Words of a question that say it is about the news, not what about. */
        private val COMMON_WORDS = setOf(
            "news", "latest", "today", "todays", "headline", "headlines", "breaking", "recent", "current", "biggest", "this", "week",
            "the", "and", "for", "are", "what", "happening", "about", "with", "from", "update", "updates", "story", "stories", "events", "right", "now",
        )

        /** One from each list in turn, then what is left of the longer, each address once. */
        fun alternating(first: List<SearchResultDto>, second: List<SearchResultDto>): List<SearchResultDto> =
            (0 until maxOf(first.size, second.size))
                .flatMap { index -> listOfNotNull(first.getOrNull(index), second.getOrNull(index)) }
                .filter { it.url != null }
                .distinctBy { it.url }

        private fun words(text: String): Set<String> =
            text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= MINIMUM_WORD_LENGTH }.toSet()
    }
}
