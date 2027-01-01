package app.hearth.domain

// Changing the tags chats carry. The tags in use are read off the chats (`ConversationStore.tags`).

/**
 * Adds the tags typed to a chat, as [TagRule.adding] has it: a tag some chat already carries is spelled as it is
 * there, and nothing is added beyond the most a chat may carry. Like a rename it counts as a change for sync and
 * leaves the chat's place by date unchanged. A private chat is given none, and typing that adds nothing writes
 * nothing.
 */
suspend fun ConversationStore.addTags(text: String, id: ConversationId) {
    val conversation = conversation(id)?.takeIf { !it.isPrivate } ?: return
    setTags(TagRule.adding(text, conversation.tags, tags.map { it.name }), conversation)
}

/** Takes a tag from a chat, whatever its case. A tag the chat does not carry changes nothing. */
suspend fun ConversationStore.removeTag(tag: String, id: ConversationId) {
    val conversation = conversation(id) ?: return
    setTags(TagRule.removing(tag, conversation.tags), conversation)
}

private suspend fun ConversationStore.setTags(tags: List<String>, conversation: Conversation) {
    if (tags != conversation.tags) replace(conversation.id) { it.copy(tags = tags) }
}
