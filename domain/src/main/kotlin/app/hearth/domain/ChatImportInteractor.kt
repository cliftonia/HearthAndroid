package app.hearth.domain

import app.hearth.data.ChatGptExport
import java.io.IOException
import java.io.InputStream
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

/** Why chats could not be brought in from a file. */
enum class ChatImportErrorKind {
    /** The file could not be opened or read. */
    UNREADABLE_FILE,

    /** The file is larger than an export is taken to be. */
    FILE_TOO_LARGE,

    /** The file is not the list of chats an export holds. */
    NOT_AN_EXPORT,

    /** A chat could not be written to the device. Those before it were kept. */
    SAVE_FAILED,
}

/** A failed import whose meaning is already known. */
class ChatImportError(val kind: ChatImportErrorKind) : Exception(kind.name)

/** A file the user chose: how large it is, where the device tells, and how to read it. */
class ChatImportFile(val byteCount: Long?, val open: () -> InputStream)

/** How an import went. */
data class ChatImportOutcome(
    val importedCount: Int,
    /** How many chats of the file were already on the device, and were left as they are. */
    val alreadyHereCount: Int = 0,
    /** How many entries of the file could not be read as a chat. */
    val unreadableCount: Int = 0,
    /** Whether the file held more new chats than are taken at once, so that choosing it again brings more. */
    val isCapped: Boolean = false,
)

/**
 * Brings the chats of a ChatGPT data export into Hearth: reads the chosen file and works out the chats away from the
 * main thread, then adds the new ones through the store, as ordinary chats. The file is read one chat at a time and
 * never held whole. What [ChatGptImport] reads from it is kept as text and nothing more.
 *
 * @param pictureLabel What stands for a message of the user's that held only pictures.
 * @param maximumHeap The most memory the app may use, in bytes (`Runtime.maxMemory`), which sets how large a file
 *   is read and how much of its text is taken at once.
 * @param file The file at an address the user chose. It throws an `IOException` for one that cannot be opened.
 */
class ChatImportInteractor(
    private val store: ConversationStore,
    pictureLabel: String,
    private val maximumHeap: () -> Long,
    private val file: (String) -> ChatImportFile,
    private val now: () -> Long = System::currentTimeMillis,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val transformer = ChatGptImport(pictureLabel)

    /**
     * Adds the chats of the `conversations.json` at the given address that are not already held. Called from the
     * main thread, as everything that changes a store is.
     *
     * @throws ChatImportError
     */
    suspend fun importChatGpt(address: String): ChatImportOutcome {
        val held = store.conversations.value.map { it.id }.toSet()
        val time = now()
        val result = withContext(dispatcher) { read(address, held, time) }
        // An import given up while the file was read, as when everything is erased, adds nothing.
        currentCoroutineContext().ensureActive()
        val added = try {
            store.addImported(result.conversations)
        } catch (failure: IOException) {
            throw ChatImportError(ChatImportErrorKind.SAVE_FAILED)
        }
        return ChatImportOutcome(
            importedCount = added,
            // One that came to be held while the file was read is counted with those that were already.
            alreadyHereCount = result.alreadyHereCount + result.conversations.size - added,
            unreadableCount = result.unreadableCount,
            isCapped = result.isCapped,
        )
    }

    /** Reads the file's chats. Anything that goes wrong is given its meaning here. */
    private fun read(address: String, held: Set<ConversationId>, time: Long): ChatGptImport.Result = try {
        val chosen = file(address)
        val heap = maximumHeap()
        if ((chosen.byteCount ?: 0) > maximumFileBytes(heap)) throw ChatImportError(ChatImportErrorKind.FILE_TOO_LARGE)
        chosen.open().use { transformer.result(ChatGptExport.conversations(it), held, time, maximumCharacters(heap)) }
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: ChatImportError) {
        throw failure
    } catch (failure: OutOfMemoryError) {
        // One chat of the file was more than there is room to read. What was read of it has been let go of by now.
        throw ChatImportError(ChatImportErrorKind.FILE_TOO_LARGE)
    } catch (failure: SerializationException) {
        throw ChatImportError(ChatImportErrorKind.NOT_AN_EXPORT)
    } catch (failure: Exception) {
        throw ChatImportError(ChatImportErrorKind.UNREADABLE_FILE)
    }

    companion object {
        /** The largest file read on any device, in bytes. */
        const val MAXIMUM_FILE_BYTES = 400L * 1024 * 1024

        /** The part of the app's memory the text taken from one file may fill, counted in characters. */
        private const val TEXT_SHARE = 8

        /**
         * The largest file read by an app that may use the given memory, in bytes: as large as that memory, and
         * never more than [MAXIMUM_FILE_BYTES]. The file is read one chat at a time and most of an export is not
         * text that is kept, so it may be far larger than what is taken from it; what is taken has its own limit,
         * [maximumCharacters].
         */
        fun maximumFileBytes(maximumHeap: Long): Long = min(MAXIMUM_FILE_BYTES, maximumHeap)

        /**
         * The most text taken from one file by an app that may use the given memory, in characters: an eighth of
         * that memory. A file with more is taken a part at a time, each time it is chosen.
         */
        fun maximumCharacters(maximumHeap: Long): Long = maximumHeap / TEXT_SHARE
    }
}
