package app.hearth.tour

import app.hearth.R
import app.hearth.integrations.TourPreference
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

/** When the welcome tour is shown, how it is stepped through and left, and what its pages hold. */
class TourPresenterTests {
    /** A device as the app opens on it, with a record of what the tour told the coordinator. */
    private class Fixture : TourPresenterDelegate {
        var hasSeenTour = false
        var isSuppressed = false
        var hasConversations = false

        /** Whether the app is unlocked with nothing over the chat. */
        var isChatClear = true
        var savedCount = 0
        var presentationCount = 0
        var finishCount = 0

        val subject = TourPresenter(
            TourPresenter.Dependencies(
                preference = TourPreference(hasSeenTour = { hasSeenTour }, markSeen = { savedCount += 1 }),
                isSuppressed = { isSuppressed },
                hasConversations = { hasConversations },
                isChatClear = { isChatClear },
            ),
        ).also { it.delegate = this }

        val pageIndex get() = subject.viewModel.value.pageIndex

        fun storesLoaded() = subject.storesLoadedAction(hasSeenTour)

        override fun tourPresenterDidRequestPresentation() {
            presentationCount += 1
        }

        override fun tourPresenterDidFinish() {
            finishCount += 1
        }
    }

    @Test
    fun `a new install is shown the tour once the chats are read, and it is not yet noted as seen`() {
        val fixture = Fixture()

        fixture.storesLoaded()
        fixture.storesLoaded()
        fixture.subject.presentIfOwedAction()

        assertEquals(1, fixture.presentationCount)
        assertEquals(0, fixture.savedCount)
    }

    @Test
    fun `with chats already saved nothing is shown, and the tour is noted as seen`() {
        val fixture = Fixture()
        fixture.hasConversations = true

        fixture.storesLoaded()

        assertEquals(0, fixture.presentationCount)
        assertEquals(1, fixture.savedCount)
    }

    @Test
    fun `a tour already seen stays away, with chats or without`() {
        listOf(true, false).forEach { hasConversations ->
            val fixture = Fixture()
            fixture.hasSeenTour = true
            fixture.hasConversations = hasConversations

            fixture.storesLoaded()
            fixture.subject.presentIfOwedAction()

            assertEquals(0, fixture.presentationCount)
            assertEquals(0, fixture.savedCount)
        }
    }

    @Test
    fun `under the sample data nothing is shown and nothing is noted`() {
        val fixture = Fixture()
        fixture.isSuppressed = true

        fixture.storesLoaded()

        assertEquals(0, fixture.presentationCount)
        assertEquals(0, fixture.savedCount)
    }

    @Test
    fun `while the app is locked or something is over the chat the tour waits, and shows once the way is clear`() {
        val fixture = Fixture()
        fixture.isChatClear = false

        fixture.storesLoaded()
        assertEquals(0, fixture.presentationCount)

        fixture.isChatClear = true
        fixture.subject.presentIfOwedAction()
        fixture.subject.presentIfOwedAction()
        assertEquals(1, fixture.presentationCount)
    }

    @Test
    fun `Continue steps to the last page and then finishes, Back steps the other way, and finishing notes the tour as seen`() {
        val fixture = Fixture()
        val subject = fixture.subject
        val lastIndex = subject.viewModel.value.pages.lastIndex

        subject.backAction()
        assertEquals(0, fixture.pageIndex)
        subject.continueAction()
        subject.continueAction()
        subject.backAction()
        assertEquals(1, fixture.pageIndex)
        assertEquals(0, fixture.finishCount)

        repeat(lastIndex - 1) { subject.continueAction() }
        assertTrue(subject.viewModel.value.isLastPage)
        assertEquals(0, fixture.savedCount)

        subject.continueAction()
        assertEquals(lastIndex, fixture.pageIndex)
        assertEquals(1, fixture.finishCount)
        assertEquals(1, fixture.savedCount)
    }

    @Test
    fun `Skip and the back button close the tour and note it as seen`() {
        val fixture = Fixture()

        fixture.subject.finishAction()

        assertEquals(1, fixture.finishCount)
        assertEquals(1, fixture.savedCount)
    }

    @Test
    fun `a swipe lands on its page, and one that names no page is ignored`() {
        val fixture = Fixture()

        fixture.subject.pageShownAction(3)
        fixture.subject.pageShownAction(99)

        assertEquals(3, fixture.pageIndex)
        assertFalse(fixture.subject.viewModel.value.isFirstPage)
    }

    @Test
    fun `opened again from the settings, the tour starts at its first page and is not then owed`() {
        val fixture = Fixture()
        fixture.isChatClear = false
        fixture.storesLoaded()
        fixture.subject.continueAction()

        fixture.subject.begin()
        fixture.isChatClear = true
        fixture.subject.presentIfOwedAction()

        assertEquals(0, fixture.pageIndex)
        assertEquals(0, fixture.presentationCount)
    }

    @Test
    fun `there are six pages, each with a heading and two to four points said once, and none of a watch`() {
        val pages = TourPages.all

        assertEquals(6, pages.size)
        assertEquals(TourPageKind.entries, pages.map { it.kind })
        assertEquals(pages.size, pages.map { it.heading }.toSet().size)
        pages.forEach { assertTrue(it.points.size in 2..4, it.kind.name) }
        val points = pages.flatMap { it.points }
        assertEquals(points.size, points.toSet().size)
        assertEquals(R.string.tour_devices_again, points.last())
    }
}
