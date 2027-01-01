package app.hearth.tour

import app.hearth.domain.TourDecisionKind
import app.hearth.domain.TourRules
import app.hearth.integrations.TourPreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the tour tells the coordinator: that it is owed and may be shown, and that it should close. */
interface TourPresenterDelegate {
    /** The tour is owed to a new install, and nothing stands in its way: it is to be shown over the chat. */
    fun tourPresenterDidRequestPresentation()

    fun tourPresenterDidFinish()
}

/** The welcome tour's own state: its pages and the place of the one being read, counting from zero. */
data class TourViewModel(val pages: List<TourPageViewConfiguration>, val pageIndex: Int = 0) {
    val isFirstPage: Boolean get() = pageIndex <= 0
    val isLastPage: Boolean get() = pageIndex >= pages.lastIndex
}

/**
 * Runs the welcome tour: whether it is owed as the app opens, the stepping through its pages, and the note that it
 * was seen.
 *
 * It is owed once, to a new install ([TourRules]). It is never shown while the app is locked or while something else
 * is over the chat; it waits, and is offered again when the way is clear. Leaving it by Skip, by Get started or by
 * the back button notes it as seen. The row in the settings opens the same tour at any time.
 */
class TourPresenter(private val dependencies: Dependencies) {
    /** What the tour is built from. */
    class Dependencies(
        /** Whether the tour was seen, kept between launches. */
        val preference: TourPreference,
        /** Whether the tour stays away and nothing is noted, as while the app shows its sample data. */
        val isSuppressed: () -> Boolean,
        /** Whether any chats are saved on the device, asked once they have been read. */
        val hasConversations: () -> Boolean,
        /** Whether the app is unlocked with nothing over the chat, so that the tour may be shown. */
        val isChatClear: () -> Boolean,
        val pages: List<TourPageViewConfiguration> = TourPages.all,
    )

    private val state = MutableStateFlow(TourViewModel(dependencies.pages))
    val viewModel: StateFlow<TourViewModel> = state.asStateFlow()
    var delegate: TourPresenterDelegate? = null

    /** Whether the tour is owed at this launch and has not yet been shown. */
    private var isOwed = false

    /** Whether what is saved has been weighed at this launch, which is done once. */
    private var hasDecided = false

    // Opening

    /**
     * The saved chats have been read: decides whether the tour is owed, and shows it if nothing stands in its way.
     * Someone with chats already is updating the app, and has the tour noted as seen without being shown it.
     *
     * @param hasSeenTour What the device's note says, read off the main thread.
     */
    fun storesLoadedAction(hasSeenTour: Boolean) {
        if (hasDecided) return
        hasDecided = true
        when (TourRules.decision(dependencies.isSuppressed(), hasSeenTour, dependencies.hasConversations())) {
            TourDecisionKind.SHOW -> {
                isOwed = true
                presentIfOwedAction()
            }
            TourDecisionKind.MARK_SEEN -> dependencies.preference.markSeen()
            TourDecisionKind.LEAVE -> Unit
        }
    }

    /**
     * Shows a tour that is owed, unless the app is locked or something is over the chat. Called again whenever what
     * is over the chat changes, so that a tour held back is shown once the way is clear.
     */
    fun presentIfOwedAction() {
        if (!isOwed || !dependencies.isChatClear()) return
        begin()
        delegate?.tourPresenterDidRequestPresentation()
    }

    /** Readies the tour to be read again from its first page, as the row in the settings asks. */
    fun begin() {
        isOwed = false
        state.value = state.value.copy(pageIndex = 0)
    }

    // Stepping

    /** Goes on to the next page. On the last one it finishes the tour. */
    fun continueAction() {
        val current = state.value
        if (current.isLastPage) finishAction() else state.value = current.copy(pageIndex = current.pageIndex + 1)
    }

    /** Goes back a page, if there is one before. */
    fun backAction() {
        val current = state.value
        if (!current.isFirstPage) state.value = current.copy(pageIndex = current.pageIndex - 1)
    }

    /** A swipe has settled on a page. */
    fun pageShownAction(index: Int) {
        if (index in state.value.pages.indices) state.value = state.value.copy(pageIndex = index)
    }

    // Leaving

    /**
     * Leaves the tour, by Skip or the back button before its end or by Get started at it: it is noted as seen, and
     * the coordinator is asked to close it.
     */
    fun finishAction() {
        dependencies.preference.markSeen()
        delegate?.tourPresenterDidFinish()
    }
}
