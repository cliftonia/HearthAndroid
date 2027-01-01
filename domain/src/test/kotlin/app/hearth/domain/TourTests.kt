package app.hearth.domain

import kotlin.test.assertEquals
import org.junit.Test

/** Whether the welcome tour is owed as the app opens. */
class TourTests {
    @Test
    fun `a new install, with no note and no chats, is shown the tour`() {
        assertEquals(TourDecisionKind.SHOW, TourRules.decision(isSuppressed = false, hasSeenTour = false, hasConversations = false))
    }

    @Test
    fun `someone with chats already is not interrupted, and the tour is noted as seen for them`() {
        assertEquals(TourDecisionKind.MARK_SEEN, TourRules.decision(isSuppressed = false, hasSeenTour = false, hasConversations = true))
    }

    @Test
    fun `once seen, the tour does not show by itself again`() {
        listOf(true, false).forEach { hasConversations ->
            assertEquals(TourDecisionKind.LEAVE, TourRules.decision(isSuppressed = false, hasSeenTour = true, hasConversations = hasConversations))
        }
    }

    @Test
    fun `while the app shows its sample data the tour stays away and nothing is noted, whatever is saved`() {
        for (hasSeenTour in listOf(true, false)) {
            for (hasConversations in listOf(true, false)) {
                assertEquals(TourDecisionKind.LEAVE, TourRules.decision(isSuppressed = true, hasSeenTour, hasConversations))
            }
        }
    }
}
