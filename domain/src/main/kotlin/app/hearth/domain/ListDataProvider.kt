package app.hearth.domain

import app.hearth.data.FileStoreService
import app.hearth.data.hearthJson
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer

/** How the domain reads and writes a list that is kept whole: the memories, the saved prompts, the personas. */
class ListDataProvider<T>(
    val load: suspend () -> List<T>,
    val save: suspend (List<T>) -> Unit,
) {
    companion object {
        /**
         * A list kept as one JSON file in a folder of its own, on the device only. A folder with no file is an empty
         * list.
         *
         * A file that no longer decodes, as when it was cut short, is set aside under its name with `.corrupt` added
         * and the list starts empty: what was in it is kept, and the next save cannot write over it.
         *
         * @param needsRewrite Whether the saved text lacks something that reading it filled in, so that the list is
         *   written back at once and the next launch reads the same values.
         */
        fun <T> jsonFile(
            folder: File,
            fileName: String,
            serializer: KSerializer<T>,
            needsRewrite: (String) -> Boolean = { false },
        ): ListDataProvider<T> {
            val store = FileStoreService(folder)
            val list = ListSerializer(serializer)
            return ListDataProvider(
                load = {
                    val text = store.load(fileName)
                    try {
                        val (items, isRewritten) = withContext(Dispatchers.Default) {
                            text?.let { hearthJson.decodeFromString(list, it) }.orEmpty() to (text != null && needsRewrite(text))
                        }
                        if (isRewritten) store.saveEncoded(fileName) { hearthJson.encodeToString(list, items) }
                        items
                    } catch (failure: SerializationException) {
                        store.setAside(fileName)
                        emptyList()
                    }
                },
                save = { items -> store.saveEncoded(fileName) { hearthJson.encodeToString(list, items) } },
            )
        }
    }
}
