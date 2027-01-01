package app.hearth.project

import android.util.Log
import app.hearth.domain.AttachedDocument
import app.hearth.domain.ConversationId
import app.hearth.domain.ConversationStore
import app.hearth.domain.MeaningIndexProgress
import app.hearth.domain.Project
import app.hearth.domain.ProjectDocument
import app.hearth.domain.ProjectId
import app.hearth.domain.ProjectInteractor
import app.hearth.domain.ProjectStore
import app.hearth.domain.SyncItemKey
import app.hearth.integrations.FileRefusal
import app.hearth.integrations.ProjectFileLoader
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the project sheet tells the coordinator: that it should close, and what became of the project. */
interface ProjectPresenterDelegate {
    fun projectPresenterDidFinish(outcome: ProjectOutcome)
}

/**
 * Makes a project or edits one: a draft of its name, instructions and reference files, kept only when the user
 * taps Done.
 */
class ProjectPresenter(
    private val scope: CoroutineScope,
    private val projectStore: ProjectStore,
    private val conversationStore: ConversationStore,
    private val interactor: ProjectInteractor,
    /** The time in milliseconds; a test may hand in a clock of its own. */
    private val now: () -> Long = System::currentTimeMillis,
    /** What the sheet asks about searching by meaning and sync. */
    private val status: ProjectFileStatus = ProjectFileStatus(),
    /** How much of each reference file has been read for searching by meaning, by the file's identifier. */
    val readingProgress: StateFlow<Map<String, MeaningIndexProgress>> = MutableStateFlow(emptyMap()),
    /** Reads the files at the addresses that were picked, off the main thread, with what is kept of each. */
    private val readFiles: suspend (List<String>) -> ProjectFileLoader.Picked = { ProjectFileLoader.Picked(emptyList(), emptyList()) },
) {
    private val state = MutableStateFlow(ProjectViewModel())
    val viewModel: StateFlow<ProjectViewModel> = state.asStateFlow()
    var delegate: ProjectPresenterDelegate? = null

    /** A chat waiting to be put in the project being made, as when "New project…" was chosen for it. */
    private var adoptingId: ConversationId? = null

    /** The files added since the sheet opened, with their texts, which are kept only when the project is saved. */
    private var added: List<AttachedDocument> = emptyList()

    /** The readings of picked files that are still going on. They are stopped when the draft they were for is put away. */
    private var readings: List<Job> = emptyList()

    // Opening

    /**
     * Fills the draft before the sheet opens: from the project being [editing], or empty for a new one.
     *
     * [adopting] is a chat to put in the project once it has been made. It is ignored when editing.
     */
    fun begin(editing: ProjectId? = null, adopting: ConversationId? = null) {
        val project = projectStore.project(editing)
        stopReadings()
        added = emptyList()
        state.value = ProjectViewModel(
            editingId = project?.id,
            draftId = project?.id ?: ProjectId.new(),
            isReadingFiles = status.isReading(),
            isSyncOn = status.isSyncOn(),
            wasRefusedBySync = project != null && status.wasRefused(SyncItemKey.project(project.id)),
            name = project?.name.orEmpty(),
            instructions = project?.instructions.orEmpty(),
            documents = project?.documents.orEmpty(),
            openedName = project?.name.orEmpty(),
            openedInstructions = project?.instructions.orEmpty(),
            openedDocuments = project?.documents.orEmpty(),
        )
        adoptingId = if (project == null) adopting else null
    }

    // The draft

    fun nameAction(text: String) = state.update { it.copy(name = text) }

    fun instructionsAction(text: String) = state.update { it.copy(instructions = text) }

    /**
     * The user picked files. They are read here, in the presenter's own scope, so that the reading goes on while the
     * sheet is drawn again, as when the phone is turned; until it ends the sheet says so and the draft cannot be saved.
     */
    fun pickedFilesAction(addresses: List<String>) {
        if (addresses.isEmpty()) return
        state.update { it.copy(isAddingFiles = true) }
        lateinit var reading: Job
        reading = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val picked = readFiles(addresses)
                addDocumentsAction(picked.files, picked.refusals, picked.records)
            } finally {
                // Unless the draft it was for was put away meanwhile, with every reading still going on.
                if (reading in readings) {
                    readings = readings - reading
                    state.update { it.copy(isAddingFiles = readings.isNotEmpty()) }
                }
            }
        }
        readings = readings + reading
        reading.start()
    }

    /**
     * Adds the files that were picked and read, and says which of those picked were not taken in, and why.
     *
     * @param records What is kept of each file, in the same order, where whoever read them has made it already.
     */
    fun addDocumentsAction(
        documents: List<AttachedDocument>,
        refusals: List<FileRefusal> = emptyList(),
        records: List<ProjectDocument> = documents.map(ProjectDocument::describing),
    ) {
        added = added + documents
        state.update { it.copy(documents = it.documents + records, refusals = refusals) }
    }

    private fun stopReadings() {
        val stopped = readings
        readings = emptyList()
        stopped.forEach { it.cancel() }
        state.update { it.copy(isAddingFiles = false) }
    }

    fun dismissRefusalsAction() = state.update { it.copy(refusals = emptyList()) }

    /** The phone has no app to pick a file with; says so. */
    fun filesUnavailableAction() = state.update { it.copy(error = ErrorViewConfiguration(ErrorKind.FILES_UNAVAILABLE)) }

    fun removeDocumentAction(id: String) {
        added = added.filter { it.id != id }
        state.update { it.copy(documents = it.documents.filter { document -> document.id != id }) }
    }

    fun dismissErrorAction() = state.update { it.copy(error = null) }

    // Closing

    fun cancelAction() {
        stopReadings()
        delegate?.projectPresenterDidFinish(ProjectOutcome.Cancelled)
    }

    /**
     * The user asked to put the editor away without saving: by its close button or the back button.
     * Returns whether it may go. With changes that would be lost it stays, and the user is asked first.
     */
    fun dismissRequestAction(): Boolean {
        if (!state.value.hasChanges) return true
        state.update { it.copy(isAskingToDiscard = true) }
        return false
    }

    /** The user would rather go on with the draft. */
    fun keepEditingAction() = state.update { it.copy(isAskingToDiscard = false) }

    /** The user chose to throw their changes away: the draft goes back to how it opened, so the sheet may now close. */
    fun discardAction() {
        stopReadings()
        added = emptyList()
        state.update {
            it.copy(name = it.openedName, instructions = it.openedInstructions, documents = it.openedDocuments, isAskingToDiscard = false)
        }
    }

    /** Keeps the draft: as a new project, or over the one being edited. A project without a name is not kept. */
    fun saveAction() {
        val draft = state.value
        if (!draft.canSave) return
        val existing = projectStore.project(draft.editingId)
        val name = draft.name.trim()
        val instructions = draft.instructions.trim()
        val project = existing?.copy(name = name, instructions = instructions, documents = draft.documents, updatedAt = now())
            ?: Project(id = draft.draftId, name = name, instructions = instructions, documents = draft.documents, createdAt = now())
        val texts = added
        scope.launch {
            try {
                projectStore.save(project, texts)
            } catch (failure: IOException) {
                Log.e(TAG, "Saving a project failed: ${failure.javaClass.simpleName}")
                state.update { it.copy(error = ErrorViewConfiguration(ErrorKind.PROJECT_SAVE_FAILED)) }
                return@launch
            }
            val outcome = if (existing != null) ProjectOutcome.Updated(project.id) else ProjectOutcome.Created(project.id, adopt(project.id))
            delegate?.projectPresenterDidFinish(outcome)
        }
    }

    /** Deletes the project being edited. Its chats are kept and stop belonging to it. */
    fun deleteAction() {
        val id = state.value.editingId ?: return
        scope.launch {
            try {
                interactor.delete(id)
                stopReadings()
                delegate?.projectPresenterDidFinish(ProjectOutcome.Deleted(id))
            } catch (failure: IOException) {
                Log.e(TAG, "Deleting a project failed: ${failure.javaClass.simpleName}")
                state.update { it.copy(error = ErrorViewConfiguration(ErrorKind.PROJECT_SAVE_FAILED)) }
            }
        }
    }

    /**
     * Puts the waiting chat, if there is one, in the project that has just been made, and returns its identifier.
     *
     * The project is already saved by now, so a chat that cannot be moved is only logged: the project stands, and
     * the chat can be added to it again.
     */
    private suspend fun adopt(projectId: ProjectId): ConversationId? {
        val id = adoptingId ?: return null
        adoptingId = null
        return try {
            conversationStore.setProject(projectId, id)
            id
        } catch (failure: IOException) {
            Log.e(TAG, "Adding a conversation to a new project failed: ${failure.javaClass.simpleName}")
            null
        }
    }

    private companion object {
        const val TAG = "ProjectPresenter"
    }
}
