package app.hearth.domain

import kotlinx.serialization.Serializable

/**
 * How fast and how long one attempt at a reply was, from the figures the server gives when the reply ends. Every
 * figure is `null` where it is not known: a server, or a model run elsewhere, may report some of them or none.
 */
@Serializable
data class ReplyStatistics(
    /** How many tokens the model wrote. */
    val outputTokens: Int? = null,
    /** How long the model took to write them, in seconds. */
    val generationSeconds: Double? = null,
    /** How many tokens the model was given to read. */
    val promptTokens: Int? = null,
    /** How long the first word, of reasoning or of the reply, took to arrive after the turn began, in seconds. */
    val firstWordSeconds: Double? = null,
) {
    /** Whether the server reported nothing at all. The time to the first word is the app's own measure, and is not kept by itself. */
    val isEmpty: Boolean get() = outputTokens == null && generationSeconds == null && promptTokens == null

    /**
     * These figures with those of a later call to the model in the same turn: a reply that stopped to search the web
     * is written over several calls. What was written and how long it took are summed; what the model was given to
     * read is the last call's, which holds all that went before it.
     */
    fun adding(later: ReplyStatistics): ReplyStatistics = ReplyStatistics(
        outputTokens = if (outputTokens == null) later.outputTokens else outputTokens + (later.outputTokens ?: 0),
        generationSeconds = if (generationSeconds == null) later.generationSeconds else generationSeconds + (later.generationSeconds ?: 0.0),
        promptTokens = later.promptTokens ?: promptTokens,
        firstWordSeconds = firstWordSeconds ?: later.firstWordSeconds,
    )

    /** The same figures with the time the first word took. */
    fun timed(firstWordSeconds: Double?): ReplyStatistics = copy(firstWordSeconds = firstWordSeconds)
}
