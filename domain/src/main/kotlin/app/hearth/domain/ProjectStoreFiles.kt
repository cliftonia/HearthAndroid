package app.hearth.domain

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Reading the texts of a project's reference files, which are kept apart from the project.

/**
 * The reference files of a project with their texts, in the project's order; `null` when any text cannot be read, so
 * that a project is never taken for one whose files are empty. It is what sync sends, or does not send.
 */
suspend fun ProjectStore.files(project: Project): List<AttachedDocument>? {
    val files = mutableListOf<AttachedDocument>()
    for (document in project.documents) {
        files += file(project, document) ?: return null
    }
    return files
}

/**
 * One file of a project with its text; `null` when the text cannot be read, or is not as long as the project says it
 * is. A text cut short or emptied, as by the power going while it was written, is so never taken for the file's
 * text, and never sent to another device as it.
 */
private suspend fun ProjectStore.file(project: Project, document: ProjectDocument): AttachedDocument? =
    documents.load(project.id, document.id)?.takeIf { it.length == document.characterCount }?.let { AttachedDocument(document.id, document.name, it) }

/**
 * The reference files of a project whose texts can be read, in the project's order: what a chat is given, which
 * draws on the files that are there when one of them is not.
 */
suspend fun ProjectStore.readableFiles(project: Project): List<AttachedDocument> = project.documents.mapNotNull { file(project, it) }

/** The text of one reference file, in whichever project lists it; `null` when none does or it cannot be read. */
suspend fun ProjectStore.text(documentId: String): String? {
    val project = projects.value.firstOrNull { project -> project.documents.any { it.id == documentId } } ?: return null
    return documents.load(project.id, documentId)
}

/** What is found of a passage a reply cited, in its file as the file stands now. */
sealed interface CitedPassage {
    /** The passage itself, whole. */
    data class Whole(val text: String) : CitedPassage

    /**
     * The file is still in its project, and the passage at that place does not begin as the cited one did: the file
     * was changed, or the reply was written on a device that cuts this text at other places (see [PassageFinder]).
     */
    data object Elsewhere : CitedPassage

    /** No project lists the file any longer, or its text cannot be read. */
    data object FileGone : CitedPassage
}

/**
 * The passage a reply cited, cut again from its file as the file is kept now, or why it is not shown whole.
 *
 * @param background Where a long file is cut into its passages again to find the one: not work for the main thread.
 */
suspend fun ProjectStore.citedPassage(source: DocumentSource, background: CoroutineContext = Dispatchers.Default): CitedPassage {
    val text = text(source.documentId) ?: return CitedPassage.FileGone
    return withContext(background) { source.passage(text) }?.let(CitedPassage::Whole) ?: CitedPassage.Elsewhere
}

/** Whether a text is kept for a file of a project, told without reading it. */
suspend fun ProjectStore.hasText(projectId: ProjectId, documentId: String): Boolean = documents.exists(projectId, documentId)
