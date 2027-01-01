package app.hearth.domain

// What a turn is given of its project's reference files, and which of them its reply cited.

/**
 * What the turn is given of its project's reference files. Files that fit the prompt's allowance are given whole.
 * Longer ones are given as the passages nearest in meaning to what the user is asking, where searching by meaning can
 * tell them; where it cannot, for whatever reason, the whole texts are handed over and the prompt searches them by
 * their words, exactly as it did before there was a search by meaning. A file whose text cannot be read is left out,
 * and the turn draws on the others.
 */
internal suspend fun ChatInteractor.projectFiles(turn: ChatInteractor.Turn): ProjectFiles {
    val project = turn.project?.takeIf { it.documents.isNotEmpty() } ?: return ProjectFiles.Nothing
    if (project.isSearchedByPassage) {
        val passages = files.nearestPassages(project, PromptBuilder.question(turn.history))
        if (!passages.isNullOrEmpty()) return ProjectFiles.Passages(passages)
    }
    val texts = files.texts(project)
    return if (texts.isEmpty()) ProjectFiles.Nothing else ProjectFiles.Texts(texts)
}

/** The passages of reference files a turn was given under numbers, and which of them a reply cites. */
internal class PassageCitations(files: ProjectFiles, private val firstNumber: Int, style: ReplyStyle) {
    /** The passages, in the order they were numbered; none for a turn given whole files, or no files. */
    private val passages = (files as? ProjectFiles.Passages)?.passages.orEmpty()

    /** Whether the model was asked to cite, which a spoken reply is not. */
    private val isCited = style == ReplyStyle.CHAT

    /** How many numbers the passages took, whether or not the model was asked to cite them. */
    val numbersTaken: Int get() = passages.size

    /** The passages the reply cited; `null` for a turn that was given none to cite. */
    fun sources(text: String): List<DocumentSource>? =
        if (isCited && passages.isNotEmpty()) DocumentCitations.sources(text, passages, firstNumber) else null
}
