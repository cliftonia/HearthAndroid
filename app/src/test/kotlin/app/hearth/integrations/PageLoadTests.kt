package app.hearth.integrations

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The paper a chat's PDF is printed on, and the wait for its page to load. */
@OptIn(ExperimentalCoroutinesApi::class)
class PageLoadTests {
    @Test
    fun `a region prints on its own paper`() {
        listOf("US" to PaperKind.LETTER, "ca" to PaperKind.LETTER, "DE" to PaperKind.A4, "NZ" to PaperKind.A4, "" to PaperKind.A4, null to PaperKind.A4)
            .forEach { (region, paper) -> assertEquals(paper, PaperKind.of(region), region) }
    }

    @Test
    fun `a page that never loads is given up when its time is out, and not before`() = runTest {
        var startCount = 0

        assertFailsWith<PagePrintException> { PageLoad().finish(WebPagePdf.LOAD_LIMIT_MILLISECONDS) { startCount += 1 } }

        assertEquals(1, startCount)
        assertEquals(30_000, currentTime)
    }

    @Test
    fun `a page that loads ends the wait, and what the web view says afterwards changes nothing`() = runTest {
        val load = PageLoad()

        val waiting = async { load.finish(limitMilliseconds = 20) {} }
        runCurrent()
        load.finished()
        load.failed()
        load.finished()

        waiting.await()
    }

    @Test
    fun `a page that fails to load, or whose web view stops, ends the wait as a failure`() = runTest {
        val load = PageLoad()

        assertFailsWith<PagePrintException> { load.finish(limitMilliseconds = 20) { load.failed() } }
    }
}
