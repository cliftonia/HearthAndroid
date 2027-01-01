package app.hearth.tags

import app.hearth.domain.ConversationId
import app.hearth.domain.TagRule
import app.hearth.shared.ErrorViewConfiguration

/** The tags sheet's own state: the chat being tagged, the rows it lists and the tag being typed. */
data class TagsViewModel(
    /** The chat whose tags are shown. `null` until the sheet has been opened for one. */
    val conversationId: ConversationId? = null,
    /**
     * The tags the sheet lists, in the order of its rows and as they were spelled when listed. Settled when the sheet
     * opens; a tag typed that was not among them is put first.
     */
    val listedTags: List<String> = emptyList(),
    /** What has been typed into the field, not yet added. */
    val draft: String = "",
    /** That a tag could not be saved. */
    val error: ErrorViewConfiguration? = null,
    /**
     * How often the sheet was asked to close and could not, since the tag still in its field could not be saved. The
     * sheet, which a swipe or the back button has by then put away, comes up again at each.
     */
    val refusedClosings: Int = 0,
)

/** One tag in the sheet: its name, how many chats carry it, and whether this chat does. */
data class TagRowViewConfiguration(
    val name: String,
    /** How many chats carry the tag, this one included. */
    val count: Int,
    /** Whether the chat being tagged carries it. */
    val isOn: Boolean,
) {
    /** What tells one row from another: the tag without its case. */
    val key: String = TagRule.key(name)
}
