package app.hearth.domain

import app.hearth.data.ProjectBodyDto
import app.hearth.data.SyncWire
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

// What sync does differently for projects: their bodies carry the texts of their reference files, which are kept
// apart from them on the device, and may be too large for the hub to take.

/**
 * Whether an upload is a project whose files are plainly more than the hub takes in one item. It is then marked too
 * large and passed over before any of its texts is read.
 */
internal fun SyncInteractor.isPlainlyTooLarge(entry: SyncPlanner.PushEntry): Boolean {
    if (entry.isDeletion || entry.key.kind != SyncItemKind.PROJECT) return false
    val project = stores.projects.project(ProjectId(entry.key.id))?.takeIf { it.isPlainlyTooLargeToSync } ?: return false
    stores.sync.markTooLarge(SyncItemKey.project(project.id), entry.stamp)
    return true
}

/**
 * A project's body, rebuilt from the texts kept for its files; `null` when any of them cannot be read. The project
 * is then not sent at all: sent without a text, every other device would take the file for an empty one.
 */
internal suspend fun SyncInteractor.projectJson(project: Project): JsonObject? {
    val files = stores.projects.files(project)
    if (files == null) {
        log("A project was not sent: the text of one of its files could not be read")
        return null
    }
    return withContext(background) { SyncWire.toJson(ProjectBodyDto.serializer(), projectBody(project, files)) }
}

/**
 * Whether a received version that would replace or delete a project is passed over because the project is kept
 * here: the hub refused it for its size, or it is plainly too large to send. Its files were never anywhere but on
 * this device, so nothing another device holds of it may take their place.
 */
internal fun SyncInteractor.isKeptOverRemote(decision: SyncPlanner.PullDecision, key: SyncItemKey): Boolean {
    val replaces = decision == SyncPlanner.PullDecision.APPLY || decision == SyncPlanner.PullDecision.DELETE
    if (!replaces || key.kind != SyncItemKind.PROJECT) return false
    val project = stores.projects.project(ProjectId(key.id)) ?: return false
    return stores.sync.isKeptHere(key) || project.isPlainlyTooLargeToSync
}
