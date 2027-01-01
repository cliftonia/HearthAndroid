package app.hearth.domain

import app.hearth.data.FileStoreService
import app.hearth.data.OllamaService
import java.io.File

/**
 * How the domain reaches what searching by meaning needs: the chat server's embedding models, and the file the
 * index is kept in on this device.
 */
class MeaningSearchDataProvider(
    /**
     * The vectors the named model on the given server makes of the texts, one for each and in their order. A server
     * that answers and refuses, or whose answer cannot be read, throws an `HttpError`; one that cannot be reached
     * throws any other `IOException`.
     */
    val embed: suspend (baseUrl: String, model: String, texts: List<String>) -> List<FloatArray>,
    /** The names of the models on the given server that the index may be made with. */
    val fetchModels: suspend (baseUrl: String) -> List<String> = { emptyList() },
    /** The bytes of the index's file; `null` when there is none. Read where it is asked for, which is never the main thread. */
    val load: () -> ByteArray? = { null },
    /** Writes the index's file in place of any already there. */
    val save: suspend (ByteArray) -> Unit = {},
    /** Removes the index's file, and with it the file of the passages' index. Removing one that is not there is not a failure. */
    val delete: suspend () -> Unit = {},
    /** The bytes of the file of the index of reference files' passages; `null` when there is none. Read as [load] is. */
    val loadPassages: () -> ByteArray? = { null },
    /** Writes the file of the passages' index in place of any already there. */
    val savePassages: suspend (ByteArray) -> Unit = {},
) {
    companion object {
        /** The directory the index's file is kept in, a directory of its own inside the app's files. */
        const val DIRECTORY_NAME = "MeaningIndex"

        /** The name of the index's file in its directory. */
        private const val FILE_NAME = "index.bin"

        /** The name of the file of the passages' index, beside it. */
        private const val PASSAGES_FILE_NAME = "passages.bin"

        /**
         * The user's chat server, and a file in a directory of its own in the app's private files, which the app
         * keeps out of every backup and transfer to another device: the index can be made again, and is never synced
         * or exported. A save is written beside the file and moved into place.
         *
         * @param directory The app's own files directory.
         */
        fun live(directory: File, service: OllamaService = OllamaService()): MeaningSearchDataProvider {
            val files = FileStoreService(File(directory, DIRECTORY_NAME))
            return MeaningSearchDataProvider(
                embed = service::embed,
                fetchModels = { baseUrl ->
                    service.fetchModels(baseUrl)
                        .filter { EmbeddingModelRule.offers(it.name, it.capabilities, isPassedOn = it.remoteHost != null) }
                        .map { it.name }
                        .sorted()
                },
                load = { files.loadBytesNow(FILE_NAME) },
                save = { bytes -> files.saveBytes(bytes, FILE_NAME) },
                // Both files go together: everything in the directory.
                delete = { files.deleteAll() },
                loadPassages = { files.loadBytesNow(PASSAGES_FILE_NAME) },
                savePassages = { bytes -> files.saveBytes(bytes, PASSAGES_FILE_NAME) },
            )
        }
    }
}
