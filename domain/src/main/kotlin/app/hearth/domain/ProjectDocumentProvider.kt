package app.hearth.domain

import app.hearth.data.FileStoreService
import app.hearth.data.hearthJson
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * How the domain reads and writes the texts of projects' reference files, each kept apart from its project so that it
 * is read only when a chat needs it.
 */
class ProjectDocumentProvider(
    /** The text of one file of a project; `null` when it is not there or cannot be read. */
    val load: suspend (ProjectId, String) -> String?,
    /** Whether a text is kept for a file of a project, told without reading it. */
    val exists: suspend (ProjectId, String) -> Boolean,
    /** Writes a file's text in place of any already kept for it. */
    val save: suspend (text: String, ProjectId, String) -> Unit,
    /** Removes the texts of the given files of a project. Removing one that is not there is not a failure. */
    val delete: suspend (ProjectId, List<String>) -> Unit,
    /** Removes every text kept for a project. */
    val deleteProject: suspend (ProjectId) -> Unit,
    /** Removes every text of every project, as when everything is erased. */
    val deleteAll: suspend () -> Unit,
) {
    companion object {
        /** The folder the texts are kept in, inside the app's files. */
        const val DIRECTORY_NAME = "ProjectDocuments"

        /**
         * Each text as a UTF-8 file named after its document, `<document>.txt`, in a folder named after its project,
         * all in one folder beside `Projects`. Both names are the identifiers as lowercase UUIDs; anything else names
         * no file, so that no identifier can lead out of the folder.
         *
         * Each text is flushed to the disk before it takes its name, since the project that lists it, or the copy
         * of the project that held it, is written only after it. One service is kept for each project's folder, so
         * that the writes and removals of a project's texts land in the order they were asked for.
         *
         * @param directory The app's own files directory.
         */
        fun live(directory: File): ProjectDocumentProvider {
            val root = File(directory, DIRECTORY_NAME)
            val everything = FileStoreService(root)
            val services = ConcurrentHashMap<String, FileStoreService>()
            fun folder(id: ProjectId): File? = canonicalUuid(id.raw.lowercase())?.let { File(root, it) }
            fun file(projectId: ProjectId, id: String): File? = folder(projectId)?.let { folder -> name(id)?.let { File(folder, it) } }
            fun service(id: ProjectId): FileStoreService? = folder(id)?.let { folder -> services.computeIfAbsent(folder.name) { FileStoreService(folder) } }
            return ProjectDocumentProvider(
                load = { projectId, id -> file(projectId, id)?.let { readText(it) } },
                exists = { projectId, id -> file(projectId, id)?.let { withContext(Dispatchers.IO) { it.isFile } } == true },
                save = { text, projectId, id -> (service(projectId) ?: unnamed()).save(text, name(id) ?: unnamed(), isDurable = true) },
                delete = { projectId, ids ->
                    val files = service(projectId)
                    ids.mapNotNull(::name).forEach { files?.delete(it) }
                },
                deleteProject = { projectId -> folder(projectId)?.let { removeFolder(it) } },
                deleteAll = { everything.deleteAll() },
            )
        }

        /** The name a document's text is kept under; `null` for an identifier that is not one. */
        private fun name(id: String): String? = canonicalUuid(id.lowercase())?.let { "$it.txt" }

        private fun unnamed(): Nothing = throw IOException("A reference file has no name to be kept under")

        /**
         * A file's text, read as UTF-8; `null` when there is no such file or it cannot be read. Bytes that are not
         * UTF-8 do not make it `null`: each is read as U+FFFD. A text that is not the one that was written is told
         * by its length, by whoever reads it for a project (`ProjectStoreFiles.kt`).
         */
        private suspend fun readText(file: File): String? = withContext(Dispatchers.IO) {
            try {
                if (file.isFile) file.readText() else null
            } catch (_: IOException) {
                null
            }
        }

        private suspend fun removeFolder(folder: File) = withContext(Dispatchers.IO) {
            if (folder.exists() && !folder.deleteRecursively()) throw IOException("A project's files could not be removed")
        }

        /** Texts kept only while the app runs: for tests, and for a store that is given nowhere else to keep them. */
        fun inMemory(): ProjectDocumentProvider {
            val texts = ConcurrentHashMap<Pair<ProjectId, String>, String>()
            return ProjectDocumentProvider(
                load = { projectId, id -> texts[projectId to id] },
                exists = { projectId, id -> texts.containsKey(projectId to id) },
                save = { text, projectId, id -> texts[projectId to id] = text },
                delete = { projectId, ids -> ids.forEach { texts.remove(projectId to it) } },
                deleteProject = { projectId -> texts.keys.removeIf { it.first == projectId } },
                deleteAll = { texts.clear() },
            )
        }
    }
}

/**
 * Moves the texts of reference files out of the projects that were saved holding them, into files of their own.
 *
 * A project saved by an earlier version of the app is one JSON file with every file's text inside it. Each such text
 * is first written to its own file, and only when all of a project's are written is the project saved again without
 * them, under the stamp it had: nothing about it changed. Stopped part-way, by a crash or a full disk, the project
 * still holds every text, and the next launch does the same work again and finishes it: nothing is ever taken out of
 * a project before it is safe elsewhere. A project already moved is passed over, so running it again changes nothing.
 *
 * @param log Told that a project could not be moved, by the kind of failure alone.
 */
internal class ProjectDocumentMigration(
    /** Writes a file's text to the file kept for it. */
    private val saveText: suspend (text: String, ProjectId, String) -> Unit,
    /** Saves a project in place of the copy that held the texts. */
    private val saveProject: suspend (Project) -> Unit,
    private val log: (String) -> Unit = {},
) {
    /** How many projects could not be moved, and so are not shown: what was read is then not all there is. */
    var unmovedCount = 0
        private set

    /**
     * The project a saved file holds, with the texts it held moved out first. `null` for a file that is not a
     * project, and for a project whose texts could not all be moved: its file is left exactly as it was for the next
     * launch to move, and until then the project is not shown, since it would be shown with files it cannot read.
     */
    suspend fun project(file: String): Project? {
        val saved = try {
            hearthJson.parseToJsonElement(file) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
        val held = heldFiles(saved)
        val read = try {
            hearthJson.decodeFromJsonElement(Project.serializer(), if (held.isEmpty()) saved else withRecords(saved, held))
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (held.isEmpty()) return read
        return try {
            held.values.forEach { saveText(it.text, read.id, it.id) }
            saveProject(read)
            read
        } catch (failure: IOException) {
            log("A project's files could not be moved: ${failure.javaClass.simpleName}")
            unmovedCount += 1
            null
        }
    }

    /**
     * The files whose texts the saved project still holds, by their place in its list. One whose identifier is not a
     * UUID, which no version of the app wrote, is given a new one, so that it has a name to be kept under.
     */
    private fun heldFiles(saved: JsonObject): Map<Int, AttachedDocument> {
        val listed = saved[DOCUMENTS] as? JsonArray ?: return emptyMap()
        return listed.mapIndexedNotNull { place, entry ->
            val fields = entry as? JsonObject
            val text = fields?.string(TEXT) ?: return@mapIndexedNotNull null
            val id = fields.string("id")?.let { canonicalUuid(it.lowercase()) }
            place to AttachedDocument(id = id ?: UUID.randomUUID().toString(), name = fields.string("name").orEmpty(), text = text)
        }.toMap()
    }

    /** The saved project with what it keeps of each file from now on in place of the file's text. */
    private fun withRecords(saved: JsonObject, held: Map<Int, AttachedDocument>): JsonObject {
        val listed = (saved[DOCUMENTS] as? JsonArray).orEmpty().mapIndexed { place, entry ->
            held[place]?.let { hearthJson.encodeToJsonElement(ProjectDocument.serializer(), ProjectDocument.describing(it)) } ?: entry
        }
        return JsonObject(saved + (DOCUMENTS to JsonArray(listed)))
    }

    private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private companion object {
        const val DOCUMENTS = "documents"
        const val TEXT = "text"
    }
}
