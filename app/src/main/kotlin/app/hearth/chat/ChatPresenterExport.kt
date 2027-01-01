package app.hearth.chat

import android.util.Log
import app.hearth.domain.ChatFileKind
import app.hearth.domain.SharedChatFile
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Sharing the open chat as a file, from Share in its menu: a web page that stands on its own, or that page printed
// as a PDF. Sharing it as text needs no file, and is the menu's own.

/**
 * Makes the open chat's file and puts it in the view model for the share sheet. One file at a time: while one is
 * being made, or waits for the share sheet, asking again does nothing.
 *
 * Opening another chat gives the file up ([cancelChatFile]). However the making ends, the view model stops saying
 * that a file is being made.
 */
fun ChatPresenter.shareChatFileAction(kind: ChatFileKind) {
    if (!state.value.canShareChatFile) return
    val conversation = state.value.conversation
    val earlier = chatFileJob
    state.update { it.copy(isMakingChatFile = true) }
    // Begun only once it is the job on record, so that it knows itself as the latest even if it ends at once.
    val job = scope.launch(start = CoroutineStart.LAZY) {
        // One given up a moment ago removes what it wrote before this one writes, or it could remove this one's.
        earlier?.join()
        try {
            val file = dependencies.chatFiles.make(kind, conversation, now())
            state.update { it.copy(sharedChatFile = file) }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            // Only what kind of failure it was: its own words can name the file, and so the chat's title.
            Log.e(ChatPresenter.TAG, "Making the chat's file failed: ${failure.javaClass.simpleName}")
            // The banner offers no retry for this: its retry asks for the last reply again, which is not what failed.
            state.update { it.copy(error = ErrorViewConfiguration(ErrorKind.EXPORT_FAILED)) }
        } finally {
            // A later file's making is not this one's to call over.
            if (chatFileJob === coroutineContext[Job]) state.update { it.copy(isMakingChatFile = false) }
        }
    }
    chatFileJob = job
    job.start()
}

/** Gives up the file being made, as when another chat is opened. A file already handed to the share sheet stays. */
internal fun ChatPresenter.cancelChatFile() {
    chatFileJob?.cancel()
    state.update { it.copy(isMakingChatFile = false) }
}

/**
 * The share sheet has been handed the file, or could not be opened for it. Another file can be asked for from here on.
 *
 * A phone does not say when a share has ended, or whether the app chosen has read the file yet, so a file that was
 * handed over is left where it is: it goes when the next one is made, or with everything else when the app's data is
 * erased. One the sheet never opened for is removed at once.
 */
fun ChatPresenter.chatFileSharedAction(file: SharedChatFile, hasOpened: Boolean) {
    state.update { if (it.sharedChatFile == file) it.copy(sharedChatFile = null) else it }
    if (hasOpened) return
    scope.launch {
        try {
            dependencies.chatFiles.remove(file)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            Log.w(ChatPresenter.TAG, "Removing the chat's file failed: ${failure.javaClass.simpleName}")
        }
    }
}
