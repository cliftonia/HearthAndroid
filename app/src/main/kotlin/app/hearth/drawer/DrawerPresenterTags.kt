package app.hearth.drawer

import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.TagCount
import app.hearth.domain.TagRule
import app.hearth.shared.withoutHeld

// The tags above the chat list, and narrowing the list to one tag's chats.

/** What the list reads of the tags in use, from plain values. */
object DrawerTags {
    /** How many of a chat's tags are read out with it. */
    const val SPOKEN_LIMIT = 2

    /**
     * The tags to list: every tag in use, or while searching those whose name holds what was typed, whatever the case
     * (`TagRule.key` of the one holds that of the other). None while a project's chats are being looked at, when the
     * list is narrowed by the project.
     */
    fun listed(inUse: List<TagCount>, query: String, isProjectSelected: Boolean): List<TagCount> {
        if (isProjectSelected) return emptyList()
        val needle = TagRule.key(query.trim())
        return inUse.filter { needle.isEmpty() || needle in it.key }
    }

    /**
     * The tag whose chats alone are listed, as it is shown; `null` when every chat is listed, and once no chat carries
     * the tag that was chosen, so that the list is never left empty by a tag that has gone.
     */
    fun selected(inUse: List<TagCount>, chosen: String?): String? {
        val key = chosen?.let(TagRule::key) ?: return null
        return inUse.firstOrNull { it.key == key }?.name
    }

    /** The chats the list is made from: every chat, or those that carry the tag being looked at. */
    fun chats(conversations: List<Conversation>, tag: String?): List<Conversation> =
        if (tag == null) conversations else conversations.filter { TagRule.holds(tag, it.tags) }

    /** The first of a chat's tags, which are read out with its row; the list shows tags only under their own heading. */
    fun spoken(conversation: Conversation): List<String> = conversation.tags.take(SPOKEN_LIMIT)
}

/**
 * The tags in use among the chats the list shows. A chat whose deletion can still be undone is left out of the list,
 * so its tags are not counted; while none is, the store's own count is used, which it keeps.
 */
fun DrawerPresenter.tagsInUse(): List<TagCount> {
    val held = heldDelete.value ?: return conversationStore.tags
    return TagRule.counts(conversations.value.withoutHeld(held).map { it.tags })
}

/** The tags to list above the chats ([DrawerTags.listed]). */
fun DrawerPresenter.listedTags(): List<TagCount> = DrawerTags.listed(tagsInUse(), query.value, isProjectSelected = selectedProject() != null)

/** The tag whose chats alone are listed, as it is shown ([DrawerTags.selected]). */
fun DrawerPresenter.resolvedTag(): String? = DrawerTags.selected(tagsInUse(), selectedTag.value)

/** Narrows the list to the chats with one tag, or, for the tag already being looked at, lists every chat again. */
fun DrawerPresenter.selectTagAction(tag: String) {
    selectedTagState.value = if (resolvedTag()?.let(TagRule::key) == TagRule.key(tag)) null else tag
}

/** Goes back from a tag's chats to every chat. */
fun DrawerPresenter.clearTagAction() {
    selectedTagState.value = null
}

/**
 * The tag being looked at has changed, as the view tells: one that no chat carries any longer is forgotten, so that
 * it does not narrow the list again should a chat be given it later.
 */
fun DrawerPresenter.tagsChangedAction() {
    if (resolvedTag() == null) selectedTagState.value = null
}

/** Asks for the sheet that adds and removes a chat's tags. */
fun DrawerPresenter.tagsAction(id: ConversationId) = onTagsRequested(id)
