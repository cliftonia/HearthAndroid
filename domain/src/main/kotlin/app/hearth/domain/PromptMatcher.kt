package app.hearth.domain

/** Finds the saved prompts the composer offers for what is being written. */
object PromptMatcher {
    /** What a draft begins with to ask for a saved prompt. */
    const val TRIGGER = '/'

    /**
     * The prompts to offer, in the order they are kept.
     *
     * A draft asks for a prompt while it begins with a slash and holds no space or line break. What follows the slash
     * is looked for anywhere in each prompt's name, whatever its case; a slash alone offers every prompt. Any other
     * draft offers none.
     */
    fun matches(draft: String, prompts: List<SavedPrompt>): List<SavedPrompt> {
        if (draft.firstOrNull() != TRIGGER || draft.any { it.isWhitespace() }) return emptyList()
        val query = draft.drop(1)
        return if (query.isEmpty()) prompts else prompts.filter { it.name.contains(query, ignoreCase = true) }
    }
}
