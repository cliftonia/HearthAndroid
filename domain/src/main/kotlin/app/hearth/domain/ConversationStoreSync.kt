package app.hearth.domain

import java.io.IOException

// Changes that arrive from another device. They are written as they came, stamps included, and sync is not told of
// them, since they are already on the hub.

/**
 * Puts a conversation from another device in the list, in its place by date, replacing any copy held. A private chat of
 * this device is never replaced.
 *
 * The list is changed before the file is written, so a tag, a pin or a title given meanwhile is given to the copy that
 * arrived and written after it, rather than to the one it replaces.
 */
internal suspend fun ConversationStore.applyRemote(conversation: Conversation) {
    if (conversation(conversation.id)?.isPrivate == true) return
    write(conversation) { held ->
        val list = held.filter { it.id != conversation.id }.toMutableList()
        val place = list.indexOfFirst { it.updatedAt < conversation.updatedAt }.takeIf { it >= 0 } ?: list.size
        list.add(place, conversation)
        list
    }
}

/** Removes a conversation another device deleted. One not held, or a private one, is left alone. If it cannot be deleted it goes back to its place. */
internal suspend fun ConversationStore.deleteRemote(id: ConversationId) {
    val held = conversation(id) ?: return
    if (held.isPrivate) return
    val index = state.value.indexOf(held)
    state.value = state.value.filter { it.id != id }
    try {
        provider.delete(id)
    } catch (failure: IOException) {
        if (conversation(id) == null) state.value = state.value.toMutableList().apply { add(index.coerceAtMost(size), held) }
        throw failure
    }
}

/**
 * Takes every conversation out of a project another device deleted, without counting it as a change here: the
 * device that deleted the project sends its own changes to those chats.
 *
 * Each is looked up again as its turn comes, since it may have been changed while those before it were written.
 */
internal suspend fun ConversationStore.releaseRemote(projectId: ProjectId) {
    state.value.filter { it.projectId == projectId }.map { it.id }.forEach { id ->
        val released = conversation(id)?.takeIf { it.projectId == projectId }?.copy(projectId = null) ?: return@forEach
        write(released) { list -> list.map { if (it.id == id) released else it } }
    }
}
