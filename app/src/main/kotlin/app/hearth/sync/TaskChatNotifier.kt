package app.hearth.sync

import android.util.Log
import app.hearth.domain.Conversation
import app.hearth.domain.NotificationProvider
import app.hearth.domain.TaskNotificationPlanner
import kotlinx.coroutines.CancellationException

/**
 * Announces the answers scheduled tasks file, as sync brings them, while the app is not on screen and the user has
 * asked for it. The notification is a reply's: the chat's title, the start of the answer, and a tap opens the chat.
 * While the app lock is on it gives away neither: it says only that a reply is ready, under the app's own name.
 */
class TaskChatNotifier(
    private val notifications: NotificationProvider,
    private val isEnabled: () -> Boolean,
    private val isOnScreen: () -> Boolean,
    /** Whether the app lock is on, in which case nothing of the chat is shown. */
    private val isLockEnabled: () -> Boolean,
    /** The app's own name, for a chat with no title or one that must not be shown. */
    private val brand: String,
    /** All that is said while the app lock is on. */
    private val replyReady: String,
) {
    private val planner = TaskNotificationPlanner()

    suspend fun announce(chats: List<Conversation>) {
        chats.forEach { chat ->
            val planned = planner.notice(chat, isEnabled(), isOnScreen(), brand) ?: return@forEach
            val notice = if (isLockEnabled()) planned.copy(title = brand, body = replyReady) else planned
            try {
                notifications.post(notice)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                Log.i(BackgroundSync.TAG, "A task notification was not posted: ${failure.javaClass.simpleName}")
            }
        }
    }
}
