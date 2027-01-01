package app.hearth.domain

import kotlinx.coroutines.launch

// The projects' reference files in the search by meaning: which are read, and the passages found for a chat's question.

/**
 * How the search by meaning reaches the projects' reference files. Both are asked away from the main thread, and must
 * be safe to answer there.
 */
class MeaningSearchDocuments(
    /**
     * The files to read, as the projects stand now: those of projects whose files are too long to give a model whole,
     * leaving out any with nothing in it.
     */
    val wanted: () -> List<ProjectDocument> = { emptyList() },
    /** The text of a file as it is kept now; `null` for one that has gone or cannot be read. */
    val text: suspend (String) -> String? = { null },
) {
    companion object {
        /** The files of the projects the given store keeps. */
        fun of(projects: ProjectStore): MeaningSearchDocuments = MeaningSearchDocuments(
            wanted = { projects.projects.value.filter { it.isSearchedByPassage }.flatMap(::read) },
            text = { id -> projects.text(id) },
        )

        /** The files of a project that are read: those with something in them. */
        internal fun read(project: Project): List<ProjectDocument> = project.documents.filter { it.characterCount > 0 }
    }
}

/**
 * The passages of a project's reference files nearest in meaning to what the user is asking, nearest first, as many
 * as the prompt's allowance holds; `null` when they cannot be told, and the files are then searched by their words.
 *
 * They cannot be told while searching by meaning is off or has no model of the server's own, while the chat
 * server's address is still being typed, once everything was erased, before every file of the project is wholly read
 * as it stands, or when the server does not answer in time. The question is sent to the chat server, which is the
 * user's own, and kept nowhere, a private chat's included.
 */
suspend fun MeaningSearchStore.passages(project: Project, question: String): List<DocumentPassage>? {
    val target = target?.takeIf { isAddressSettled && !isErased && project.isSearchedByPassage } ?: return null
    return interactor.nearestPassages(question, MeaningSearchDocuments.read(project), target) { id -> documents.text(id) }
}

/**
 * The reference files of a project were added, replaced or removed. What was read of those that went is let go of
 * at once, and what is new is read. Nothing is let go of before the saved projects have been read.
 */
fun MeaningSearchStore.documentsChanged(removed: List<String>) {
    if (removed.isNotEmpty()) {
        documentProgressState.value -= removed.toSet()
        if (hasProjects) scope.launch { interactor.forgetDocuments(removed) }
    }
    refresh()
}
