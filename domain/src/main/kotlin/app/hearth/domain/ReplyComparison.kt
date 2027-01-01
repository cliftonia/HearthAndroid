package app.hearth.domain

/**
 * What comparing the attempts at one reply rests on: which two a comparison opens on, how one side steps to another
 * attempt, and whether the attempts were written by more than one model.
 */
object ReplyComparison {
    /**
     * The two attempts a comparison opens on, each as its place among them all counting from zero: the one shown in
     * the chat and the one before it, in the order they were made. With the first attempt shown they are the first
     * two. `null` for a reply with fewer than two attempts, which has nothing to compare.
     */
    fun openingPair(versionIndex: Int, count: Int): Pair<Int, Int>? {
        if (count <= 1) return null
        val shown = versionIndex.coerceIn(0, count - 1)
        return if (shown == 0) 0 to 1 else shown - 1 to shown
    }

    /** The place a side of the comparison shows after stepping by the given number of attempts, kept within them. */
    fun stepped(index: Int, offset: Int, count: Int): Int = (index + offset).coerceIn(0, maxOf(count - 1, 0))

    /**
     * Whether the attempts at a reply are not all known to be by one model: two models wrote them, or some were
     * written before the model was kept. Only then is the model worth naming beside the reply.
     */
    fun isByMoreThanOneModel(message: Message): Boolean = message.allVersions.map { it.modelId }.toSet().size > 1

    /**
     * The name of the model that wrote the shown attempt, where the attempts are by more than one; `null` where they
     * are all by one, and where the shown one was written before the model was kept.
     */
    fun shownModelName(message: Message): String? = if (isByMoreThanOneModel(message)) modelName(message.modelId) else null

    /** A model's name as it is shown, from its identifier alone, so that a model the server no longer offers is still named. */
    fun modelName(id: ModelId?): String? = id?.let { ChatModel(it).displayName }
}
