package app.hearth.domain

/** How a turn of a chat reaches its project's reference files, whose texts are kept apart from the project. */
class ProjectFilesProvider(
    /** The project's files with their texts, leaving out any whose text cannot be read; none when none can. */
    val texts: suspend (Project) -> List<AttachedDocument> = { emptyList() },
    /**
     * The passages of the project's files nearest in meaning to the question, nearest first; `null` when they cannot
     * be told, as while searching by meaning is off, and the files are then searched by their words.
     */
    val nearestPassages: suspend (Project, question: String) -> List<DocumentPassage>? = { _, _ -> null },
) {
    companion object {
        /** The files kept by the given store, searched by meaning through the given one. */
        fun live(projects: ProjectStore, meaningSearch: MeaningSearchStore): ProjectFilesProvider = ProjectFilesProvider(
            texts = { projects.readableFiles(it) },
            nearestPassages = { project, question -> meaningSearch.passages(project, question) },
        )
    }
}
