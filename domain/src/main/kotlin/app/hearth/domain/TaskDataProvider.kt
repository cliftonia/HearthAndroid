package app.hearth.domain

import app.hearth.data.FileStoreService
import app.hearth.data.hearthJson
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where scheduled tasks are kept between launches. */
class TaskDataProvider(
    val loadAll: suspend () -> List<ScheduledTask>,
    val save: suspend (ScheduledTask) -> Unit,
    val delete: suspend (TaskId) -> Unit,
) {
    companion object {
        /** Tasks kept as one JSON file each, in a folder of their own, as projects are. */
        fun live(directory: File): TaskDataProvider {
            val store = FileStoreService(File(directory, "Tasks"))
            return TaskDataProvider(
                // A file that no longer decodes is skipped rather than hiding every other task.
                loadAll = {
                    val texts = store.loadAll()
                    withContext(Dispatchers.Default) {
                        texts.mapNotNull { runCatching { hearthJson.decodeFromString(ScheduledTask.serializer(), it) }.getOrNull() }
                    }
                },
                // Encoded off the caller's thread, in the store's own queue, so saves still land in the order asked for.
                save = { task -> store.saveEncoded("${task.id.raw}.json") { hearthJson.encodeToString(ScheduledTask.serializer(), task) } },
                delete = { id -> store.delete("${id.raw}.json") },
            )
        }
    }
}
