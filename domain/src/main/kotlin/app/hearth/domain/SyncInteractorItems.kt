package app.hearth.domain

import app.hearth.data.ConversationBodyDto
import app.hearth.data.MemoryBodyDto
import app.hearth.data.ProjectBodyDto
import app.hearth.data.SyncEnvelopeDto
import app.hearth.data.SyncPutDto
import app.hearth.data.SyncPutResultDto
import app.hearth.data.SyncUnknownFieldsDto
import app.hearth.data.SyncWire
import app.hearth.data.TaskBodyDto
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

// Reading items from the stores, applying received ones to them, and pushing what changed here.

// Push

/** How many uploads pass between writes of the journal. */
private const val JOURNAL_INTERVAL = 25

/** Sends every local change the hub does not yet hold. Returns how many were too large to send. */
internal suspend fun SyncInteractor.push(url: String, token: String?): Int {
    val busy = stores.conversations.conversations.value.filter { isBusy(it.id) }.map { SyncItemKey.conversation(it.id) }.toSet()
    val entries = planner.pushes(localItems(), stores.sync.journal, busy)
    var tooLarge = 0
    val adopted = mutableSetOf<SyncItemKey>()
    for ((index, entry) in entries.withIndex()) {
        currentCoroutineContext().ensureActive()
        // Found too large at this very version before: it is not built and weighed again until it changes.
        if (stores.sync.tooLarge[entry.key] == entry.stamp || isPlainlyTooLarge(entry)) {
            tooLarge += 1
            continue
        }
        val change = change(entry) ?: continue
        stopIfHubChanged(url)
        val result = provider.put(url, token, entry.key, change)
        stopIfHubChanged(url)
        when (result) {
            is SyncPutResultDto.Accepted -> {
                stores.sync.clearTooLarge(entry.key)
                stores.sync.updateJournal { journal ->
                    journal.copy(
                        seen = journal.seen + (entry.key to entry.stamp),
                        tombstones = if (entry.isDeletion) journal.tombstones - entry.key else journal.tombstones,
                    )
                }
            }
            is SyncPutResultDto.Conflict -> {
                // The hub holds a later version: take it, unless this device has changed the item again since.
                val newer = result.item
                val decision = planner.decide(SyncStamp(newer.updatedAt, newer.updatedBy), newer.deleted, localState(newer) ?: SyncPlanner.LocalState())
                carryOut(decision, newer)?.let(adopted::add)
            }
            SyncPutResultDto.TooLarge -> {
                tooLarge += 1
                stores.sync.markTooLarge(entry.key, entry.stamp)
            }
        }
        // Progress is written now and then, and by `sync()` at the end, whether it ends well or not: writing the
        // whole journal after every item made a first sync of thousands of chats slow.
        if ((index + 1) % JOURNAL_INTERVAL == 0) stores.sync.persistJournal()
    }
    if (adopted.isNotEmpty()) didApplyRemote(adopted)
    log("Pushed ${entries.size}; adopted ${adopted.size}; too large $tooLarge")
    return tooLarge
}

/**
 * When each item that may be sent last changed. Private chats are left out here, before anything else, and so is
 * anything named in a way the hub would refuse.
 */
internal fun SyncInteractor.localItems(): Map<SyncItemKey, Long> {
    val items = mutableMapOf<SyncItemKey, Long>()
    stores.conversations.conversations.value.filter { !it.isPrivate }.forEach { items[SyncItemKey.conversation(it.id)] = it.modifiedAt }
    stores.projects.projects.value.forEach { items[SyncItemKey.project(it.id)] = it.updatedAt }
    stores.memories.memories.value.forEach { items[SyncItemKey.memory(it.syncId)] = it.updatedAt }
    stores.tasks.tasks.value.forEach { items[SyncItemKey.task(it.id)] = it.updatedAt }
    return items.filterKeys { it.isUuid }
}

/**
 * The body to send for one entry, built away from the main thread since a chat with pictures is large; `null` if
 * the item has gone since the plan was made.
 */
private suspend fun SyncInteractor.change(entry: SyncPlanner.PushEntry): SyncPutDto? {
    if (entry.isDeletion) return SyncPutDto(entry.stamp.milliseconds, entry.stamp.writer, deleted = true, body = null)
    val unknown = stores.sync.journal.unknownFields[entry.key]
    val written: JsonObject = when (entry.key.kind) {
        SyncItemKind.CONVERSATION -> {
            val conversation = stores.conversations.conversation(ConversationId(entry.key.id))?.takeIf { !it.isPrivate } ?: return null
            withContext(background) { conversationJson(conversation) }
        }
        SyncItemKind.PROJECT -> {
            val project = stores.projects.project(ProjectId(entry.key.id)) ?: return null
            projectJson(project) ?: return null
        }
        SyncItemKind.MEMORY -> {
            val memory = stores.memories.memories.value.firstOrNull { it.syncId == entry.key.id } ?: return null
            SyncWire.toJson(MemoryBodyDto.serializer(), memoryBody(memory))
        }
        SyncItemKind.TASK -> {
            val task = stores.tasks.task(TaskId(entry.key.id)) ?: return null
            SyncWire.toJson(TaskBodyDto.serializer(), taskBody(task))
        }
    }
    return SyncPutDto(entry.stamp.milliseconds, entry.stamp.writer, deleted = false, body = unknown?.mergedInto(written) ?: written)
}

// Pull

/**
 * What this device holds of a received item; `null` for a kind it does not sync or an identifier that is not a
 * UUID, and for anything that would touch a private chat.
 */
internal fun SyncInteractor.localState(envelope: SyncEnvelopeDto): SyncPlanner.LocalState? {
    val key = key(envelope) ?: return null
    val journal = stores.sync.journal
    var isBusy = false
    val modifiedAt: Long? = when (key.kind) {
        SyncItemKind.CONVERSATION -> {
            val conversation = stores.conversations.conversation(ConversationId(key.id))
            if (conversation?.isPrivate == true) return null
            isBusy = conversation != null && isBusy(conversation.id)
            conversation?.modifiedAt
        }
        SyncItemKind.PROJECT -> stores.projects.project(ProjectId(key.id))?.updatedAt
        SyncItemKind.MEMORY -> stores.memories.memories.value.firstOrNull { it.syncId == key.id }?.updatedAt
        SyncItemKind.TASK -> stores.tasks.task(TaskId(key.id))?.updatedAt
    }
    val stamp = modifiedAt?.let { planner.localStamp(it, journal.seen[key], journal.installId) }
    return SyncPlanner.LocalState(stamp = stamp, tombstone = journal.tombstones[key], isBusy = isBusy)
}

/** Carries out one decision about a received item and notes it in the journal. Returns the item's key if a store was changed. */
internal suspend fun SyncInteractor.carryOut(decision: SyncPlanner.PullDecision, envelope: SyncEnvelopeDto): SyncItemKey? {
    val key = key(envelope) ?: return null
    val stamp = SyncStamp(envelope.updatedAt, envelope.updatedBy)
    if (isKeptOverRemote(decision, key)) {
        // Too large to have been sent, so no other device ever held it whole: what they send of it, a deletion
        // included, is noted and nothing more.
        stores.sync.updateJournal { it.copy(seen = it.seen + (key to stamp)) }
        return null
    }
    return when (decision) {
        SyncPlanner.PullDecision.LATER -> null
        SyncPlanner.PullDecision.KEEP_LOCAL -> {
            keepRun(envelope, key)
            stores.sync.updateJournal { it.copy(seen = it.seen + (key to stamp)) }
            null
        }
        SyncPlanner.PullDecision.NOTHING -> {
            stores.sync.updateJournal {
                it.copy(seen = it.seen + (key to stamp), tombstones = if (envelope.deleted) it.tombstones - key else it.tombstones)
            }
            null
        }
        SyncPlanner.PullDecision.DELETE -> {
            delete(key)
            stores.sync.updateJournal {
                it.copy(seen = it.seen + (key to stamp), tombstones = it.tombstones - key, unknownFields = it.unknownFields - key)
            }
            key
        }
        SyncPlanner.PullDecision.APPLY -> if (apply(envelope, key)) key else null
    }
}

/**
 * Takes the hub's note of a run from a received task whose local copy is being kept over it. Only the hub writes
 * `lastRunAt` and `lastRunFailed`, and it decides from them whether a task is due: a task changed here before that
 * note was pulled would otherwise be sent back with the old one, and the hub would run it a second time. The note is
 * written into the local copy as it stands, stamp and all, so the change made here is still the one sent.
 */
private suspend fun SyncInteractor.keepRun(envelope: SyncEnvelopeDto, key: SyncItemKey) {
    if (key.kind != SyncItemKind.TASK || envelope.deleted) return
    val task = stores.tasks.task(TaskId(key.id)) ?: return
    val ranAt = (envelope.body?.get("lastRunAt") as? JsonPrimitive)?.doubleOrNull ?: return
    if (task.lastRunAt != null && task.lastRunAt >= ranAt) return
    val hasFailed = (envelope.body?.get("lastRunFailed") as? JsonPrimitive)?.booleanOrNull ?: false
    stores.tasks.applyRemote(task.copy(lastRunAt = ranAt, lastRunFailed = hasFailed))
}

/** The key of a received item; `null` for a kind this app does not sync, or an identifier that is not a lowercase UUID. */
private fun key(envelope: SyncEnvelopeDto): SyncItemKey? {
    val kind = SyncItemKind.of(envelope.kind) ?: return null
    return SyncItemKey(kind, envelope.id).takeIf { it.isUuid }
}

private suspend fun SyncInteractor.delete(key: SyncItemKey) {
    when (key.kind) {
        SyncItemKind.CONVERSATION -> stores.conversations.deleteRemote(ConversationId(key.id))
        SyncItemKind.PROJECT -> {
            stores.conversations.releaseRemote(ProjectId(key.id))
            stores.projects.deleteRemote(ProjectId(key.id))
        }
        SyncItemKind.MEMORY -> stores.memories.deleteRemote(key.id)
        SyncItemKind.TASK -> stores.tasks.deleteRemote(TaskId(key.id))
    }
}

/**
 * Writes a received item through its store. A body this app cannot read is passed over and left out of the
 * journal, so the local copy is neither replaced nor sent over it; the reason is logged.
 */
private suspend fun SyncInteractor.apply(envelope: SyncEnvelopeDto, key: SyncItemKey): Boolean {
    val body = envelope.body ?: JsonObject(emptyMap())
    val received = try {
        withContext(background) { ReceivedItem.read(key, body, envelope.updatedAt) }
    } catch (failure: SerializationException) {
        log("A received ${key.kind.wireName} could not be read: ${failure.javaClass.simpleName}")
        return false
    } catch (failure: SyncMappingError) {
        log("A received ${key.kind.wireName} could not be read: ${failure.kind}")
        return false
    } catch (failure: IllegalArgumentException) {
        log("A received ${key.kind.wireName} could not be read: ${failure.javaClass.simpleName}")
        return false
    }
    // Reading took time, and the copy held here may have been changed, deleted or begun to be written meanwhile:
    // it is weighed once more, and whatever is now to be done instead is done in place of replacing it.
    val decision = decide(envelope)
    if (decision != SyncPlanner.PullDecision.APPLY) return carryOut(decision, envelope) != null
    when (received) {
        is ReceivedItem.Chat -> stores.conversations.applyRemote(received.conversation)
        is ReceivedItem.Folder -> stores.projects.applyRemote(received.project, received.files)
        is ReceivedItem.Fact -> stores.memories.applyRemote(received.memory)
        is ReceivedItem.Job -> stores.tasks.applyRemote(received.task)
    }
    val unknown = SyncUnknownFieldsDto.from(body, ReceivedItem.knownFields(key.kind))
    stores.sync.updateJournal {
        it.copy(
            seen = it.seen + (key to SyncStamp(envelope.updatedAt, envelope.updatedBy)),
            tombstones = it.tombstones - key,
            unknownFields = if (unknown.isEmpty) it.unknownFields - key else it.unknownFields + (key to unknown),
        )
    }
    return true
}

/** The item a body holds, or `null` where this app cannot read it. */
private suspend fun SyncInteractor.readOrNull(key: SyncItemKey, body: JsonObject, updatedAt: Long): ReceivedItem? = try {
    withContext(background) { ReceivedItem.read(key, body, updatedAt) }
} catch (_: SerializationException) {
    null
} catch (_: SyncMappingError) {
    null
} catch (_: IllegalArgumentException) {
    null
}

/**
 * Takes into the chats themselves what an earlier version of the app could only keep beside them: fields it did not
 * know when they were received, which this version reads (a summary, the model and figures of a reply, a bookmark, a persona,
 * the other versions of a chat, its tags). Each is put where the chat lacks it, the chat is saved as if it had just been
 * received, and the fields leave the journal, so that what is made here later is never overruled by the old copy,
 * nor written beside it. A chat being written to waits for the next sync.
 *
 * Tags are the one kept field the chat may by now have of its own, given here since the update: then the chat
 * carries both, its own first and then the kept ones it lacks, up to the most a chat may carry. Joining them is a
 * change made here, stamped and sent, so that the hub and the other devices come to hold the same tags.
 */
internal suspend fun SyncInteractor.adoptNewlyKnownFields() {
    val adopted = mutableSetOf<SyncItemKey>()
    for ((key, kept) in stores.sync.journal.unknownFields) {
        if (key.kind == SyncItemKind.CONVERSATION && adopt(key, kept)) adopted += key
    }
    if (adopted.isNotEmpty()) didApplyRemote(adopted)
}

/** Takes the fields kept beside one chat into the chat itself. Whether it did. */
private suspend fun SyncInteractor.adopt(key: SyncItemKey, kept: SyncUnknownFieldsDto): Boolean {
    val isNowKnown = kept.body.keys.any { it in SyncWire.conversationFields } ||
        kept.messages.values.any { fields -> fields.keys.any { it in SyncWire.messageFields } }
    val id = ConversationId(key.id)
    val held = stores.conversations.conversation(id)?.takeIf { !it.isPrivate }
    if (!isNowKnown || held == null || isBusy(id)) return false
    val body = withContext(background) { kept.mergedInto(conversationJson(held)) }
    val read = readOrNull(key, body, held.modifiedAt)
    if (read !is ReceivedItem.Chat) {
        log("Fields kept for a conversation could not be read into it")
        return false
    }
    // Reading took time: a chat changed or begun to be written meanwhile is left for the next sync.
    if (stores.conversations.conversation(id) != held || isBusy(id)) return false
    stores.conversations.applyRemote(read.conversation)
    val keptTags = kept.body[TAGS].texts()
    if (held.tags.isNotEmpty() && keptTags.isNotEmpty()) stores.conversations.addTags(keptTags.joinToString(","), id)
    val unknown = SyncUnknownFieldsDto.from(body, SyncWire.conversationFields)
    stores.sync.updateJournal { it.copy(unknownFields = if (unknown.isEmpty) it.unknownFields - key else it.unknownFields + (key to unknown)) }
    return true
}

/** The name of the field that holds a conversation's tags. */
private const val TAGS = "tags"

/** A received item read into the app's models. */
private sealed interface ReceivedItem {
    class Chat(val conversation: Conversation) : ReceivedItem

    class Folder(val project: Project, val files: List<AttachedDocument>) : ReceivedItem

    class Fact(val memory: Memory) : ReceivedItem

    class Job(val task: ScheduledTask) : ReceivedItem

    companion object {
        fun read(key: SyncItemKey, body: JsonObject, updatedAt: Long): ReceivedItem = when (key.kind) {
            SyncItemKind.CONVERSATION -> Chat(
                conversationFrom(SyncWire.fromJson(ConversationBodyDto.serializer(), body), ConversationId(key.id), updatedAt)
                    .copy(taskId = SyncWire.taskId(body)),
            )
            SyncItemKind.PROJECT -> {
                val dto = SyncWire.fromJson(ProjectBodyDto.serializer(), body)
                val files = filesFrom(dto)
                Folder(projectFrom(dto, files, ProjectId(key.id), updatedAt), files)
            }
            // The handle is the store's to give; this one is a stand-in.
            SyncItemKind.MEMORY -> Fact(memoryFrom(SyncWire.fromJson(MemoryBodyDto.serializer(), body), MemoryId(""), key.id, updatedAt))
            SyncItemKind.TASK -> Job(taskFrom(SyncWire.fromJson(TaskBodyDto.serializer(), body), TaskId(key.id), updatedAt))
        }

        fun knownFields(kind: SyncItemKind): Set<String> = when (kind) {
            SyncItemKind.CONVERSATION -> SyncWire.conversationFields
            SyncItemKind.PROJECT -> SyncWire.projectFields
            SyncItemKind.MEMORY -> SyncWire.memoryFields
            SyncItemKind.TASK -> SyncWire.taskFields
        }
    }
}
