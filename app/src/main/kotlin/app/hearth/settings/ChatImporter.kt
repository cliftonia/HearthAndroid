package app.hearth.settings

import android.util.Log
import app.hearth.domain.ChatImportError
import app.hearth.domain.ChatImportErrorKind
import app.hearth.domain.ChatImportOutcome
import app.hearth.shared.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** How bringing chats in stands. */
typealias ChatImportStatus = Outcome<ChatImportOutcome, ChatImportErrorKind>

/**
 * Brings in the chats of a ChatGPT data export, from a file the user picks. The row cannot be used again while one
 * file is being read, and how it went is said beneath the row and to a screen reader.
 *
 * @param importChats Reads the export at an address and adds its chats. It throws a [ChatImportError].
 */
class ChatImporter(private val scope: CoroutineScope, private val importChats: suspend (String) -> ChatImportOutcome) {
    private val statusState = MutableStateFlow<ChatImportStatus>(Outcome.Idle)

    /** The file being read, kept so that it can be given up. */
    private var job: Job? = null

    /** How the import stands, said beneath the row. */
    val status: StateFlow<ChatImportStatus> = statusState.asStateFlow()

    /** Reads the export at the address the picker gave and adds its chats, then says how many. One file at a time. */
    fun importAction(address: String) {
        if (statusState.value == Outcome.Checking) return
        statusState.value = Outcome.Checking
        job = scope.launch {
            statusState.value = try {
                Outcome.Succeeded(importChats(address))
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: ChatImportError) {
                Outcome.Failed(failure.kind)
            } catch (failure: Exception) {
                Log.e(SettingsPresenter.TAG, "Importing chats failed: ${failure.javaClass.simpleName}")
                Outcome.Failed(ChatImportErrorKind.UNREADABLE_FILE)
            }
        }
    }

    /** The phone has no app to pick a file with. */
    fun pickerUnavailableAction() {
        if (statusState.value != Outcome.Checking) statusState.value = Outcome.Failed(ChatImportErrorKind.UNREADABLE_FILE)
    }

    /**
     * Gives up a file still being read and returns once it has stopped, as before everything is erased: no chat of
     * it is added afterwards. Nothing is said of an import that was given up.
     */
    suspend fun settle() {
        job?.cancelAndJoin()
        job = null
        statusState.value = Outcome.Idle
    }

    /** Forgets how the last import went, as each time the settings are left. One still being read is left to finish. */
    fun reset() {
        if (statusState.value != Outcome.Checking) statusState.value = Outcome.Idle
    }
}
