package app.hearth.domain

import java.net.ConnectException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * A chat server that makes vectors without a network, and the file an index is kept in, for the tests of searching
 * by meaning. A text's vector says what it is about: how often it speaks of travel, how often of money, and whether
 * of neither.
 */
internal class MeaningHarness {
    /** What a server that answers, and refuses what it was sent, throws: not a failure of the connection. */
    class Refused : Exception()

    private val lock = Any()
    private val askedTexts = mutableListOf<List<String>>()
    private val askedModels = mutableListOf<String>()
    private val askedAddresses = mutableListOf<String>()

    /** Keeps the held model's requests waiting until a test lets them go, whether or not they were cancelled meanwhile. */
    val gate = CompletableDeferred<Unit>()

    /** How many requests were made, those the server did not answer among them. */
    val attemptCount = AtomicInteger()

    /** How many requests have come to the gate. */
    val arrivalCount = AtomicInteger()

    /** The index's file as last written; `null` when there is none. */
    @Volatile var file: ByteArray? = null

    /** The file of the passages' index as last written; `null` when there is none. */
    @Volatile var passagesFile: ByteArray? = null

    /** How many times the passages' file was written. */
    val passageSaveCount = AtomicInteger()
    val deleteCount = AtomicInteger()

    /** Whether the server answers. */
    @Volatile var isOff = false

    /** A text the server refuses any request that holds. */
    @Volatile var refusedText: String? = null

    /** The model whose requests wait at the gate; `null` when none does. */
    @Volatile var heldModel: String? = null

    /** How many numbers a vector has. */
    @Volatile var length = 3

    /** The texts sent, one list for each request. */
    val asked: List<List<String>> get() = synchronized(lock) { askedTexts.toList() }

    /** The model each request was sent to. */
    val models: List<String> get() = synchronized(lock) { askedModels.toList() }

    /** The address each request was sent to. */
    val addresses: List<String> get() = synchronized(lock) { askedAddresses.toList() }

    /** Every text sent so far, in order. */
    val texts: List<String> get() = asked.flatten()

    /** The index as its file holds it. */
    val savedIndex: MeaningIndex? get() = file?.let(::meaningIndex)

    /** The index of passages as its file holds it. */
    val savedPassages: PassageIndex? get() = passagesFile?.let(::passageIndex)

    val provider = MeaningSearchDataProvider(
        embed = { baseUrl, model, texts ->
            attemptCount.incrementAndGet()
            if (isOff) throw ConnectException("made-up server is off")
            synchronized(lock) {
                askedTexts += texts
                askedModels += model
                askedAddresses += baseUrl
            }
            if (refusedText in texts) throw Refused()
            val answer = texts.map { vector(it, length) }
            if (heldModel == model) {
                arrivalCount.incrementAndGet()
                withContext(NonCancellable) { gate.await() }
            }
            answer
        },
        fetchModels = { listOf(TARGET.model) },
        load = { file },
        save = { file = it },
        delete = {
            file = null
            passagesFile = null
            deleteCount.incrementAndGet()
        },
        loadPassages = { passagesFile },
        savePassages = {
            passagesFile = it
            passageSaveCount.incrementAndGet()
        },
    )

    companion object {
        val TARGET = MeaningSearchInteractor.Target("https://made-up-server.example", "made-up-embedder")
        const val MOMENT = 1_800_000_000_000L
        private val travelWords = setOf("holiday", "travel", "summer")
        private val moneyWords = setOf("tax", "invoice", "budget")
        private val notLetters = Regex("[^\\p{L}]+")

        /** What a text is about, as a vector. */
        fun vector(text: String, length: Int): FloatArray {
            val words = text.lowercase().split(notLetters)
            val travel = words.count { it in travelWords }.toFloat()
            val money = words.count { it in moneyWords }.toFloat()
            return floatArrayOf(travel, money, if (travel + money == 0f) 1f else 0f) + FloatArray(length - 3)
        }

        /** A chat with the given title and messages, the user's and the app's by turns. */
        fun chat(title: String, texts: List<String>, isPrivate: Boolean = false, projectId: ProjectId? = null): Conversation {
            val messages = texts.mapIndexed { place, text -> Message(role = if (place % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT, text = text) }
            return Conversation(title = title, messages = messages, isPrivate = isPrivate, projectId = projectId, createdAt = MOMENT, updatedAt = MOMENT)
        }

        /** A reference file with the given passages, each on lines of its own and too long to share a passage with the next. */
        fun file(name: String, vararg passages: String): AttachedDocument =
            AttachedDocument(name = name, text = passages.joinToString("\n") { it + " " + "filler ".repeat(120).trim() })

        /** What the index of passages keeps of a file, by the file's own identifier. */
        fun PassageIndex.file(document: AttachedDocument): PassageIndex.File? = files[MeaningIndex.key(document.id)]

        /** What the index keeps of a chat, by the chat's own identifier. */
        fun MeaningIndex.chat(conversation: Conversation): MeaningIndex.Chat? = chats[MeaningIndex.key(conversation.id.raw)]

        /** The messages' identifiers as the index knows them. */
        fun Conversation.messageKeys() = messages.mapNotNull { MeaningIndex.key(it.id.raw) }
    }
}
