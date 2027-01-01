package app.hearth.domain

import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Every saved project, most recently changed first, shared by the chat list, the chat and the project sheets.
 *
 * A project lists what it keeps of each reference file; the texts are kept apart, a file each, by [documents]. A
 * text is always written before the project that lists it and removed only after the project that no longer does, so
 * that a save stopped part-way never leaves a file listed without its text. What reads the texts, and when, is in
 * `ProjectStoreFiles.kt`.
 *
 * Like every store, it is changed from the main thread only; its state is read anywhere through the flow. Its changes
 * wait on files being written, so each is made whole before the next begins ([changes]): a copy from another device
 * that is still being written when the user saves an edit is finished first, and the edit is then made to that copy.
 *
 * @param documents Where the texts of reference files are kept. Left out, they are kept only while the app runs,
 *   which is what a test wants; the app gives the files on the device.
 * @param log Told of texts that could not be removed, by the kind of failure alone.
 */
class ProjectStore(
    private val provider: ProjectDataProvider,
    private val now: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
    internal val documents: ProjectDocumentProvider = ProjectDocumentProvider.inMemory(),
) {
    private val state = MutableStateFlow<List<Project>>(emptyList())
    val projects: StateFlow<List<Project>> = state.asStateFlow()

    /** Told of every change made on this device, for sync. Not told of erasing everything. */
    var onLocalChange: (suspend (SyncLocalChange) -> Unit)? = null

    /**
     * Told whenever the reference files of any project were added, replaced or removed, with the identifiers of those
     * that went, so that what was read of them for searching by meaning is let go of and what is new is read.
     */
    var onDocumentsChange: ((removed: List<String>) -> Unit)? = null

    /**
     * Held while a project and the texts of its files are written or removed, so that no two changes are made
     * across each other. Whoever is told of a change is told once it is let go.
     */
    private val changes = Mutex()

    /** A change as it was made: the project as it is kept, and the files that went, where the files changed at all. */
    private class Change(val project: Project, val removed: List<String>?)

    /**
     * Reads the saved projects from disk, once, when the app starts. Where some could not be read, those that could
     * are listed all the same and the failure is passed on ([ProjectsNotAllReadException]).
     */
    suspend fun load() {
        try {
            state.value = provider.loadAll().sortedByDescending { it.updatedAt }
        } catch (failure: ProjectsNotAllReadException) {
            state.value = failure.read.sortedByDescending { it.updatedAt }
            throw failure
        }
    }

    /** The project with this identifier. `null` for no identifier, and for one whose project has been deleted. */
    fun project(id: ProjectId?): Project? = state.value.firstOrNull { it.id == id }

    /**
     * Puts a new or changed project at the top of the list and writes it to disk, and returns it as it was kept.
     *
     * It is stamped as changed now, which is also when the list says it last changed: a millisecond after the version
     * it replaces if that one is later. If a write fails the list is what is on disk, and the failure is passed on.
     *
     * A file the project lists that is neither among [added] nor has a text kept for it is left out of what is
     * kept: its text has gone, as when another device's copy of the project arrived while this one was being edited,
     * and a file listed without its text would be sent to every other device as an empty one.
     *
     * @param added The reference files that are new to the project, with their texts.
     */
    suspend fun save(project: Project, added: List<AttachedDocument> = emptyList()): Project {
        val change = changes.withLock { keep(project, added) }
        onLocalChange?.invoke(SyncLocalChange.Changed(SyncItemKey.project(change.project.id)))
        change.removed?.let { onDocumentsChange?.invoke(it) }
        return change.project
    }

    private suspend fun keep(project: Project, added: List<AttachedDocument>): Change {
        val before = state.value
        val previous = project(project.id)
        val new = added.filter { file -> project.documents.any { it.id == file.id } && previous?.documents?.any { it.id == file.id } != true }
        val listed = project.documents.filter { record -> new.any { it.id == record.id } || documents.exists(project.id, record.id) }
        val stamped = project.copy(documents = listed, updatedAt = SyncClock.stamp(now(), previous?.updatedAt))
        try {
            new.forEach { documents.save(it.text, stamped.id, it.id) }
            state.value = listOf(stamped) + before.filter { it.id != project.id }
            provider.save(stamped)
        } catch (failure: IOException) {
            state.value = before
            // What was written for a project that was not kept is listed nowhere: it goes again, or stays until the
            // same save is tried again, which writes over it.
            removeQuietly(stamped.id, new.map { it.id })
            throw failure
        }
        return Change(stamped, removeTexts(previous, stamped))
    }

    /**
     * Takes a project off the list and off the disk, and then removes the texts of its files. If it cannot be taken
     * off the disk it stays in the list, texts and all.
     *
     * The project's chats are not touched here; [ProjectInteractor] lets them go first.
     */
    suspend fun delete(id: ProjectId) {
        val change = changes.withLock { removed(id) } ?: return
        onLocalChange?.invoke(SyncLocalChange.Deleted(SyncItemKey.project(id), SyncClock.stamp(now(), change.project.updatedAt)))
        change.removed?.let { onDocumentsChange?.invoke(it) }
    }

    /**
     * Removes every project from the list and from disk, each in turn, then whatever else the folder of projects
     * holds, and then every text of every file, as when the user erases everything on the device. A project that is
     * on disk and not in the list, as one whose files could not be moved at this launch, goes with the rest. Sync is
     * not told: erasing this device deletes nothing anywhere else. If one cannot be removed it and those after it
     * stay, and the failure is passed on.
     */
    suspend fun deleteAll() {
        val removed = changes.withLock {
            val files = state.value.flatMap { it.documents }.map { it.id }
            state.value.forEach { remove(it.id) }
            provider.deleteAll()
            documents.deleteAll()
            files
        }
        onDocumentsChange?.invoke(removed)
    }

    // From another device: written as it came, stamp included, and sync is not told.

    /**
     * Puts a project from another device in the list, in its place by date, replacing any copy held.
     *
     * @param files Every reference file of the project with its text, as it came. The texts are written before the
     *   project that lists them is. One whose record is what it was is not written again, unless its text is not
     *   in fact kept here.
     */
    internal suspend fun applyRemote(project: Project, files: List<AttachedDocument> = emptyList()) {
        val change = changes.withLock {
            val previous = project(project.id)
            val unchanged = previous?.documents.orEmpty().filter { it in project.documents && documents.exists(project.id, it.id) }.map { it.id }.toSet()
            files.filter { it.id !in unchanged }.forEach { documents.save(it.text, project.id, it.id) }
            provider.save(project)
            val list = state.value.filter { it.id != project.id }.toMutableList()
            val place = list.indexOfFirst { it.updatedAt < project.updatedAt }.takeIf { it >= 0 } ?: list.size
            list.add(place, project)
            state.value = list
            Change(project, removeTexts(previous, project))
        }
        change.removed?.let { onDocumentsChange?.invoke(it) }
    }

    /** Removes a project another device deleted. Its chats are let go by `ConversationStore.releaseRemote`. */
    internal suspend fun deleteRemote(id: ProjectId) {
        val change = changes.withLock { removed(id) } ?: return
        change.removed?.let { onDocumentsChange?.invoke(it) }
    }

    /** Takes a project and the texts of its files away, and returns what went; `null` if there was no such project. */
    private suspend fun removed(id: ProjectId): Change? = remove(id)?.let { Change(it, removeTexts(it, null)) }

    /**
     * Takes a project off the list and off the disk, and returns it; `null` if there was none. If it cannot be taken
     * off the disk it stays. Called only while [changes] is held.
     */
    private suspend fun remove(id: ProjectId): Project? {
        val before = state.value
        val removed = before.firstOrNull { it.id == id }
        state.value = before.filter { it.id != id }
        try {
            provider.delete(id)
        } catch (failure: IOException) {
            state.value = before
            throw failure
        }
        return removed
    }

    /**
     * Removes the texts of the files a project no longer lists, or of all its files when the project has gone, and
     * returns the files that went, for whoever reads the files to be told; `null` where its files are what they
     * were. A text that cannot be removed is logged: it is listed nowhere, and goes with the project or when
     * everything is erased.
     */
    private suspend fun removeTexts(previous: Project?, project: Project?): List<String>? {
        if (previous?.documents.orEmpty() == project?.documents.orEmpty()) return null
        val kept = project?.documents.orEmpty().map { it.id }.toSet()
        val removed = previous?.documents.orEmpty().map { it.id }.filter { it !in kept }
        try {
            if (project != null && removed.isNotEmpty()) documents.delete(project.id, removed)
            if (project == null && previous != null) documents.deleteProject(previous.id)
        } catch (failure: IOException) {
            log("The texts of removed files could not be removed: ${failure.javaClass.simpleName}")
        }
        return removed
    }

    private suspend fun removeQuietly(id: ProjectId, files: List<String>) {
        try {
            documents.delete(id, files)
        } catch (failure: IOException) {
            log("The texts of files that were not kept could not be removed: ${failure.javaClass.simpleName}")
        }
    }
}
