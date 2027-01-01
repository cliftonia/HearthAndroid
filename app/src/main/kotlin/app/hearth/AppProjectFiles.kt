package app.hearth

import android.app.Application
import android.util.Log
import app.hearth.domain.CitedPassage
import app.hearth.domain.DocumentSource
import app.hearth.domain.ProjectDataProvider
import app.hearth.domain.ProjectDocumentProvider
import app.hearth.domain.ProjectStore
import app.hearth.domain.citedPassage
import app.hearth.integrations.ProjectFileLoader
import java.io.File

// The projects' reference files, as the app itself is made with them.

private const val PROJECT_FILES_TAG = "ProjectFiles"

/** What the screens need of the projects' reference files. */
class ProjectFileParts(
    /** Reads the files the user picks for a project. */
    val loader: ProjectFileLoader,
    /** The passage a reply cited, cut from its file as the file stands now, or why it cannot be shown whole. */
    val citedPassage: suspend (DocumentSource) -> CitedPassage,
)

/**
 * The projects, each kept as a file of its own with the texts of its reference files in files beside it, all in the
 * app's files, which are left out of backups. What is logged names the kind of failure, and never a file or a word of one.
 */
internal fun projectStore(files: File): ProjectStore {
    val log = { message: String -> Log.w(PROJECT_FILES_TAG, message).let { } }
    val documents = ProjectDocumentProvider.live(files)
    return ProjectStore(ProjectDataProvider.live(files, documents, log), log = log, documents = documents)
}

internal fun projectFileParts(application: Application, projects: ProjectStore) = ProjectFileParts(
    loader = ProjectFileLoader(application),
    citedPassage = { source -> projects.citedPassage(source) },
)
