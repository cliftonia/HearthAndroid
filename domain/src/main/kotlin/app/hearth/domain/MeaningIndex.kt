package app.hearth.domain

import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/** How much of the chats has been read into the index of meanings. */
data class MeaningIndexProgress(
    /** The messages read so far. */
    val read: Int,
    /** The messages there are to read, those already read among them. */
    val total: Int,
)

/** A message whose meaning is close to what was searched for. */
internal data class MeaningHit(
    val conversationId: UUID,
    val messageId: UUID,
    /** How close, from -1 to 1: the cosine of the angle between the two vectors. */
    val score: Float,
)

/**
 * What the messages of the chats mean, as the vectors an embedding model made of them, for finding the chats that
 * are about what was typed even when they share no word with it.
 *
 * One vector stands for each message of a chat's thread on screen. A vector is brought to length one and kept as
 * one signed byte for each of its numbers, so that how alike two are is a sum of products and a thousand messages
 * take under a megabyte. None of a chat's words are kept: only vectors, identifiers and, for each message, a
 * number that says whether its words have changed since its vector was made.
 *
 * Chats and messages are known here by their identifiers as the sixteen bytes the file keeps ([key]), so that one
 * written in capitals, as the iPhone app writes them, is the same chat when the file is read back. It is not safe
 * to use from two threads at once: [MeaningSearchInteractor] keeps it to one.
 *
 * @param model The embedding model the vectors were made with, by the server's name for it.
 * @param server What the address of the chat server the vectors were made on comes to ([fingerprint]): never the
 *   address itself, which is not kept here or in the file.
 */
internal class MeaningIndex(val model: String, val server: Long = 0, dimension: Int = 0, chats: Map<UUID, Chat> = emptyMap()) {
    /** What was read of one chat. */
    class Chat(
        /** The chat's stamp when it was read; a chat stamped otherwise since is read again. */
        val modifiedAt: Long,
        /** The messages read, in the thread's order. */
        val messageIds: List<UUID>,
        /** What each message's words came to ([fingerprint]), so that a message unchanged is not sent again. */
        val fingerprints: LongArray,
        /** The messages' vectors one after another, each of the index's length. */
        val vectors: ByteArray,
    )

    /** How many numbers a vector has; 0 until the first chat is read. */
    var dimension: Int = dimension
        private set

    private val kept = LinkedHashMap(chats)

    /** What was read, chat by chat. */
    val chats: Map<UUID, Chat> get() = kept

    /** How many messages have been read. */
    val messageCount: Int get() = kept.values.sumOf { it.messageIds.size }

    /**
     * Whether the vectors were made by the given model on the server at the given address. The same name on another
     * server may be another model, so an index made elsewhere is not one to add to or to search.
     */
    fun isMadeBy(model: String, baseUrl: String): Boolean = this.model == model && server == fingerprint(baseUrl)

    /**
     * Takes in what was read of a chat, in place of whatever was kept of it. The first vectors taken in settle how
     * long a vector is; a chat whose vectors are of another length is not taken in, and `false` is given. A chat
     * with nothing in it to read is kept as read, and settles nothing.
     */
    fun set(chat: Chat, id: UUID, vectorLength: Int): Boolean {
        if (chat.fingerprints.size != chat.messageIds.size) return false
        if (chat.messageIds.isNotEmpty()) {
            val isWhole = vectorLength > 0 && chat.vectors.size == chat.messageIds.size * vectorLength
            if (!isWhole || (dimension != 0 && dimension != vectorLength)) return false
            dimension = vectorLength
        }
        kept[id] = chat
        return true
    }

    /** Lets go of every chat but those given, and says whether any went. */
    fun keepOnly(ids: Set<UUID>): Boolean = kept.keys.retainAll(ids)

    /** Lets go of one chat, and says whether it was kept. */
    fun remove(id: UUID): Boolean = kept.remove(id) != null

    /** The vector kept for a message, if its words are still what they were when it was made. */
    fun vector(messageId: UUID, fingerprint: Long, chatId: UUID): ByteArray? {
        val chat = kept[chatId] ?: return null
        val place = chat.messageIds.indexOf(messageId)
        if (place < 0 || chat.fingerprints[place] != fingerprint) return null
        return chat.vectors.copyOfRange(place * dimension, (place + 1) * dimension)
    }

    /**
     * The message nearest in meaning to the given vector in each of the given chats, nearest first, leaving out
     * those that do not stand out from the rest ([cut]). Nothing for a vector of another length than the index's.
     */
    fun nearest(query: FloatArray, among: Collection<UUID>, limit: Int = RESULT_LIMIT): List<MeaningHit> {
        val unit = (if (dimension > 0 && query.size == dimension) unit(query) else null) ?: return emptyList()
        // Every chat read is scored, not only those asked about: the rest are what a hit is measured against, and
        // the few chats of one project, or those the words did not find, may all be about what was typed.
        val wanted = among.toSet()
        val hits = mutableListOf<MeaningHit>()
        // Every score is counted, for the mean the cut is worked out from.
        var sum = 0.0
        var count = 0
        for ((id, chat) in kept) {
            if (chat.messageIds.isEmpty()) continue
            var best = Float.NEGATIVE_INFINITY
            var place = 0
            for (row in chat.messageIds.indices) {
                val score = score(unit, chat.vectors, row * dimension)
                sum += score
                // Of two messages that score alike, the earlier is the nearest.
                if (score > best) {
                    best = score
                    place = row
                }
            }
            count += chat.messageIds.size
            if (id in wanted) hits += MeaningHit(id, chat.messageIds[place], best)
        }
        val cut = cut(count, sum)
        // Chats that score alike are listed by their identifiers, so that the order is the same each time.
        return hits.filter { it.score > cut }
            .sortedWith(compareByDescending<MeaningHit> { it.score }.thenBy { it.conversationId.toString() })
            .take(limit)
    }

    companion object {
        /** The most of a message that is read, in characters, once its Markdown is taken out. */
        const val TEXT_LIMIT = 2_000

        /** The fewest characters a message must have to be read: "Thanks!" means too little to be found by. */
        const val MINIMUM_LENGTH = 10

        /**
         * How far above the rest a message must stand to count as found: this much over the mean of how alike every
         * message looked at is to what was typed. Models differ in how alike they find any two texts, so a cut
         * measured against the rest holds for all of them where one fixed number does not. This and the three
         * numbers after it are the iPhone app's, chosen there by trial against a real server: what was meant stood
         * 0.12 or more above the mean, and what only happened to be nearest stood under 0.11. A multiple of the
         * scores' spread was tried and given up: a long chat on the subject widens the spread until nothing is
         * found, and where nothing is alike the spread is so narrow that anything is.
         */
        const val MARGIN = 0.12f

        /** What a message must better as well, however far above the rest it stands. */
        const val LOW_FLOOR = 0.3f

        /** The fewest messages a mean is worked out for: fewer may all be about what was typed. */
        const val FEW_MESSAGES = 20

        /** What a message must better where there are too few to measure it against. */
        const val FEW_MESSAGES_FLOOR = 0.5f

        /**
         * The stamp of a chat whose reading was broken off: never a chat's own, so the chat is read again, when the
         * vectors already made for it are kept.
         */
        const val UNFINISHED_STAMP = Long.MIN_VALUE

        /** The most chats a search gives. */
        const val RESULT_LIMIT = 20

        /** What a number of a vector of length one is multiplied by to be kept as a byte. */
        private const val SCALE = 127f

        /** Where FNV-1a begins, and what it multiplies by, for a number of 64 bits. */

        /** How long an identifier is as text: thirty-two digits and four dashes. */
        private const val IDENTIFIER_LENGTH = 36

        /**
         * An identifier as the index knows it; `null` for one that is not a UUID, whose chat or message is not read.
         * Every identifier the apps make is one.
         */
        fun key(raw: String): UUID? = if (raw.length != IDENTIFIER_LENGTH) null else runCatching { UUID.fromString(raw) }.getOrNull()

        /**
         * What is read of a message: its words without Markdown's marks on one line, cut to [TEXT_LIMIT]; `null` for
         * a message with too little in it. Characters are counted whole, so that none is cut in half.
         */
        fun text(message: Message): String? {
            val line = MarkdownPlainText.plain(ChatSearchIndex.searched(message.text)).collapsingWhitespace
            return if (line.codePointCount(0, line.length) < MINIMUM_LENGTH) null else line.firstCodePoints(TEXT_LIMIT)
        }

        /** Whether a message is likely to be read, told without reading it: for counting the messages still to read. */
        fun isLikelyRead(message: Message): Boolean =
            // No text takes fewer bytes than it has UTF-16 units, so most are passed without being counted.
            message.text.length >= MINIMUM_LENGTH || message.text.toByteArray(Charsets.UTF_8).size >= MINIMUM_LENGTH

        /** A number that is the same for the same words on every launch (FNV-1a over their UTF-8), which `hashCode` need not be. */
        fun fingerprint(text: String): Long = Utf8Fingerprint.of(text)

        /**
         * A vector as it is kept: brought to length one, each number as a byte. `null` for one with no length or with
         * something in it that is not a number.
         */
        fun stored(vector: FloatArray): ByteArray? = unit(vector)?.let { unit -> ByteArray(unit.size) { rounded(unit[it] * SCALE).toInt().toByte() } }

        /** The vector brought to length one; `null` for one with no length or with something in it that is not a number. */
        internal fun unit(vector: FloatArray): FloatArray? {
            var squares = 0f
            for (number in vector) squares += number * number
            val length = sqrt(squares)
            if (!length.isFinite() || length <= 0f) return null
            return FloatArray(vector.size) { vector[it] / length }
        }

        /** How alike the query, of length one, is to the vector kept from [start] on: the cosine of the angle between them. */
        internal fun score(unit: FloatArray, vectors: ByteArray, start: Int): Float {
            var sum = 0f
            for (place in unit.indices) sum += unit[place] * vectors[start + place]
            return sum / SCALE
        }

        /** The nearest whole number, a half going away from zero, as the iPhone app rounds. */
        private fun rounded(number: Float): Float = if (number >= 0) floor(number + 0.5f) else ceil(number - 0.5f)

        /**
         * What a message's score must better to count as found, given how many scores there were and what they add
         * up to: [MARGIN] above their mean and never less than [LOW_FLOOR], or [FEW_MESSAGES_FLOOR] alone where there
         * are fewer than [FEW_MESSAGES].
         */
        fun cut(count: Int, sum: Double): Float = if (count < FEW_MESSAGES) FEW_MESSAGES_FLOOR else max((sum / count).toFloat() + MARGIN, LOW_FLOOR)
    }
}
