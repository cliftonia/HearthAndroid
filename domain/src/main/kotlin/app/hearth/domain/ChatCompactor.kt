package app.hearth.domain

/**
 * What is to be done about a chat that has grown long: which of its messages are condensed into a summary, and the
 * message the chat is sent from afterwards.
 */
data class CompactionPlan(
    /** The messages to summarise, oldest first: everything now sent that comes before the first kept message. */
    val summarised: List<Message>,
    /** The summary already standing before those messages, which the new one takes the place of; `null` for none. */
    val previousSummary: String?,
    /** The first message still sent word for word, which is to carry the new summary. */
    val firstKeptId: MessageId,
)

/** The summary standing over a chat, if any, and the messages still sent to the model. */
data class SentHistory(val summary: String?, val messages: List<Message>)

/**
 * Decides how much of a long chat the model is still sent, and when its older turns are due to be summarised.
 *
 * A chat sent whole asks the server for a larger and larger size as it grows, which makes a local server slow and a
 * cloud plan costly. So once a chat is long its older turns are condensed into a summary, kept on the first message
 * still sent word for word (`Message.contextSummary`), and later requests carry that summary and the messages from
 * there on. The saved chat itself is never shortened.
 */
object ChatCompactor {
    /** The most tokens of conversation sent before the older turns are summarised, whatever the model could take. */
    const val MAXIMUM_TOKENS = 24_000

    /** The most tokens of recent conversation kept word for word when the rest is summarised. */
    const val MAXIMUM_TAIL_TOKENS = 8000

    /** How much is sent before summarising: [MAXIMUM_TOKENS], or three quarters of what the model can take in when that is known and is less. */
    fun threshold(limit: Int?): Int = if (limit == null) MAXIMUM_TOKENS else minOf(MAXIMUM_TOKENS, limit * 3 / 4)

    /**
     * The summary standing over the chat and the messages still sent: those from the last message that carries a
     * summary onwards, or all of them when none does.
     */
    fun sent(history: List<Message>): SentHistory {
        val index = history.indexOfLast { it.contextSummary != null }
        return if (index < 0) SentHistory(null, history) else SentHistory(history[index].contextSummary, history.drop(index))
    }

    /** The message whose summary is in use, above which the chat says that earlier messages are summarised. */
    fun checkpointId(history: List<Message>): MessageId? = history.lastOrNull { it.contextSummary != null }?.id

    /**
     * What to summarise now; `null` when the chat is short enough as it stands, or nothing older than its recent
     * turns is left to summarise.
     *
     * The recent turns kept are the newest messages that fit [MAXIMUM_TAIL_TOKENS], or a third of the threshold where
     * a small model makes that less, and always the last message of the user's and whatever follows it. They begin
     * with a message of the user's, so that no question is parted from its reply.
     *
     * What is summarised in one request is bounded too ([maximumSummarisedTokens]), since a server drops the start of
     * a request larger than its model takes and the summary would then be kept as though it covered it all. A chat
     * that is already many times too long, as an imported one can be, is summarised a piece at a time: the checkpoint
     * is set where the piece ends, and each later reply summarises the next piece with the summary so far.
     *
     * @param limit The most tokens the chat's model can take in; `null` when it is not known.
     * @param estimate Roughly how many tokens a message takes up when sent.
     * @param writerLimit The most tokens the model that writes the summary can take in, where it is another model
     *   than the chat's; `null` when it is the same or not known. One request is cut to the smaller of the two.
     */
    fun plan(history: List<Message>, limit: Int?, estimate: (Message) -> Int, writerLimit: Int? = null): CompactionPlan? {
        val (summary, messages) = sent(history)
        val sizes = messages.map(estimate)
        val threshold = threshold(limit)
        val summaryTokens = ContextRoom.tokens(characters = summary?.length ?: 0)
        val lastAsked = messages.indexOfLast { it.role == MessageRole.USER }
        if (summaryTokens + sizes.sum() <= threshold || lastAsked < 0) return null
        var cut = messages.size
        var kept = 0
        while (cut > 0 && (cut > lastAsked || kept + sizes[cut - 1] <= minOf(MAXIMUM_TAIL_TOKENS, threshold / 3))) {
            cut -= 1
            kept += sizes[cut]
        }
        // The cut never lies beyond the user's last message, so there is always one of theirs to begin on.
        val first = (cut until messages.size).firstOrNull { messages[it].role == MessageRole.USER } ?: return null
        if (first <= 0) return null
        // The span ends at the last of the user's messages before which it still fits; failing any, at the first.
        val budget = requestBudget(limit, writerLimit)
        var end = first
        var spanned = summaryTokens + sizes.take(first).sum()
        while (spanned > budget) {
            val earlier = (0 until end).lastOrNull { messages[it].role == MessageRole.USER } ?: break
            if (earlier <= 0) break
            spanned -= sizes.subList(earlier, end).sum()
            end = earlier
        }
        return CompactionPlan(summarised = messages.take(end), previousSummary = summary, firstKeptId = messages[end].id)
    }

    /** What one request for a summary carries when another model may write it: the smaller of what each can read. */
    private fun requestBudget(limit: Int?, writerLimit: Int?): Int =
        if (writerLimit == null) maximumSummarisedTokens(limit) else minOf(maximumSummarisedTokens(limit), maximumSummarisedTokens(writerLimit))

    /**
     * The most tokens of conversation, the standing summary among them, that one request for a summary carries: half
     * of what the model can take in, which leaves room for the request's own words and the summary written, or
     * [MAXIMUM_TOKENS] when that is not known.
     */
    fun maximumSummarisedTokens(limit: Int?): Int = limit?.let { it / 2 } ?: MAXIMUM_TOKENS
}
