package app.hearth

import app.hearth.canvas.CanvasLayout
import app.hearth.chat.canBeginVoice
import app.hearth.chat.openNotifiedConversationAction
import app.hearth.chat.receiveSharedAction
import app.hearth.chat.rereadCloudKeysAction
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.ConversationId
import app.hearth.settings.chatServerEditedAction
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// What the window and the rest of the phone ask of the coordinator: the activity as it comes and goes and changes
// size, a tapped notification, the shortcut, the widget, another app sharing something, the background job.

/** One sync for the phone's background job, made only once the saved data has all been read. */
suspend fun AppCoordinator.backgroundSync() = sync.backgroundPass()

/** Runs [action] once the settings have been read: at once if they have, otherwise as soon as they are. */
fun AppCoordinator.whenReady(action: () -> Unit) {
    if (readyState.value) {
        action()
    } else {
        scope.launch {
            readyState.first { it }
            action()
        }
    }
}

/** The drawer was opened or closed by hand. */
fun AppCoordinator.drawerChanged(isOpen: Boolean) {
    drawerState.value = isOpen
}

/** The window became wide enough for the chat list to sit beside the chat, or stopped being so, or changed its [width] in dp. */
fun AppCoordinator.widthChanged(isWide: Boolean, width: Float) {
    this.isWide = isWide
    windowWidth = width
}

/** The columns a wide window is cut into, as the root view draws them and as the chat list's button reckons with them. */
fun AppCoordinator.columns(width: Float, isSideListShown: Boolean, isCanvasOpen: Boolean): CanvasLayout.Columns = CanvasLayout.columns(
    totalWidth = width,
    isSideListShown = isSideListShown,
    isCanvasOpen = isCanvasOpen,
    sideListWidth = HearthTheme.sizes.drawerWidth.value,
    minimumColumnWidth = HearthTheme.sizes.canvasColumnMinWidth.value,
)

/** The app's window came in front of the user, or went from in front of them. */
fun AppCoordinator.foregroundChanged(isOnScreen: Boolean) {
    val cameBack = isOnScreen && !this.isOnScreen
    this.isOnScreen = isOnScreen
    if (cameBack) {
        sync.appBecameActive()
        refreshMeaningSearch()
        // A key the keystore would not give up while the phone was locked is read now that it can be.
        scope.launch { chat.rereadCloudKeysAction() }
    }
    if (!isOnScreen) {
        // The app may be closed at any moment from here, so a delete waiting to be undone is carried out now.
        undo.commitAction()
        sync.appWentToBackground()
        // The app may not come back: a chat server's address changed on the page still open is acted on now.
        settings.chatServerEditedAction()
        // Nor may what was read for searching by meaning since its file was last written be lost with it.
        meaningSearch.saveNow()
        // Without the lock nothing else stops a voice conversation, which would go on listening unseen.
        if (screenState.value == Screen.VOICE) voice.backgroundedAction()
    }
}

/** Goes straight to a chat, as a tapped notification asks. While the app is locked the chat opens behind the lock. */
fun AppCoordinator.openConversation(id: ConversationId) {
    if (screenState.value == Screen.SETTINGS) settings.doneAction()
    showChat()
    scope.launch { chat.openNotifiedConversationAction(id) }
}

/**
 * Opens the voice conversation. Asked for from outside the app, as by the shortcut, it opens muted:
 * the microphone is not used until the user taps.
 */
fun AppCoordinator.startVoice(isFromOutside: Boolean = false) {
    if (settingsStore.settings.value.speechUrl == null) return
    if (!chat.canBeginVoice { startVoice(isFromOutside) }) return showChat()
    closeCanvas()
    voice.startsMuted = isFromOutside
    chat.stopAction()
    drawerState.value = false
    projectSheetState.value = null
    screenState.value = Screen.VOICE
}

/** Opens the app on a fresh chat, as its widget asks. */
fun AppCoordinator.startNewChat() {
    showChat()
    chat.newChatAction()
}

/**
 * Takes in what another app shared: words and links as they are, photos and files by their addresses. It all
 * lands in the composer of the open chat, and nothing is sent until the user sends it.
 */
fun AppCoordinator.receiveShared(text: String, addresses: List<String>) {
    if (text.isEmpty() && addresses.isEmpty()) return
    showChat()
    scope.launch {
        val shared = attachments.shared(addresses)
        chat.receiveSharedAction(text, shared.images, shared.documents, shared.unreadableCount)
    }
}
