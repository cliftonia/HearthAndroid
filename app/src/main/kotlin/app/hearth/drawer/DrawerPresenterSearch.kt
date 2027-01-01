package app.hearth.drawer

import android.util.Log
import app.hearth.domain.ChatSearchResult
import app.hearth.domain.ChatSearchScope
import app.hearth.domain.Conversation
import app.hearth.domain.ProjectId
import app.hearth.shared.withoutHeld
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

// Searching the chats: the words typed are searched for once the typing pauses, and what is found is listed best
// first in place of the dated groups. The chats found by what they mean follow, when searching by meaning is on.

private const val SEARCH_TAG = "DrawerSearch"

/** The words typed, without the spaces around them. */
private val DrawerPresenter.searchedQuery: String get() = query.value.trim()

/** What a search is made for: the words, and the project and the tag whose chats alone are wanted. */
private data class DrawerSearchWanted(val query: String, val projectId: ProjectId?, val tag: String?)

/** What would be searched for now, by which a search that has answered is told from one that was overtaken. */
private fun DrawerPresenter.wanted() = DrawerSearchWanted(searchedQuery, selectedProject()?.id, resolvedTag())

/** The chats that are searched: those saved, without one whose deletion can still be undone. */
private val DrawerPresenter.searchedConversations: List<Conversation> get() = conversations.value.withoutHeld(heldDelete.value)

/**
 * What the search is run again for. The view calls [searchAction] whenever it changes. While the list is out of
 * sight the chats are left out of it, so that a chat saved then starts no search.
 */
fun DrawerPresenter.searchKey(): DrawerSearchKey {
    val query = searchedQuery
    val isOnScreen = isOnScreen()
    return DrawerSearchKey(
        query = query,
        projectId = selectedProject()?.id,
        tag = resolvedTag(),
        isOnScreen = isOnScreen,
        stamps = if (query.isEmpty() || !isOnScreen) emptyList() else searchedConversations.map { it.modifiedAt },
    )
}

/**
 * Searches the chats again for whatever else than the words typed the search depends on ([searchKey]), as the view
 * asks: a chat changed, another project or tag is looked at, or the list came into sight. While the list is out of sight
 * no search is begun for these, and one under way is left to finish.
 */
fun DrawerPresenter.searchAction() {
    if (isOnScreen() || searchedQuery.isEmpty()) searchTyped()
}

/**
 * Searches the chats for the words typed, once the typing has paused, in place of whatever search was under way.
 * With nothing typed the list goes back to what it always shows, at once. Every search waits the same pause,
 * whatever asked for it: a reply being written saves its chat many times a second, and each save would otherwise
 * have every chat read again.
 *
 * It is called for every change to the words typed, wherever the list is thought to be: words are typed only into
 * a field that can be seen. What a search found is shown only if it is still what is being searched for when it
 * arrives; if it is not, the search is made again for what is, so the words in the field never rest on what an
 * earlier search found. A search that fails is noted, without a word of any chat, and lists nothing.
 *
 * The chats found by what they mean are asked for in the same task, once those the words found are shown, so a
 * search typed over is cancelled before it shows any ([showRelated]).
 */
internal fun DrawerPresenter.searchTyped() {
    searchJob?.cancel()
    // A search that was overtaken leaves the waiting to the one that overtook it.
    relatedPendingState.value = false
    val query = searchedQuery
    if (query.isEmpty()) {
        searchJob = null
        searchResultsState.value = null
        relatedResultsState.value = emptyList()
        search.forget()
        return
    }
    // While a tag's chats are being looked at, only they are searched: the search is given every chat and told the
    // tag, as it is told the project, so that it need not read the chats again when either changes.
    val conversations = searchedConversations
    val wanted = DrawerSearchWanted(query, selectedProject()?.id, resolvedTag())
    searchJob = scope.launch {
        delay(DrawerSearch.DEBOUNCE_MILLIS)
        val found = try {
            search.results(query, conversations, ChatSearchScope.of(wanted.projectId, wanted.tag))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Throwable) {
            // An error too, not only an exception: a text too deep for the regex engine ends in a StackOverflowError.
            Log.e(SEARCH_TAG, "Searching the chats failed: ${failure.javaClass.simpleName}")
            emptyList()
        }
        // A search that was overtaken while it ran says nothing: the one that overtook it will.
        ensureActive()
        if (wanted != wanted()) {
            searchTyped()
            return@launch
        }
        searchResultsState.value = rows(found)
        // What was related to the words before is not related to these.
        relatedResultsState.value = emptyList()
        showRelated(wanted, DrawerTags.chats(conversations, wanted.tag), found)
    }
}

/**
 * Asks for the chats that mean something close to the words searched for, leaving out those the words found, and
 * lists them beneath those. They are looked for among the chats given: every chat, or those of the tag being looked
 * at. The chats the words found are shown first and never wait for these; until these come, it is not said that no
 * chat was found. What comes for words that are no longer the ones typed is not shown, and a search that fails is
 * noted by its kind alone and lists nothing.
 */
private suspend fun DrawerPresenter.showRelated(wanted: DrawerSearchWanted, conversations: List<Conversation>, found: List<ChatSearchResult>) {
    relatedPendingState.value = true
    val related = try {
        search.related(wanted.query, conversations, wanted.projectId, found.map { it.conversationId }.toSet())
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Throwable) {
        Log.e(SEARCH_TAG, "Searching the chats by meaning failed: ${failure.javaClass.simpleName}")
        emptyList()
    }
    // A search that was overtaken leaves the waiting to the one that overtook it.
    currentCoroutineContext().ensureActive()
    relatedPendingState.value = false
    if (wanted != wanted()) return
    relatedResultsState.value = rows(related)
}

/** What was found as rows of the list. A chat that has gone since it was found, or is being deleted, is left out. */
private fun DrawerPresenter.rows(results: List<ChatSearchResult>): List<DrawerSearchResult> {
    val saved = searchedConversations.associateBy { it.id }
    val known = projects.value.map { it.id }.toSet()
    return results.mapNotNull { result ->
        val conversation = saved[result.conversationId] ?: return@mapNotNull null
        val match = result.match?.let { DrawerSearchMatch(it.messageId, it.role, it.snippet.text, it.snippet.emphasis) }
        // A chat found by one of its tags alone says so, where the line of a message would be. One found in a message
        // too shows the message, which a tap can jump to.
        DrawerSearchResult(DrawerRow(conversation, isInProject = conversation.projectId in known), match, result.tag.takeIf { match == null })
    }
}
