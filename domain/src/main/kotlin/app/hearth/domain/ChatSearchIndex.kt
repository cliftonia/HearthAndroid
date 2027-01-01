package app.hearth.domain

import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max

/** A chat found by a search, and the message in it that best answers the search, if a message does. */
data class ChatSearchResult(
    val conversationId: ConversationId,
    /** The best-matching message of the chat's thread on screen; `null` for a chat found by its title alone. */
    val match: ChatSearchMatch?,
    /** The tag of the chat that answers the search, as the chat spells it; `null` for a chat none of whose tags does. */
    val tag: String? = null,
)

/**
 * Which chats a search is made among: every chat, or those of one project, of one tag, or of both.
 *
 * The chats are read once for all of them ([ChatSearchIndex]) and narrowed as they are searched, so that looking at a
 * project or a tag, or letting it go, does not have them read again.
 */
data class ChatSearchScope(
    /** The project whose chats alone are wanted; `null` for every chat. */
    val projectId: ProjectId? = null,
    /** What tells the tag whose chats alone are wanted ([TagRule.key]); `null` for every chat. */
    val tagKey: String? = null,
) {
    /** Whether a chat is among those wanted. */
    internal fun holds(conversation: Conversation): Boolean =
        (projectId == null || conversation.projectId == projectId) && (tagKey == null || conversation.tags.any { TagRule.key(it) == tagKey })

    companion object {
        /** The chats of a project, of a tag in any spelling, or of both; `null` for either leaves it out. */
        fun of(projectId: ProjectId?, tag: String?) = ChatSearchScope(projectId, tag?.let(TagRule::key))
    }
}

/** The message that best answers a search in one chat: which it is, who wrote it, and the line of it to show. */
data class ChatSearchMatch(val messageId: MessageId, val role: MessageRole, val snippet: ChatSearchSnippet)

/**
 * Every chat's title, tags and messages, read once and kept in memory in a form a search is quick over.
 *
 * Each title, each chat's tags together and each message is a text of its own, scored against the words searched for
 * as [WordRanking] scores (BM25). A chat is ranked first by how many of the words it holds anywhere, then by its
 * title's score three times over, its tags' twice over and its best message's score added together, then by how
 * lately it was active. Not every word
 * need be there. A word matches any word that begins with it, whatever the case or accents ([ChatSearchWords]).
 * Chinese and Japanese typed as a run of characters must be in the chat as that run. When no chat is found that
 * way, the chats that hold what was typed as it stands are given, the most lately active first, so that part of
 * a word, a symbol or writing without spaces between words is found too.
 *
 * Only the thread on screen is read: versions of a chat that were set aside are not, so that a message found is
 * one the chat shows when it is opened. A message's reasoning, pictures and files are not read either.
 *
 * @param textBudget The most message text to read, in UTF-8 bytes.
 * @param isCancelled Asked before each chat is read; once it says so the reading is given up with a
 *   `CancellationException`, as when the chats have changed again and are being read anew.
 */
class ChatSearchIndex(
    private val conversations: List<Conversation>,
    textBudget: Int = TEXT_BUDGET,
    isCancelled: () -> Boolean = { false },
) {
    /** What a search has found in one chat. */
    private class Tally {
        /** The words of the search found in the chat, one bit for each. */
        var words = 0
        var titleScore = 0.0
        var tagScore = 0.0
        var bestScore = 0.0

        /** The place of the best-matching message; `null` while none has matched. */
        var bestMessage: Int? = null

        /** What the chat is ranked by: its title's score and its tags', each weighted, and its best message's. */
        val score: Double get() = TITLE_WEIGHT * titleScore + TAG_WEIGHT * tagScore + bestScore

        /** Takes in the score of one of the chat's texts. Of two messages that score alike, the earlier is the best. */
        fun note(score: Double, message: Int) {
            if (message == TITLE_PLACE) {
                titleScore = score
                return
            }
            if (message == TAGS_PLACE) {
                tagScore = score
                return
            }
            val best = bestMessage
            val isEarlier = best != null && score == bestScore && message < best
            if (best == null || score > bestScore || isEarlier) {
                bestScore = score
                bestMessage = message
            }
        }
    }

    // One text is a chat's title, its tags or one of its messages. For each, in the order they were read: its chat,
    // the message's place in the chat's thread (TITLE_PLACE for the title, TAGS_PLACE for the tags), and how many
    // words it holds.
    private val documentChats: IntArray
    private val documentMessages: IntArray
    private val documentLengths: IntArray

    /** Every word of every text, in order, so that the words beginning alike stand together. */
    private val vocabulary: Array<String>

    /** For each word of [vocabulary], the texts that hold it and how often each says it, a pair of numbers for each text. */
    private val postings: Array<IntArray>
    private val averageLength: Double

    init {
        val documents = Numbers()
        val lists = HashMap<String, Numbers>()
        var wordCount = 0L
        var room = textBudget.toLong()
        fun read(text: String, chat: Int, message: Int) {
            val words = ChatSearchWords.words(text)
            if (words.isEmpty()) return
            val document = documents.size / DOCUMENT_FIELDS
            for (word in words) lists.getOrPut(word) { Numbers() }.count(document)
            documents.add(chat, message, words.size)
            wordCount += words.size
        }
        // The most lately active chats are read first, so that they are the ones read in full if room runs out.
        for (chat in conversations.indices.sortedByDescending { conversations[it].updatedAt }) {
            if (isCancelled()) throw CancellationException("The chats changed while they were being read.")
            read(conversations[chat].title, chat, TITLE_PLACE)
            read(conversations[chat].tags.joinToString(" "), chat, TAGS_PLACE)
            conversations[chat].messages.forEachIndexed { place, message ->
                if (room <= 0 || message.text.isEmpty()) return@forEachIndexed
                val text = searched(message.text)
                room -= utf8Length(text)
                read(text, chat, place)
            }
        }
        val count = documents.size / DOCUMENT_FIELDS
        documentChats = IntArray(count) { documents[it * DOCUMENT_FIELDS] }
        documentMessages = IntArray(count) { documents[it * DOCUMENT_FIELDS + 1] }
        documentLengths = IntArray(count) { documents[it * DOCUMENT_FIELDS + 2] }
        vocabulary = lists.keys.sorted().toTypedArray()
        postings = Array(vocabulary.size) { lists.getValue(vocabulary[it]).toArray() }
        averageLength = max(wordCount.toDouble() / max(count, 1), 1.0)
    }

    // Searching

    /**
     * The chats that answer the query, best first, each with its best-matching message: those that hold any of
     * its words, or failing any, those that hold it as it was typed. Nothing for a query with nothing in it.
     *
     * @param scope The project or the tag whose chats alone are wanted; every chat when left out.
     * @param isCancelled Asked from time to time while the chats are gone through one by one; the search stops
     *   with what it has once it says so.
     */
    fun results(
        query: String,
        scope: ChatSearchScope = ChatSearchScope(),
        limit: Int = RESULT_LIMIT,
        isCancelled: () -> Boolean = { false },
    ): List<ChatSearchResult> = rankedResults(query, scope, limit).ifEmpty { containingResults(query, scope, limit, isCancelled) }

    /** The chats that hold any of the words of the query, best first. */
    private fun rankedResults(query: String, scope: ChatSearchScope, limit: Int): List<ChatSearchResult> {
        val terms = ChatSearchWords.terms(query, TERM_LIMIT)
        val runs = ChatSearchWords.unspacedRuns(query)
        val scores = HashMap<Int, Double>()
        val tallies = HashMap<Int, Tally>()
        // Each text's score is summed in the order of the words, so that it is the same wherever it is worked out.
        terms.forEachIndexed { place, term ->
            val counts = occurrences(term)
            val rarity = WordRanking.rarity(counts.size, documentChats.size)
            for ((document, count) in counts) {
                val score = WordRanking.score(count, documentLengths[document], averageLength, rarity)
                scores[document] = (scores[document] ?: 0.0) + score
                val tally = tallies.getOrPut(documentChats[document]) { Tally() }
                tally.words = tally.words or (1 shl place)
            }
        }
        for ((document, score) in scores) tallies[documentChats[document]]?.note(score, documentMessages[document])
        return tallies.entries
            .filter { scope.holds(conversations[it.key]) }
            .sortedWith(order)
            .asSequence()
            .filter { holds(runs, conversations[it.key]) }
            .take(limit)
            .map { result(it.value, conversations[it.key], terms, runs) }
            .toList()
    }

    /**
     * The chats whose title or thread on screen holds the query as it was typed, whatever the case or accents, or
     * one of whose tags begins with it, the most lately active first, each with the first of its messages that
     * holds it and the tag that begins with it, where there is either. White space counts as it does in the line
     * shown: any run of spaces and line breaks, typed or in the chat, is one space, so words typed a space apart are
     * found a line apart. Of a message, the part the words are read from is looked at.
     */
    private fun containingResults(query: String, scope: ChatSearchScope, limit: Int, isCancelled: () -> Boolean): List<ChatSearchResult> {
        val needle = query.collapsingWhitespace
        val wanted = ChatSearchWords.folded(needle)
        val results = mutableListOf<ChatSearchResult>()
        if (wanted.isEmpty()) return results
        val latestFirst = conversations.sortedWith(compareByDescending<Conversation> { it.updatedAt }.thenBy { it.id.raw.uppercase() })
        for (conversation in latestFirst) {
            if (!scope.holds(conversation)) continue
            if (results.size >= limit || isCancelled()) break
            val tag = conversation.tags.firstOrNull { ChatSearchWords.folded(it).startsWith(wanted) }
            // A message that holds what was typed is given even where a tag begins with it: it can be jumped to.
            val message = conversation.messages.firstOrNull { holdsTyped(wanted, searched(it.text)) }
            if (message != null) {
                val match = ChatSearchMatch(message.id, message.role, ChatSearchSnippet.containing(searched(message.text), needle))
                results += ChatSearchResult(conversation.id, match, tag)
            } else if (tag != null) {
                results += ChatSearchResult(conversation.id, null, tag)
            } else if (holdsTyped(wanted, conversation.title)) {
                results += ChatSearchResult(conversation.id, null)
            }
        }
        return results
    }

    /** Whether a chat holds every one of the given runs of characters, each in its title, in a tag or in a message. */
    private fun holds(runs: List<String>, conversation: Conversation): Boolean = runs.all { run ->
        holds(run, conversation.title) || conversation.tags.any { holds(run, it) } || conversation.messages.any { holds(run, searched(it.text)) }
    }

    /** How often each text says a word that answers the given word of the search. */
    private fun occurrences(term: String): Map<Int, Int> {
        val counts = HashMap<Int, Int>()
        // The first word of the vocabulary that does not come before the term: those that begin with it follow on.
        var place = vocabulary.binarySearch(term).let { if (it < 0) -it - 1 else it }
        while (place < vocabulary.size && ChatSearchWords.matches(vocabulary[place], term)) {
            val list = postings[place]
            for (entry in list.indices step 2) counts[list[entry]] = (counts[list[entry]] ?: 0) + list[entry + 1]
            place += 1
        }
        return counts
    }

    /**
     * The order chats are listed in: the one with more of the words first, then the better score, then the more
     * lately active, and last the identifier, so that every device lists alike.
     */
    private val order: Comparator<Map.Entry<Int, Tally>> =
        compareByDescending<Map.Entry<Int, Tally>> { it.value.words.countOneBits() }
            .thenByDescending { it.value.score }
            .thenByDescending { conversations[it.key].updatedAt }
            // In capitals, as the iPhone app writes an identifier.
            .thenBy { conversations[it.key].id.raw.uppercase() }

    /**
     * A chat that was found, with the message to show for it: the best-matching one, or, where runs of characters
     * were typed and that message does not hold them, the first that does. A chat found by a tag is given with the
     * first of its tags that holds a word of the search.
     */
    private fun result(tally: Tally, conversation: Conversation, terms: List<String>, runs: List<String>): ChatSearchResult {
        val holdsRuns = { message: Message -> runs.all { holds(it, searched(message.text)) } }
        val best = tally.bestMessage?.let { conversation.messages[it] }
        val message = if (best == null || holdsRuns(best)) best else conversation.messages.firstOrNull(holdsRuns)
        val match = message?.let { ChatSearchMatch(it.id, it.role, ChatSearchSnippet.matching(searched(it.text), terms)) }
        val tag = if (tally.tagScore > 0) conversation.tags.firstOrNull { holdsTerm(it, terms) } else null
        return ChatSearchResult(conversation.id, match, tag)
    }

    /** Whole numbers gathered one after another while the chats are read, without an object for each. */
    private class Numbers {
        private var values = IntArray(4)
        var size = 0
            private set

        operator fun get(place: Int): Int = values[place]

        fun add(vararg numbers: Int) {
            if (size + numbers.size > values.size) values = values.copyOf(max(values.size * 2, size + numbers.size))
            numbers.copyInto(values, size)
            size += numbers.size
        }

        /** Counts one more saying of a word in a text: the texts are read in order, so the text is the last one noted, or a new one. */
        fun count(document: Int) {
            if (size > 0 && values[size - 2] == document) values[size - 1] += 1 else add(document, 1)
        }

        fun toArray(): IntArray = values.copyOf(size)
    }

    companion object {
        /** How much more a word in a chat's title counts than one in a message. */
        internal const val TITLE_WEIGHT = 3.0

        /** How much more a word in one of a chat's tags counts than one in a message: less than one in its title. */
        internal const val TAG_WEIGHT = 2.0

        /** The most of one message that is read, in characters; what follows in a longer one is not searched. */
        internal const val MESSAGE_LIMIT = MarkdownPlainText.MAXIMUM_LENGTH

        /**
         * The most message text read in all, in UTF-8 bytes, the most lately active chats first. Chats beyond it
         * are found by their titles alone.
         */
        const val TEXT_BUDGET = 16_000_000

        /** The most words of a search that are gone by; any more are left out. */
        internal const val TERM_LIMIT = 8

        /** The most chats a search gives. */
        const val RESULT_LIMIT = 100

        private const val TITLE_PLACE = -1
        private const val TAGS_PLACE = -2

        /** How many numbers are kept for each text while the chats are read. */
        private const val DOCUMENT_FIELDS = 3

        /**
         * The part of a message that is searched: all of it, or the beginning of a very long one. Whole characters
         * are counted, so one that takes two UTF-16 units is never cut in half.
         */
        internal fun searched(text: String): String = text.firstCodePoints(MESSAGE_LIMIT)

        /** Whether a tag holds a word that answers one of the words of the search. */
        private fun holdsTerm(tag: String, terms: List<String>): Boolean =
            ChatSearchWords.words(tag).any { word -> terms.any { ChatSearchWords.matches(word, it) } }

        /** Whether a text holds the given characters, themselves already written as they are compared. */
        private fun holds(wanted: String, text: String): Boolean = ChatSearchWords.folded(text).contains(wanted)

        /**
         * Whether a text holds what was typed, its white space made single spaces first as that of what was typed
         * was ([collapsingWhitespace]), and then written as it is compared.
         */
        private fun holdsTyped(wanted: String, text: String): Boolean = holds(wanted, text.collapsingWhitespace)

        /** How many bytes a text takes as UTF-8, without writing it out. */
        private fun utf8Length(text: String): Int {
            var length = 0
            var index = 0
            while (index < text.length) {
                val point = text.codePointAt(index)
                length += when {
                    point < 0x80 -> 1
                    point < 0x800 -> 2
                    point < 0x10000 -> 3
                    else -> 4
                }
                index += Character.charCount(point)
            }
            return length
        }
    }
}
