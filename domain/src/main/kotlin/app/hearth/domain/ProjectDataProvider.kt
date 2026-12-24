package app.hearth.domain

import app.hearth.data.FileStoreService
import app.hearth.data.hearthJson
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where projects are kept between launches. */
class ProjectDataProvider(
    val loadAll: suspend () -> List<Project>,
    val save: suspend (Project) -> Unit,
    val delete: suspend (ProjectId) -> Unit,
) {
    companion object {
        /** Projects kept as one JSON file each, in a folder of their own, on the device only. */
        fun live(directory: File): ProjectDataProvider {
            val store = FileStoreService(File(directory, "Projects"))
            return ProjectDataProvider(
                // A file that no longer decodes is skipped rather than hiding every other project.
                loadAll = {
                    val texts = store.loadAll()
                    withContext(Dispatchers.Default) {
                        texts.mapNotNull { runCatching { hearthJson.decodeFromString(Project.serializer(), it) }.getOrNull() }
                    }
                },
                // Encoded off the caller's thread, in the store's own queue, so saves still land in the order asked for.
                save = { project -> store.saveEncoded("${project.id.raw}.json") { hearthJson.encodeToString(Project.serializer(), project) } },
                delete = { id -> store.delete("${id.raw}.json") },
            )
        }
    }
}
