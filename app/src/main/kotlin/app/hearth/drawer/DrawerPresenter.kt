package app.hearth.drawer

import android.util.Log
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.ConversationStore
import app.hearth.domain.MessageId
import app.hearth.domain.Project
import app.hearth.domain.ProjectId
import app.hearth.domain.ProjectStore
import app.hearth.domain.renamedTitle
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import app.hearth.shared.HeldDelete
import app.hearth.shared.UndoPresenter
import app.hearth.shared.UndoTarget
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the chat list asks of the coordinator. */
interface DrawerPresenterDelegate {
    /** A chat is to be opened: at the given message, if a search found it there. */
    fun drawerPresenterDidSelect(id: ConversationId, messageId: MessageId?)

    /**
     * The conversation is being deleted: hidden while the delete can be undone, then gone from the store. The chat
     * must let go of it if it was open. Told both times, so it may be told of a chat it already let go of.
     */
    fun drawerPresenterDidDelete(id: ConversationId)

    /** The conversation has a new title in the store; the chat must show it if it is open. */
    fun drawerPresenterDidRename(id: ConversationId, title: String)

    /** A new chat is wanted: in the given project, or in none. */
    fun drawerPresenterDidRequestNewChat(projectId: ProjectId?)
    fun drawerPresenterDidRequestSettings()

    /** The scheduled tasks are to be looked after, in the settings. */
    fun drawerPresenterDidRequestTasks()
    fun drawerPresenterDidRequestEditing(projectId: ProjectId)

    /** A project is to be chosen for the chat. */
    fun drawerPresenterDidRequestProject(id: ConversationId)
}

/**
 * Lists the projects and the saved conversations, and changes the conversations: pin, rename, file, delete.
 *
 * Opening one, starting a new one, the project sheets and going to the settings are the coordinator's to do,
 * so they are passed to the delegate.
 */
class DrawerPresenter(
    internal val scope: CoroutineScope,
    internal val conversationStore: ConversationStore,
    private val projectStore: ProjectStore,
    /** Holds a delete back while it can be undone. */
    private val undo: UndoPresenter = UndoPresenter(),
    /** Keeps which sections are folded away, for the next launch. */
    private val saveFolds: (String) -> Unit = {},
    /** Searches the chats for the words typed (`DrawerPresenterSearch.kt`). */
    internal val search: DrawerSearch = DrawerSearch.live(),
    /** Whether the list can be seen: the drawer is open, or the list is beside the chat. Only the coordinator can tell. */
    internal val isOnScreen: () -> Boolean = { true },
) {
    private val queryState = MutableStateFlow("")
    private val searchOpenState = MutableStateFlow(false)
    private val foldsState = MutableStateFlow(emptySet<DrawerFoldKind>())
    private val selectedProjectState = MutableStateFlow<ProjectId?>(null)
    internal val selectedTagState = MutableStateFlow<String?>(null)
    private val errorState = MutableStateFlow<ErrorViewConfiguration?>(null)

    internal val searchResultsState = MutableStateFlow<List<DrawerSearchResult>?>(null)
    internal val relatedResultsState = MutableStateFlow<List<DrawerSearchResult>>(emptyList())
    internal val relatedPendingState = MutableStateFlow(false)

    /** The search under way. */
    internal var searchJob: Job? = null

    /** What is typed in the search field. */
    val query: StateFlow<String> = queryState.asStateFlow()

    /**
     * The chats the search found, best first; `null` while nothing is searched for, and until the first search has
     * answered, when the list is shown as it always is.
     */
    val searchResults: StateFlow<List<DrawerSearchResult>?> = searchResultsState.asStateFlow()

    /** The chats found by what they mean, closest first, listed beneath those the words found; empty when there are none. */
    val relatedResults: StateFlow<List<DrawerSearchResult>> = relatedResultsState.asStateFlow()

    /** Whether the chats found by what they mean are being asked for, when it is not yet said that no chat was found. */
    val isRelatedPending: StateFlow<Boolean> = relatedPendingState.asStateFlow()
    val conversations: StateFlow<List<Conversation>> = conversationStore.conversations
    val projects: StateFlow<List<Project>> = projectStore.projects

    /**
     * The project whose chats alone are listed; `null` lists every chat. The view treats one whose project has
     * since been deleted as `null` too.
     */
    val selectedProjectId: StateFlow<ProjectId?> = selectedProjectState.asStateFlow()
    var delegate: DrawerPresenterDelegate? = null

    /**
     * The tag whose chats alone are listed, as it was chosen; `null` lists every chat. It is read against the tags in
     * use (`DrawerPresenterTags.kt`), so one that no chat carries any longer narrows nothing.
     */
    val selectedTag: StateFlow<String?> = selectedTagState.asStateFlow()

    /** Opens the sheet that adds and removes the given chat's tags. Set by the coordinator. */
    var onTagsRequested: (ConversationId) -> Unit = {}

    /** A delete that can still be undone; its chat is left out of the list until then. */
    val heldDelete: StateFlow<HeldDelete?> = undo.held

    /** A change to a chat that could not be kept, until it is acknowledged. */
    val error: StateFlow<ErrorViewConfiguration?> = errorState.asStateFlow()

    fun dismissErrorAction() {
        errorState.value = null
    }

    /** Takes the words typed, and searches for them: every change is searched for, however it was made. */
    fun queryAction(text: String) {
        if (text == queryState.value) return
        queryState.value = text
        searchTyped()
    }

    /**
     * The sections folded away beneath their headings. Nothing is folded while what a search found is listed, so a
     * match is never folded out of sight; until then the list stays as it was.
     */
    val folds: StateFlow<Set<DrawerFoldKind>> = foldsState.asStateFlow()

    /** Whether the search field has been opened with its button. The view also shows it while it holds words. */
    val isSearchOpen: StateFlow<Boolean> = searchOpenState.asStateFlow()

    /** Opens the search field, or closes it and forgets what was searched for. */
    fun toggleSearchAction() {
        val isShowing = searchOpenState.value || queryState.value.isNotEmpty()
        if (isShowing) queryAction("")
        searchOpenState.value = !isShowing
    }

    /** Folds the sections that were folded when the app last ran, given as `DrawerFolds` stores them. */
    fun restoreFoldsAction(stored: String) {
        foldsState.value = DrawerFolds.parse(stored)
    }

    /** Forgets every choice made in the list: what was searched for, the project and the tag looked at, and the sections folded. */
    fun resetAction() {
        queryAction("")
        searchOpenState.value = false
        selectedProjectState.value = null
        selectedTagState.value = null
        foldsState.value = emptySet()
        saveFolds("")
    }

    /** Folds an open section, or opens a folded one, and remembers it. */
    fun toggleFoldAction(kind: DrawerFoldKind) {
        val folds = DrawerFolds.toggled(foldsState.value, kind)
        foldsState.value = folds
        saveFolds(DrawerFolds.stored(folds))
    }

    /** Opens a chat: at the message a search found in it, if it was chosen from what a search found. */
    fun selectAction(id: ConversationId, messageId: MessageId? = null) = delegate?.drawerPresenterDidSelect(id, messageId) ?: Unit

    /** Starts a chat. While a project's chats are being looked at, the new chat belongs to that project. */
    fun newChatAction() = delegate?.drawerPresenterDidRequestNewChat(selectedProject()?.id) ?: Unit

    fun settingsAction() = delegate?.drawerPresenterDidRequestSettings() ?: Unit

    fun manageTasksAction() = delegate?.drawerPresenterDidRequestTasks() ?: Unit

    /** Pins or unpins a conversation; its place by date is not disturbed. */
    fun pinAction(id: ConversationId, isPinned: Boolean) = change { conversationStore.setPinned(isPinned, id) }

    /** Keeps the title as [renamedTitle] has it; an empty one is ignored. */
    fun renameAction(id: ConversationId, title: String) {
        val trimmed = renamedTitle(title) ?: return
        change {
            conversationStore.rename(id, trimmed)
            delegate?.drawerPresenterDidRename(id, trimmed)
        }
    }

    /**
     * Deletes a chat, once the time to undo it is over; until then it is only left out of the list. Nothing reaches
     * the disk or sync before that, so an undone delete leaves no trace anywhere.
     */
    fun deleteAction(id: ConversationId) {
        undo.hold(
            UndoTarget.Chat(id),
            commit = {
                change {
                    conversationStore.delete(id)
                    delegate?.drawerPresenterDidDelete(id)
                }
            },
        )
        delegate?.drawerPresenterDidDelete(id)
    }

    // Projects

    /** Narrows the list to one project's chats, and lets go of the tag looked at: the list is narrowed by one or the other. */
    fun selectProjectAction(id: ProjectId?) {
        selectedProjectState.value = id
        selectedTagState.value = null
    }

    /** Goes back from a project's chats to every chat. */
    fun allChatsAction() = selectProjectAction(null)

    /** Opens the settings of the project being looked at. */
    fun projectSettingsAction() {
        delegate?.drawerPresenterDidRequestEditing(selectedProject()?.id ?: return)
    }

    /** Asks which project a chat should go in. */
    fun addToProjectAction(id: ConversationId) = delegate?.drawerPresenterDidRequestProject(id) ?: Unit

    /** Takes a chat out of its project. The chat itself is kept. */
    fun removeFromProjectAction(id: ConversationId) = change { conversationStore.setProject(null, id) }

    /** The project being looked at, if it still exists. */
    internal fun selectedProject(): Project? = projectStore.project(selectedProjectState.value)

    /** Runs a change to the store. One that could not be written is logged and the user is told. */
    private fun change(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (failure: IOException) {
                Log.e(TAG, "Changing a conversation failed: ${failure.javaClass.simpleName}")
                errorState.value = ErrorViewConfiguration(ErrorKind.CHANGE_FAILED)
            }
        }
    }

    private companion object {
        const val TAG = "DrawerPresenter"
    }
}
