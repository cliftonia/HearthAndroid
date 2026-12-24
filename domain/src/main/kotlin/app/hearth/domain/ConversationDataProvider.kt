package app.hearth.domain

import app.hearth.data.FileStoreService
import app.hearth.data.hearthJson
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where conversations are kept between launches. */
class ConversationDataProvider(
    val loadAll: suspend () -> List<Conversation>,
    val save: suspend (Conversation) -> Unit,
    val delete: suspend (ConversationId) -> Unit,
    /** Removes every conversation at once. Without it the store deletes each in turn. */
    val deleteAll: (suspend () -> Unit)? = null,
) {
    companion object {
        /** Conversations kept as one JSON file each, on the device only. */
        fun live(directory: File): ConversationDataProvider {
            val store = FileStoreService(File(directory, "Conversations"))
            return ConversationDataProvider(
                // A file that no longer decodes is skipped rather than hiding every other conversation.
                loadAll = {
                    val texts = store.loadAll()
                    withContext(Dispatchers.Default) {
                        texts.mapNotNull { runCatching { hearthJson.decodeFromString(Conversation.serializer(), it) }.getOrNull() }
                    }
                },
                // Encoded off the caller's thread, in the store's own queue, so saves still land in the order asked for.
                save = { conversation -> store.saveEncoded("${conversation.id.raw}.json") { hearthJson.encodeToString(Conversation.serializer(), conversation) } },
                delete = { id -> store.delete("${id.raw}.json") },
                deleteAll = { store.deleteAll() },
            )
        }
    }
}
