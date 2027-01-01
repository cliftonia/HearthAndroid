package app.hearth

import android.app.Application
import android.content.Context
import android.os.PowerManager
import android.os.Process
import android.util.Log
import app.hearth.chat.conversationsChangedRemotely
import app.hearth.domain.ConversationId
import app.hearth.domain.ConversationStore
import app.hearth.domain.MeaningSearchDataProvider
import app.hearth.domain.MeaningSearchDocuments
import app.hearth.domain.MeaningSearchInteractor
import app.hearth.domain.MeaningSearchStore
import app.hearth.domain.ProjectStore
import app.hearth.domain.documentsChanged
import app.hearth.domain.SettingsStore
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher

// Searching the chats by what they mean, as the app itself is made with it and as the coordinator joins it to the
// chat and the chat list.

private const val MEANING_SEARCH_TAG = "MeaningSearch"

/**
 * The store of the index of what the chats mean, kept in the app's files, which are left out of backups and of a
 * move to another phone. Its reading and searching are done on one thread of their own, which the phone runs at
 * background priority so that it never gets in the way of the screen. Nothing is read while the phone is saving its
 * battery. What is logged names the kind of failure, and never a word of a chat or of what was searched for.
 */
internal fun meaningSearchStore(
    application: Application,
    settings: SettingsStore,
    conversations: ConversationStore,
    projects: ProjectStore,
): MeaningSearchStore {
    val provider = MeaningSearchDataProvider.live(application.filesDir)
    val background = Executors.newSingleThreadExecutor { work ->
        Thread(
            {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                work.run()
            },
            "meaning-search",
        ).apply { isDaemon = true }
    }.asCoroutineDispatcher()
    val power = application.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val log = { message: String -> Log.w(MEANING_SEARCH_TAG, message).let { } }
    val store = MeaningSearchStore(
        // For the life of the app, on the main thread, where every store is changed.
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        provider = provider,
        settingsStore = settings,
        conversationStore = conversations,
        interactor = MeaningSearchInteractor(provider, background, log = log),
        isPowerSaving = { power?.isPowerSaveMode == true },
        log = log,
        documents = MeaningSearchDocuments.of(projects),
    )
    // A file added to a project is read, and what was read of one removed is let go of.
    projects.onDocumentsChange = { removed -> store.documentsChanged(removed) }
    return store
}

/** The saved chats and projects have both been read, so both can be read for searching by meaning. */
internal fun MeaningSearchStore.savedDataLoaded() {
    chatsLoaded()
    projectsLoaded()
}

/**
 * Joins the search by meaning to the chat: nothing is asked of the server for the index while a reply is being
 * written, and once a turn is over and saved, what it added is read.
 */
internal fun AppCoordinator.connectMeaningSearch() {
    meaningSearch.isReplyStreaming = { chat.viewModel.value.isStreaming }
    chat.onTurnEnded = { meaningSearch.refresh() }
}

/** Tells the chat of the chats another device changed, and has them read for searching by meaning. */
internal fun AppCoordinator.chatsChangedRemotely(ids: Set<ConversationId>) {
    chat.conversationsChangedRemotely(ids)
    meaningSearch.refresh()
}

/** Has the chats not yet read for searching by meaning read, as the app comes back in front of the user. */
internal fun AppCoordinator.refreshMeaningSearch() = meaningSearch.refresh()
