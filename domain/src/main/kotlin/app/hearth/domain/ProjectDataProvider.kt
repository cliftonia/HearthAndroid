package app.hearth.domain

import app.hearth.data.FileStoreService
import app.hearth.data.hearthJson
import java.io.File
import java.io.IOException

/**
 * Some of the saved projects could not be read at this launch: the texts of their files could not be moved out of
 * them. Those that were read come with it, and are shown; the others are still on disk, as they were.
 */
class ProjectsNotAllReadException(val read: List<Project>) : IOException("Not every saved project could be read")

/** Where projects are kept between launches. */
class ProjectDataProvider(
    /** Every saved project. Throws [ProjectsNotAllReadException] where some could be read and others could not. */
    val loadAll: suspend () -> List<Project>,
    val save: suspend (Project) -> Unit,
    val delete: suspend (ProjectId) -> Unit,
    /** Removes everything kept of every project, what could not be read included, as when everything is erased. */
    val deleteAll: suspend () -> Unit = {},
) {
    companion object {
        /**
         * Projects kept as one JSON file each, in a folder of their own, on the device only. One saved while a
         * project still held the texts of its reference files has them moved to files of their own as it is read
         * ([ProjectDocumentMigration]).
         *
         * @param documents Where the texts of reference files are kept.
         * @param log Told that a project's texts could not be moved, by the kind of failure alone.
         */
        fun live(
            directory: File,
            documents: ProjectDocumentProvider = ProjectDocumentProvider.live(directory),
            log: (String) -> Unit = {},
        ): ProjectDataProvider {
            val store = FileStoreService(File(directory, "Projects"))
            val encode = { project: Project -> hearthJson.encodeToString(Project.serializer(), project) }
            val migration = ProjectDocumentMigration(
                saveText = documents.save,
                // Flushed to the disk before it takes the place of the copy that held the texts.
                saveProject = { project -> store.saveEncoded("${project.id.raw}.json", isDurable = true) { encode(project) } },
                log = log,
            )
            return ProjectDataProvider(
                // A file that no longer decodes is skipped rather than hiding every other project. Each is read and
                // moved before the next is read, so that the texts of only one project are held at a time.
                loadAll = {
                    val unmovedBefore = migration.unmovedCount
                    val read = store.loadEach { migration.project(it) }
                    if (migration.unmovedCount > unmovedBefore) throw ProjectsNotAllReadException(read)
                    read
                },
                // Encoded off the caller's thread, in the store's own queue, so saves still land in the order asked for.
                save = { project -> store.saveEncoded("${project.id.raw}.json") { encode(project) } },
                delete = { id -> store.delete("${id.raw}.json") },
                deleteAll = { store.deleteAll() },
            )
        }
    }
}
