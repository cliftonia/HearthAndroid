package app.hearth.chat

import android.util.Log
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.Project
import app.hearth.domain.ProjectId
import app.hearth.domain.renamedTitle
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import app.hearth.shared.UndoTarget
import java.io.IOException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// What the menu at the top of the chat does to the open conversation.

/** The saved conversations, by which the header tells whether the open one is pinned and where it belongs. */
val ChatPresenter.conversations: StateFlow<List<Conversation>>
    get() = dependencies.conversationStore.conversations

/** Pins the open chat to the top of the list, or lets it go back among the others. */
fun ChatPresenter.togglePinAction() = changeChat { id ->
    val isPinned = dependencies.conversationStore.conversation(id)?.isPinned ?: false
    dependencies.conversationStore.setPinned(!isPinned, id)
}

/** Gives the open chat the title as [renamedTitle] has it; an empty one is ignored. */
fun ChatPresenter.renameChatAction(title: String) {
    val trimmed = renamedTitle(title) ?: return
    changeChat { id ->
        dependencies.conversationStore.rename(id, trimmed)
        conversationRenamed(id, trimmed)
    }
}

// Project

/** The saved projects, by which the header tells which one the open chat belongs to. */
val ChatPresenter.projects: StateFlow<List<Project>>
    get() = dependencies.projectStore.projects

/**
 * The project a chat belongs to; `null` when it is in none, and when its project has been deleted.
 *
 * Once a chat has been saved the store says where it belongs, since the chat list can move it while it is
 * open. Until then the [open] copy is all there is.
 */
internal fun chatProject(open: Conversation, saved: List<Conversation>, projects: List<Project>): Project? {
    val projectId = (saved.firstOrNull { it.id == open.id } ?: open).projectId
    return projects.firstOrNull { it.id == projectId }
}

/** The project the open chat belongs to, whose instructions and files its replies are given. */
internal val ChatPresenter.chatProject: Project?
    get() = chatProject(state.value.conversation, conversations.value, projects.value)

/**
 * Asks for a scheduled task that asks what is written in the composer. The draft stays as it is: the task is made
 * elsewhere, and the message may still be sent.
 */
fun ChatPresenter.scheduleTaskAction() = delegate?.chatPresenterDidRequestTask(state.value.draft) ?: Unit

/** Asks for a new project, from the plus menu. */
fun ChatPresenter.newProjectAction() = delegate?.chatPresenterDidRequestNewProject() ?: Unit

/** Asks which project the open chat should go in. */
fun ChatPresenter.projectAction() = delegate?.chatPresenterDidRequestProject(state.value.conversation.id) ?: Unit

/** Asks for the sheet that adds and removes the open chat's tags. */
fun ChatPresenter.tagsAction() = onTagsRequested(state.value.conversation.id)

/**
 * Keeps the open copy in step when the chat was filed elsewhere: by the picker or by a new project made for it.
 * A chat not yet saved carries the choice here until its first save.
 */
fun ChatPresenter.conversationMoved(id: ConversationId, projectId: ProjectId?) = state.update {
    if (it.conversation.id == id) it.copy(conversation = it.conversation.copy(projectId = projectId)) else it
}

/**
 * Deletes the open chat, stopping any reply on its way, and starts a new one in its place. The chat is only hidden
 * while the delete can be undone, and undoing it opens it again; it is taken off the disk, and sync hears of it,
 * once that time is over. A chat never saved has nothing to bring back, so it simply goes.
 */
fun ChatPresenter.deleteChatAction() {
    val id = state.value.conversation.id
    scope.launch {
        // The reply is written down as it stops, so it must have stopped before the chat is hidden or deleted.
        stopAndWait()
        namingJob?.cancelAndJoin()
        settleSummaries()
        if (dependencies.conversationStore.conversation(id) != null) {
            dependencies.undo.hold(
                UndoTarget.Chat(id),
                commit = {
                    changeChat(id) {
                        dependencies.conversationStore.delete(id)
                        conversationDeleted(id)
                    }
                },
                restore = { selectConversationAction(id) },
            )
        }
        conversationDeleted(id)
    }
}

/** Runs a change to the open chat in the store. One that could not be written is logged and the user is told. */
private fun ChatPresenter.changeChat(action: suspend (ConversationId) -> Unit) = changeChat(state.value.conversation.id, action)

/** Runs a change to the chat [id] in the store. One that could not be written is logged and the user is told. */
private fun ChatPresenter.changeChat(id: ConversationId, action: suspend (ConversationId) -> Unit) {
    scope.launch {
        try {
            action(id)
        } catch (failure: IOException) {
            Log.e(ChatPresenter.TAG, "Changing the chat failed: ${failure.javaClass.simpleName}")
            state.update { it.copy(error = ErrorViewConfiguration(ErrorKind.CHANGE_FAILED)) }
        }
    }
}

/** Makes a chat that has not yet begun private, or ordinary again. A private chat neither uses nor adds to memory. */
fun ChatPresenter.togglePrivateAction() = state.update {
    if (it.conversation.messages.isEmpty()) it.copy(conversation = it.conversation.copy(isPrivate = !it.conversation.isPrivate)) else it
}
