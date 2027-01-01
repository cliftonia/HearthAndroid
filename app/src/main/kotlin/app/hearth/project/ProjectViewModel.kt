package app.hearth.project

import app.hearth.domain.MeaningIndexProgress
import app.hearth.domain.ProjectDocument
import app.hearth.domain.ProjectId
import app.hearth.domain.SyncItemKey
import app.hearth.domain.isPlainlyTooLargeToSync
import app.hearth.domain.isSearchedByPassage
import app.hearth.integrations.FileRefusal
import app.hearth.shared.ErrorViewConfiguration

/** The project sheet: a draft of the project, shown in its fields, and anything that went wrong. */
data class ProjectViewModel(
    /** The project being edited; `null` while a new one is being made. */
    val editingId: ProjectId? = null,
    /**
     * The identifier the draft is saved under: the edited project's, or one made for the new project as the sheet
     * opened. It is the same however often saving is tried, so that a save tried again writes over the first.
     */
    val draftId: ProjectId = ProjectId.new(),
    val name: String = "",
    val instructions: String = "",
    /** The reference files: what is kept of each. Their texts are kept apart. */
    val documents: List<ProjectDocument> = emptyList(),
    /** That the phone cannot pick files, or that the project could not be saved or deleted. */
    val error: ErrorViewConfiguration? = null,
    /** The files just picked that were not taken in, each with why, until the user has been told. */
    val refusals: List<FileRefusal> = emptyList(),
    /** The name, instructions and files as the sheet opened with them, against which a change is told. */
    val openedName: String = "",
    val openedInstructions: String = "",
    val openedDocuments: List<ProjectDocument> = emptyList(),
    /** Whether files that were picked are still being read. Until they are, the project cannot be saved without them. */
    val isAddingFiles: Boolean = false,
    /** Whether the user is being asked whether to throw their changes away, having tried to close the sheet. */
    val isAskingToDiscard: Boolean = false,
    /** Whether files too long to give a model whole are read for searching by meaning, as the settings stand. */
    val isReadingFiles: Boolean = false,
    /** Whether sync is on, and the hub has refused this project for its size. */
    val isSyncOn: Boolean = false,
    val wasRefusedBySync: Boolean = false,
) {
    /**
     * Whether anything was changed since the sheet opened, which closing it without Done would lose. Space typed
     * round a name or the instructions is not a change: it would not be kept.
     */
    val hasChanges: Boolean
        get() = name.trim() != openedName.trim() || instructions.trim() != openedInstructions.trim() || documents != openedDocuments

    /** Whether an existing project is being edited, which is what can be deleted. */
    val isExisting: Boolean get() = editingId != null

    /**
     * A project needs a name to be listed under; nothing else is required of it. While picked files are being read it
     * waits for them, or it would be saved without them.
     */
    val canSave: Boolean get() = name.isNotBlank() && !isAddingFiles

    /** Whether to say that the project stays on this device: sync is on, and its files are more than the hub takes. */
    val isTooLargeToSync: Boolean get() = isSyncOn && (wasRefusedBySync || documents.isPlainlyTooLargeToSync)

    /** How the reading of one file for searching by meaning stands; `null` where it is not read at all. */
    fun readingState(document: ProjectDocument, progress: Map<String, MeaningIndexProgress>): FileReadingState? {
        if (!isReadingFiles || !documents.isSearchedByPassage) return null
        val read = progress[document.id]?.takeIf { openedDocuments.contains(document) } ?: return FileReadingState.Waiting
        return if (read.read >= read.total) FileReadingState.Ready else FileReadingState.Reading(read.read, read.total)
    }
}

/** How the reading of one reference file for searching by meaning stands. */
sealed interface FileReadingState {
    /** Not begun: the file is new, or others are read first. */
    data object Waiting : FileReadingState

    data class Reading(val read: Int, val total: Int) : FileReadingState

    /** Every passage is read. */
    data object Ready : FileReadingState
}

/**
 * What the project sheet asks about the app around it: whether files are read for searching by meaning and how far,
 * and whether sync has had to leave a project on this device.
 */
class ProjectFileStatus(
    /** Whether searching by meaning is on with a model to read files with. */
    val isReading: () -> Boolean = { false },
    val isSyncOn: () -> Boolean = { false },
    /** Whether the hub refused the item for its size. */
    val wasRefused: (SyncItemKey) -> Boolean = { false },
)
