package app.hearth.tags

import android.util.Log
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.ConversationStore
import app.hearth.domain.TagRule
import app.hearth.domain.addTags
import app.hearth.domain.removeTag
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the tags sheet tells the coordinator: that it should close. */
interface TagsPresenterDelegate {
    fun tagsPresenterDidFinish()
}

/**
 * Adds tags to one chat and takes them from it. Every change is saved as it is made; there is nothing to confirm.
 *
 * What is typed is looked at in the same step as the change to it, and the field is only ever rewritten there: the
 * saving alone waits, so no letter typed meanwhile is written over.
 */
class TagsPresenter(private val scope: CoroutineScope, private val conversationStore: ConversationStore) {
    private val state = MutableStateFlow(TagsViewModel())
    val viewModel: StateFlow<TagsViewModel> = state.asStateFlow()

    /** The saved chats, by which the sheet counts its rows again and learns that its chat has gone. */
    val conversations: StateFlow<List<Conversation>> = conversationStore.conversations
    var delegate: TagsPresenterDelegate? = null

    /** The change being saved, which also waits for those begun before it, and says whether all of them were saved. */
    private var lastChange: Deferred<Boolean>? = null

    /**
     * How often the sheet has been opened, and the opening Done was last asked to end while it still waits to: a second
     * Done then changes nothing, and one that ends late never closes a sheet opened since.
     */
    private var openings = 0
    private var closingOpening: Int? = null

    // What the sheet shows

    /**
     * The tags the sheet listed when it opened, each with its chats counted as they now stand and ticked where the
     * chat carries it. Which rows there are and their order do not change while the sheet is open, so no row moves or
     * goes from under a finger: a tag no chat carries any longer stays, unticked, with no chats.
     */
    fun rows(): List<TagRowViewConfiguration> {
        val own = chatTags()
        val inUse = conversationStore.tags.associateBy { it.key }
        return state.value.listedTags.map { listed ->
            val counted = inUse[TagRule.key(listed)]
            TagRowViewConfiguration(counted?.name ?: listed, counted?.count ?: 0, isOn = TagRule.holds(listed, own))
        }
    }

    /** Whether the chat carries as many tags as a chat may, so that no more can be added. */
    val isFull: Boolean get() = chatTags().size >= TagRule.MAXIMUM_COUNT

    /** Whether the chat being tagged is no longer among the saved chats, as when another device deleted it while the sheet was open. */
    val isChatGone: Boolean get() = state.value.conversationId?.let { conversationStore.conversation(it) == null } ?: false

    /** The tags of the chat being tagged; none once the chat has gone. */
    private fun chatTags(): List<String> = state.value.conversationId?.let(conversationStore::conversation)?.tags.orEmpty()

    // Opening

    /**
     * Readies the sheet for a chat before it opens, and settles the rows it lists until it closes: every tag in use,
     * in the store's order, the chat's own first and then the rest.
     */
    fun begin(conversationId: ConversationId) {
        openings += 1
        val own = conversationStore.conversation(conversationId)?.tags.orEmpty()
        val (carried, others) = conversationStore.tags.map { it.name }.partition { TagRule.holds(it, own) }
        state.value = TagsViewModel(conversationId, listedTags = carried + others)
    }

    // Typing

    /**
     * Takes what has been typed. A comma or a line break ends a tag: what stands before the last of them is added to
     * the chat, and only what follows it stays in the field, set here and now, before anything is saved.
     */
    fun draftAction(text: String) {
        val parts = TagRule.finished(text)
        state.update { it.copy(draft = parts?.second ?: text) }
        if (parts != null) add(parts.first)
    }

    /** Adds what is in the field, as the keyboard's Done and Enter ask, and empties it in the same step. */
    fun submitAction() {
        takeDraft()?.let(::add)
    }

    /** Empties the field and gives what was in it; `null` if that held no tag. */
    private fun takeDraft(): String? {
        val typed = state.value.draft
        state.update { it.copy(draft = "") }
        return typed.takeIf { TagRule.tags(it).isNotEmpty() }
    }

    // Changing the chat's tags

    /**
     * Adds the tags typed to the chat and saves it. A tag the sheet did not list is listed first, at the top of the
     * chat's own. If they cannot be saved they are put back in the field, unless something else has been typed there
     * meanwhile. If the chat has gone the sheet closes.
     */
    private fun add(typed: String) {
        val conversationId = state.value.conversationId ?: return
        if (closeIfChatGone()) return
        val opening = openings
        save {
            val isSaved = written { conversationStore.addTags(typed, conversationId) }
            // The sheet may have been opened for another chat while this one was written.
            if (opening == openings) if (isSaved) list(typed) else state.update { it.copy(draft = it.draft.ifEmpty { typed }) }
            isSaved
        }
    }

    /** Lists the tags typed that the chat now carries and the sheet did not list, first. */
    private fun list(typed: String) {
        val typedKeys = TagRule.tags(typed).map(TagRule::key).toSet()
        val own = chatTags()
        state.update { shown ->
            val listed = shown.listedTags.map(TagRule::key).toSet()
            shown.copy(listedTags = own.filter { TagRule.key(it) in typedKeys && TagRule.key(it) !in listed } + shown.listedTags)
        }
    }

    /** Gives the chat a tag it does not carry, or takes away one it does. If the chat has gone the sheet closes. */
    fun toggleAction(row: TagRowViewConfiguration) {
        val conversationId = state.value.conversationId ?: return
        if (closeIfChatGone()) return
        save {
            written { if (row.isOn) conversationStore.removeTag(row.name, conversationId) else conversationStore.addTags(row.name, conversationId) }
        }
    }

    /** Begins a change, which Done waits for together with those still being saved. */
    private fun save(change: suspend () -> Boolean) {
        val earlier = lastChange?.takeIf { it.isActive }
        lastChange = scope.async {
            val isSaved = change()
            (earlier?.await() ?: true) && isSaved
        }
    }

    /** Makes a change to the saved chats, and says so if it could not be saved. Whether it was. */
    private suspend fun written(change: suspend () -> Unit): Boolean = try {
        change()
        true
    } catch (failure: IOException) {
        Log.e(TAG, "Changing a chat's tags failed: ${failure.javaClass.simpleName}")
        state.update { it.copy(error = ErrorViewConfiguration(ErrorKind.CHANGE_FAILED)) }
        false
    }

    // Closing

    /**
     * Closes the sheet, as Done, the back button and a swipe down ask, once a tag typed but not yet entered has been
     * added and every change still being saved has been. If one cannot be saved the sheet stays open, says so, and has
     * what was typed in its field again.
     */
    fun closeAction() {
        val opening = openings
        if (closingOpening == opening || closeIfChatGone()) return
        val pending = takeDraft()
        pending?.let(::add)
        val saving = lastChange?.takeIf { pending != null || it.isActive }
        if (saving == null) {
            delegate?.tagsPresenterDidFinish()
            return
        }
        closingOpening = opening
        scope.launch {
            val isSaved = saving.await()
            if (opening != openings) return@launch
            closingOpening = null
            if (isSaved) delegate?.tagsPresenterDidFinish() else state.update { it.copy(refusedClosings = it.refusedClosings + 1) }
        }
    }

    /** The chats have changed, as the view tells: a sheet whose chat has gone closes. */
    fun chatChangedAction() {
        closeIfChatGone()
    }

    fun dismissErrorAction() = state.update { it.copy(error = null) }

    /** Closes the sheet if the chat it tags has gone. Whether it had. */
    private fun closeIfChatGone(): Boolean {
        if (!isChatGone) return false
        state.update { it.copy(draft = "") }
        delegate?.tagsPresenterDidFinish()
        return true
    }

    private companion object {
        const val TAG = "TagsPresenter"
    }
}
