package app.hearth.domain

import app.hearth.data.SyncWire

import kotlinx.serialization.Serializable

/**
 * A subject that chats are gathered around. Every chat in a project is given the project's instructions and can
 * draw on its reference files.
 *
 * A project saved before a field existed is read with that field's default.
 */
@Serializable
data class Project(
    val id: ProjectId = ProjectId.new(),
    val name: String = "",
    /** Given to the model at the start of every chat in the project, in addition to the user's standing instructions. */
    val instructions: String = "",
    /**
     * Reference files that every chat in the project can draw on: what is kept of each. Their texts are kept apart,
     * a file each ([ProjectDocumentProvider]).
     */
    val documents: List<ProjectDocument> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    /** When the project was last changed; the list is ordered by it. */
    val updatedAt: Long = createdAt,
)

/**
 * How long the texts of the reference files are together, in characters: what is weighed against the prompt's
 * allowance to tell whether the files are given whole.
 */
val Project.documentsLength: Long get() = documents.totalLength

/** Whether the files are too long to give a model whole, when only passages of them are given. */
val Project.isSearchedByPassage: Boolean get() = documents.isSearchedByPassage

/**
 * Whether the project's files are plainly more than the hub takes in one item: every character of a text is at least
 * a byte of it. Such a project is kept on this device and not sent.
 */
val Project.isPlainlyTooLargeToSync: Boolean get() = documents.isPlainlyTooLargeToSync

// The same of a list of files, as a project being edited has before it is one.

val List<ProjectDocument>.totalLength: Long get() = sumOf { it.characterCount.toLong() }

val List<ProjectDocument>.isSearchedByPassage: Boolean get() = totalLength > PromptBuilder.MAXIMUM_PROJECT_DOCUMENTS_LENGTH

val List<ProjectDocument>.isPlainlyTooLargeToSync: Boolean get() = totalLength > SyncWire.MAXIMUM_ITEM_BYTES
