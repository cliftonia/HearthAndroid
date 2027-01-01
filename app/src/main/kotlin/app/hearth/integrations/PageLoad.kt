package app.hearth.integrations

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** The paper a PDF is laid out on. */
enum class PaperKind {
    A4,
    LETTER,
    ;

    companion object {
        /** The regions that print on Letter, as the Unicode region data lists them; everywhere else prints on A4. */
        private val LETTER_REGIONS = setOf("BZ", "CA", "CL", "CO", "CR", "GT", "MX", "NI", "PA", "PH", "PR", "SV", "US", "VE")

        /** The paper of a region, given by its two-letter code; A4 where the region is not known. */
        fun of(regionCode: String?): PaperKind = if (regionCode?.uppercase() in LETTER_REGIONS) LETTER else A4
    }
}

/** What a page that could not be printed fails with. It says only which step failed, never anything of the page. */
class PagePrintException(step: String) : IOException("The page could not be printed: $step")

/**
 * Waits for a web view to finish loading one page, or to fail at it. It is told how the load went by the web view's
 * client, and holds nothing of the web view, so the waiting is tested without one.
 */
internal class PageLoad {
    private val outcome = CompletableDeferred<Unit>()

    /**
     * Starts the load and returns once the page, with its pictures, is there. Giving the work up ends the wait, and
     * so does the time allowed running out, so that whatever waits on the page is never left waiting.
     */
    suspend fun finish(limitMilliseconds: Long, start: () -> Unit) {
        start()
        withTimeoutOrNull(limitMilliseconds) { outcome.await() } ?: throw PagePrintException("it did not load in time")
    }

    /** The page is there. Only the first word on how the load went counts, however often the web view reports. */
    fun finished() {
        outcome.complete(Unit)
    }

    /** The page could not be loaded, or what was drawing it stopped. */
    fun failed() {
        outcome.completeExceptionally(PagePrintException("it did not load"))
    }
}
