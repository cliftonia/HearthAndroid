package app.hearth.domain

import app.hearth.data.CloudAddressError
import app.hearth.data.HttpError
import app.hearth.data.SyncChangesDto
import app.hearth.data.SyncEnvelopeDto
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Keeps this device's chats, projects, memories and scheduled tasks in step with a Hearth Hub: one sync is a pull of what changed on
 * the hub, applied through the stores, then a push of what changed here.
 *
 * What to do with each item is [SyncPlanner]'s decision; this carries it out. Private chats are never read for
 * sending, and a chat whose reply is still being written is neither replaced nor sent until it is finished. It is
 * run from the main thread, like the stores it changes; bodies are built and read on [background]. The log holds
 * counts and kinds of failure, never a title, a message, an address or a token.
 */
class SyncInteractor(
    internal val stores: Stores,
    internal val provider: SyncDataProvider,
    /** Whether a chat is being written to right now, as while a reply streams in. */
    internal val isBusy: (ConversationId) -> Boolean = { false },
    /** Told which items another device's changes were applied to, so a screen showing one can show the new copy. */
    internal val didApplyRemote: (Set<SyncItemKey>) -> Unit = {},
    /**
     * Told of chats a scheduled task filed that this device had never held, as they arrive. Not told on the first
     * contact with a hub, when everything already there arrives at once.
     */
    internal val didReceiveTaskChats: (List<Conversation>) -> Unit = {},
    internal val log: (String) -> Unit = {},
    internal val background: CoroutineContext = Dispatchers.Default,
) {
    /** The stores sync reads and changes. */
    class Stores(
        val conversations: ConversationStore,
        val projects: ProjectStore,
        val memories: MemoryStore,
        val sync: SyncStore,
        val tasks: TaskStore,
    )

    internal val planner = SyncPlanner()

    /**
     * Runs one sync: pull, then push. Returns how many items were too large to send, which stay on this device.
     *
     * @throws SyncError saying what went wrong, or `CancellationException` if the sync was stopped.
     */
    suspend fun sync(): Int {
        val url = stores.sync.settings.value.hubUrl ?: throw SyncError(SyncFailureKind.NotConfigured)
        val token = stores.sync.token()
        try {
            adoptNewlyKnownFields()
            pull(url, token)
            val tooLarge = push(url, token)
            stopIfHubChanged(url)
            stores.sync.persistJournal()
            return tooLarge
        } catch (failure: Exception) {
            // The journal was emptied as the address changed; what the run noted since is of the hub left behind.
            if (stores.sync.settings.value.hubUrl != url) stores.sync.updateJournal { it.forgettingHub() }
            withContext(NonCancellable) { stores.sync.persistJournal() }
            throw syncError(failure, hasToken = token != null)
        }
    }

    /** Stops a run whose hub is no longer the one the settings name, before what it brought back is noted. */
    internal fun stopIfHubChanged(url: String) {
        if (stores.sync.settings.value.hubUrl == url) return
        log("The hub changed while syncing; stopping")
        throw CancellationException("The hub changed while syncing")
    }

    /** Checks the hub at an address: that it answers, and that the token, or the lack of one, is let in. */
    suspend fun check(url: String, token: String?): SyncHubCheck = try {
        val health = provider.health(url)
        provider.changes(url, token, health.seq)
        SyncHubCheck.Reachable
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: Exception) {
        val kind = (syncError(failure, hasToken = token != null) as? SyncError)?.failure ?: SyncFailureKind.Unreachable
        log("Checking the hub failed: ${kind.name()}")
        SyncHubCheck.Failed(kind)
    }

    /** Takes every change on the hub after the saved cursor, page by page, saving the cursor after each. */
    private suspend fun pull(url: String, token: String?) {
        var applied = 0
        // Everything already on a hub arrives at once on first contact, which is no moment to announce any of it.
        var isFirstContact = stores.sync.journal.cursor == 0L
        var isLastPage = false
        while (!isLastPage) {
            val cursor = stores.sync.journal.cursor
            val page = provider.changes(url, token, cursor)
            currentCoroutineContext().ensureActive()
            stopIfHubChanged(url)
            val known = stores.sync.journal.hubId
            val isSameHub = page.hubId == known || (known == null && cursor == 0L)
            if (isSameHub) {
                val taken = take(page, cursor, url, announcesTaskChats = !isFirstContact)
                applied += taken.changed.size
                isLastPage = taken.isLast
            } else {
                // Another hub, or this one started afresh: start again from nothing, as on first contact.
                log("The hub's database changed; syncing from the start")
                stores.sync.updateJournal { it.forgettingHub() }
                isFirstContact = true
            }
        }
        log("Pulled changes; applied $applied")
    }

    /** What taking one page of changes came to: what it changed here, and whether to stop asking for more. */
    private class TakenPage(val changed: Set<SyncItemKey>, val isLast: Boolean)

    /** Applies one page of changes, moves the cursor past what was applied and tells the app what changed. */
    private suspend fun take(page: SyncChangesDto, cursor: Long, url: String, announcesTaskChats: Boolean): TakenPage {
        stores.sync.updateJournal { it.copy(hubId = page.hubId) }
        if (page.unreadable > 0) log("Passed over ${page.unreadable} changes that could not be read")
        val plan = planner.plan(page, cursor) { localState(it) }
        val held = stores.conversations.conversations.value.map { it.id }.toSet()
        val changed = mutableSetOf<SyncItemKey>()
        val heldAt = applyItems(page, url, changed)
        // The cursor stays before an item that must now wait, as it does before one the plan put off.
        val next = heldAt?.let { minOf(plan.cursor, maxOf(it, cursor)) } ?: plan.cursor
        stores.sync.updateJournal { it.copy(cursor = next) }
        stores.sync.persistJournal()
        if (changed.isNotEmpty()) didApplyRemote(changed)
        val taskChats = newTaskChats(changed, held)
        if (announcesTaskChats && taskChats.isNotEmpty()) didReceiveTaskChats(taskChats)
        return TakenPage(changed, isLast = !page.hasMore || plan.isHeldBack || heldAt != null)
    }

    /** Carries out a page's changes in order, noting in [changed] what each changed here. Where the cursor must wait, if anywhere. */
    private suspend fun applyItems(page: SyncChangesDto, url: String, changed: MutableSet<SyncItemKey>): Long? {
        var heldAt: Long? = null
        for (envelope in page.items) {
            stopIfHubChanged(url)
            // The page was weighed before any of it was applied, and applying takes time: a copy changed, or
            // begun to be written, since then is weighed again as its turn comes.
            val decision = decide(envelope)
            if (decision == SyncPlanner.PullDecision.LATER && heldAt == null) heldAt = envelope.seq - 1
            val applied = carryOut(decision, envelope)
            applied?.let(changed::add)
            // A chat begun to be written while its received copy was read was left alone, and waits like any other.
            val wasLeftAlone = decision == SyncPlanner.PullDecision.APPLY && applied == null
            if (wasLeftAlone && heldAt == null && decide(envelope) == SyncPlanner.PullDecision.LATER) heldAt = envelope.seq - 1
        }
        return heldAt
    }

    /** What to do with a received version, given what is held here at this moment. A kind this app does not sync is passed over. */
    internal fun decide(envelope: SyncEnvelopeDto): SyncPlanner.PullDecision {
        val local = localState(envelope) ?: return SyncPlanner.PullDecision.NOTHING
        return planner.decide(SyncStamp(envelope.updatedAt, envelope.updatedBy), envelope.deleted, local)
    }

    /** The chats among [changed] that a task filed and that were not among the chats [held] before. */
    private fun newTaskChats(changed: Set<SyncItemKey>, held: Set<ConversationId>): List<Conversation> =
        changed.conversationIds.filter { it !in held }.mapNotNull { stores.conversations.conversation(it) }.filter { it.taskId != null }

    internal companion object {
        /** The error to report for one that ended a sync. */
        fun syncError(failure: Throwable, hasToken: Boolean): Throwable = when {
            failure is CancellationException || failure is SyncError -> failure
            failure is HttpError.Status && failure.code == 401 ->
                SyncError(if (hasToken) SyncFailureKind.TokenRefused else SyncFailureKind.TokenNeeded)
            failure is HttpError.Status -> SyncError(SyncFailureKind.HubFailed(failure.code))
            failure is CloudAddressError -> SyncError(SyncFailureKind.AddressRefused)
            failure is IOException -> SyncError(SyncFailureKind.Unreachable)
            else -> SyncError(SyncFailureKind.Unreadable)
        }

        /** A failure's kind in a word for the log, with no detail that could hold an address. */
        fun SyncFailureKind.name(): String = when (this) {
            is SyncFailureKind.HubFailed -> "hub failed ($status)"
            is SyncFailureKind.TooLarge -> "too large ($count)"
            SyncFailureKind.NotConfigured -> "not configured"
            SyncFailureKind.Unreachable -> "unreachable"
            SyncFailureKind.AddressRefused -> "address refused"
            SyncFailureKind.TokenNeeded -> "token needed"
            SyncFailureKind.TokenRefused -> "token refused"
            SyncFailureKind.Unreadable -> "unreadable"
        }
    }
}
