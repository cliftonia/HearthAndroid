package app.hearth

import app.hearth.tour.TourPresenter
import app.hearth.tour.TourPresenterDelegate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The welcome tour: shown once over the chat on a new install, and again over the settings from its row there.

/**
 * The tour is offered only while the app is unlocked and nothing is over the chat: no settings, voice conversation,
 * project sheet or canvas.
 */
internal fun AppDependencies.tourPresenter(coordinator: AppCoordinator) = TourPresenter(
    TourPresenter.Dependencies(
        preference = tour,
        isSuppressed = isTourSuppressed,
        hasConversations = { conversationStore.conversations.value.isNotEmpty() },
        isChatClear = {
            !coordinator.lock.isLocked.value &&
                coordinator.screenState.value == Screen.CHAT &&
                coordinator.projectSheetState.value == null &&
                !coordinator.isCanvasOpen.value
        },
    ),
)

/** What the tour asks of the coordinator: to be raised over the chat with the chat list put away, and to be closed. */
internal fun AppCoordinator.tourDelegate() = object : TourPresenterDelegate {
    override fun tourPresenterDidRequestPresentation() {
        drawerState.value = false
        tourState.value = true
    }

    override fun tourPresenterDidFinish() {
        tourState.value = false
    }
}

/**
 * The saved chats have been read: the tour decides whether it is owed, and from then on a tour held back is offered
 * again each time the app is unlocked or what was over the chat goes.
 */
internal suspend fun AppCoordinator.startTour(hasSeenTour: () -> Boolean) {
    tour.storesLoadedAction(withContext(Dispatchers.IO) { hasSeenTour() })
    scope.launch {
        combine(lock.isLocked, screenState, projectSheetState, isCanvasOpen) { _, _, _, _ -> }.collect { tour.presentIfOwedAction() }
    }
}

/** Opens the tour at its first page over the settings, as its row there asks. */
internal fun AppCoordinator.showTourFromSettings() {
    tour.begin()
    tourState.value = true
}
