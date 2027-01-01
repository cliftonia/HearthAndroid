package app.hearth.domain

import java.util.UUID

/** A passage of a reference file whose meaning is close to what was asked. */
internal data class PassageHit(
    val documentId: UUID,
    /** Where the passage stands among the file's passages, counting from zero. */
    val place: Int,
    /** How close, from -1 to 1: the cosine of the angle between the two vectors. */
    val score: Float,
)

/**
 * What the passages of the projects' reference files mean, as the vectors an embedding model made of them, for giving
 * a chat the passages nearest in meaning to its question when the files are too long to give whole.
 *
 * It is the chats' index ([MeaningIndex]) over again for files: the same vectors of length one kept as bytes, the same
 * fingerprint, and no words at all. A file is cut into passages by [PassageFinder], and its passages are read from the
 * first on, so what is kept of a file is how many passages it has and the vectors of those read so far. Like the
 * chats' index it is not safe to use from two threads at once: [MeaningSearchInteractor] keeps it to one.
 *
 * @param model The embedding model the vectors were made with, by the server's name for it.
 * @param server What the address of the chat server the vectors were made on comes to, as the chats' index keeps it.
 *   Never the address itself.
 */
internal class PassageIndex(val model: String, val server: Long, dimension: Int = 0, files: Map<UUID, File> = emptyMap()) {
    /** What was read of one file. */
    class File(
        /** What the file's text came to when it was read; a file whose text comes to something else since is read again. */
        val fingerprint: Long,
        /** How many passages the text is cut into. */
        val passageCount: Int,
        /**
         * The vectors of the passages read so far, from the first, one after another, each of the index's length. A
         * passage nothing could be made of has a vector of zeros, which is like nothing. There may be room after
         * them for those still to be read ([length]), so that a file being read is not copied whole at each step.
         */
        val vectors: ByteArray,
        /** How many bytes of [vectors] are vectors read; what follows them is room, and is never looked at. */
        val length: Int = vectors.size,
    )

    /** How many numbers a vector has; 0 until the first passage is read. */
    var dimension: Int = dimension
        private set

    private val kept = LinkedHashMap(files)

    /** What was read, file by file. */
    val files: Map<UUID, File> get() = kept

    /** Whether the vectors were made by the given model on the chat server at the given address. */
    fun isMadeBy(model: String, baseUrl: String): Boolean = this.model == model && server == MeaningIndex.fingerprint(baseUrl)

    /** How many passages of a file have been read, if its text still comes to the given fingerprint; none otherwise. */
    fun readCount(id: UUID, fingerprint: Long): Int {
        val file = kept[id]?.takeIf { it.fingerprint == fingerprint } ?: return 0
        return if (dimension > 0) file.length / dimension else 0
    }

    /** Whether every passage of a file has been read, as its text stands. */
    fun isWhole(id: UUID, fingerprint: Long): Boolean {
        val file = kept[id]?.takeIf { it.fingerprint == fingerprint } ?: return false
        return file.length.toLong() == file.passageCount.toLong() * dimension && (dimension > 0 || file.passageCount == 0)
    }

    /**
     * Takes in what was read of a file, in place of whatever was kept of it. The first vectors taken in settle how
     * long a vector is; a file whose vectors are of another length is not taken in, and `false` is given.
     */
    fun set(file: File, id: UUID, vectorLength: Int): Boolean {
        if (file.length > 0) {
            val isWhole = vectorLength > 0 && file.length % vectorLength == 0 && file.length / vectorLength <= file.passageCount
            if (!isWhole || (dimension != 0 && dimension != vectorLength)) return false
            dimension = vectorLength
        }
        kept[id] = file
        return true
    }

    /** Lets go of every file but those given, and says whether any went. */
    fun keepOnly(ids: Set<UUID>): Boolean = kept.keys.retainAll(ids)

    /** Lets go of one file, and says whether it was kept. */
    fun remove(id: UUID): Boolean = kept.remove(id) != null

    /**
     * The passages of the given files nearest in meaning to the given vector, nearest first, leaving out those at or
     * under [SCORE_FLOOR]. Nothing for a vector of another length than the index's.
     */
    fun nearest(query: FloatArray, among: Collection<UUID>, limit: Int = CANDIDATE_LIMIT): List<PassageHit> {
        val unit = (if (dimension > 0 && query.size == dimension) MeaningIndex.unit(query) else null) ?: return emptyList()
        val hits = mutableListOf<PassageHit>()
        for (id in among.toSet()) {
            val file = kept[id] ?: continue
            for (place in 0 until file.length / dimension) {
                val score = MeaningIndex.score(unit, file.vectors, place * dimension)
                if (score > SCORE_FLOOR) hits += PassageHit(id, place, score)
            }
        }
        // Passages that score alike are ordered by their file and place, so that the order is the same each time.
        return hits.sortedWith(compareByDescending<PassageHit> { it.score }.thenBy { it.documentId.toString() }.thenBy { it.place }).take(limit)
    }

    companion object {
        // How passages are chosen for a question. These are the iPhone app's first values, reasoned from the trials
        // made for the chats' index and not yet tried against a real server with real books: they are kept together
        // here to be changed by trial.

        /**
         * The most passages looked at for one question, nearest first, before they are fitted to the prompt's
         * allowance: four times what the allowance holds of whole passages, so that the share kept for each file
         * still leaves enough to fill it.
         */
        const val CANDIDATE_LIMIT = 4 * PromptBuilder.MAXIMUM_PROJECT_DOCUMENTS_LENGTH / PassageFinder.PASSAGE_LENGTH

        /**
         * What a passage must better to be given at all. It is low, and fixed: the nearest passages are taken in
         * order, not measured against the rest as chats are, since among the pages of one book every passage is
         * somewhat alike and the mean says little.
         */
        const val SCORE_FLOOR = 0.15f

        /** One file may fill at most the allowance divided by this while other files have passages to give: half. */
        const val SHARE_DIVISOR = 2

        /**
         * Fits passages to an allowance of characters, taking them in the order given, nearest first. A passage too
         * long for the room left is passed over for a shorter one that fits. While more than one file has passages
         * to give, no file fills more than its share of the allowance; room still left once every passage has been
         * weighed so is then given to those passed over for their file's share, in the same order.
         *
         * @return The passages chosen, in the order they were chosen.
         */
        fun fit(passages: List<DocumentPassage>, allowance: Int): List<DocumentPassage> {
            val share = if (passages.distinctBy { it.documentId }.size > 1) allowance / SHARE_DIVISOR else allowance
            val chosen = mutableListOf<DocumentPassage>()
            val passedOver = mutableListOf<DocumentPassage>()
            val used = mutableMapOf<String, Int>()
            var room = allowance
            for (passage in passages) {
                val length = passage.text.length
                if (length > room) continue
                if ((used[passage.documentId] ?: 0) + length > share) {
                    passedOver += passage
                    continue
                }
                chosen += passage
                room -= length
                used[passage.documentId] = (used[passage.documentId] ?: 0) + length
            }
            for (passage in passedOver) {
                if (passage.text.length > room) continue
                chosen += passage
                room -= passage.text.length
            }
            return chosen
        }
    }
}
