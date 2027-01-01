package app.hearth.domain

import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/**
 * Runs one turn of a conversation: the model's streamed reply, with any web searches and memory changes along the way.
 *
 * @param background Where the prompt is built, with the cutting and matching of a project's long files, where a
 *   reply's citations are read, and where the side requests read a long chat through to word what they ask
 *   (`ChatInteractorSummary.kt`, `ChatInteractorMemoryNotes.kt`): away from the main thread.
 */
class ChatInteractor(
    internal val chat: ChatDataProvider,
    private val search: SearchDataProvider,
    private val now: () -> Long = System::currentTimeMillis,
    internal val background: CoroutineContext = Dispatchers.Default,
    /** Where a project's reference files are read from, and found by meaning. */
    internal val files: ProjectFilesProvider = ProjectFilesProvider(),
) {
    /** What happens during a turn, in the order it happens. */
    sealed interface Event {
        /** A web search has begun for this query. */
        data class Searching(val query: String) : Event

        /** Every source found so far in this turn. */
        data class Sources(val sources: List<SearchSource>) : Event

        /** A search could not be made; the reply goes on without it. */
        data object SearchFailed : Event

        /** What became of a change the model asked to make to its memory. */
        data class MemoryChanged(val outcome: MemoryOutcome) : Event

        /** A little more of the model's reasoning. */
        data class Thinking(val text: String) : Event

        /** A little more of the reply itself. */
        data class Text(val text: String) : Event

        /**
         * The passages of the project's reference files the reply cited, once it is written: reported only for a turn
         * that was given numbered passages and asked to cite them, and then even when it cited none.
         */
        data class DocumentSources(val sources: List<DocumentSource>) : Event

        /** The turn's figures, once the reply has finished: reported last, and only where the server gave any. */
        data class Statistics(val statistics: ReplyStatistics) : Event
    }

    /** Everything one turn is run with. */
    class Turn(
        /** The conversation so far, ending with the message to be answered. */
        val history: List<Message>,
        val model: ChatModel,
        val settings: ServerSettings,
        val searchMode: SearchMode,
        /** What is remembered about the user, to be carried into this turn. */
        val memories: List<Memory> = emptyList(),
        /** Makes a change to what is remembered. `null` when the model may not change it. */
        val remember: (suspend (MemoryRequest) -> MemoryOutcome)? = null,
        /** Whether the conversation is private; the model is then told that nothing here will be remembered. */
        val isPrivate: Boolean = false,
        val style: ReplyStyle = ReplyStyle.CHAT,
        /** The project the conversation belongs to, if any; its instructions and reference files go into the turn. */
        val project: Project? = null,
        /** The role the conversation was given when a persona was chosen for it, if one was. */
        val persona: ChatPersona? = null,
        /** Whether the conversation was brought in from another service's export, which closes memory to it. */
        val isImported: Boolean = false,
    )

    /** How far a turn has got: what has been said to the model, what has been found, and what allowance is used. */
    private class Progress(
        val messages: MutableList<PromptMessage>,
        val sources: MutableList<SearchSource>,
        /** When the model was first asked, from which the wait for its first word is counted. */
        val startedAt: Long,
        /** How many numbers the passages of reference files took, which results searched for later are numbered on from. */
        val numbersTaken: Int = 0,
    ) {
        /** The reply as far as it has been written, in which its citations are read once it is finished. */
        val reply = StringBuilder()
        var searchRounds = 0
        var memoryWrites = 0

        /** The server's figures for the calls made so far, summed. */
        var statistics = ReplyStatistics()

        /** When the first word of the turn arrived. */
        var firstWordAt: Long? = null

        /** The figures of the whole turn; `null` when the server gave none. */
        val finalStatistics: ReplyStatistics?
            get() = if (statistics.isEmpty) null else statistics.timed(firstWordAt?.let { (it - startedAt) / MILLISECONDS_PER_SECOND })
    }

    /** A turn once its settings are read: where to ask, and what the model may be offered. */
    private class Plan(
        val turn: Turn,
        /** The chat server's address; `null` while none is set, which a cloud provider's model does not need. */
        val baseUrl: String?,
        val searchUrl: String?,
        /** Whether the model may search for itself. */
        val isAutomatic: Boolean,
        val canRemember: Boolean,
        val builder: PromptBuilder,
        val thinking: ThinkingLevel,
    )

    /**
     * Streams the reply. Along the way the model may stop to ask for a web search or to change what it
     * remembers; each request is carried out, its result handed back, and the model carries on until it
     * answers or has used its allowance. A turn that finishes reports its figures last, where the server gave any; one
     * that is stopped ends quietly, and keeps none.
     */
    fun run(turn: Turn): Flow<Event> = flow {
        // The project's files are read, and passages of them found, before the prompt is built: building it is not
        // a thing that can wait for a server.
        val projectFiles = projectFiles(turn)
        val plan = plan(turn, projectFiles)
        val upfront = searchedUpfront(plan)
        val citations = PassageCitations(projectFiles, firstNumber = upfront.size + 1, style = turn.style)
        // Long files are cut into passages and matched against the question here, which is not work for the thread
        // the reply is collected on.
        val messages = withContext(background) {
            plan.builder.messages(
                turn.history,
                upfront,
                now(),
                offersSearch = plan.isAutomatic,
                offersMemory = plan.canRemember && upfront.isEmpty(),
                style = turn.style,
            )
        }
        val progress = Progress(messages.toMutableList(), upfront, startedAt = now(), numbersTaken = citations.numbersTaken)
        // Keeps what the model writes after it stops to act apart from what it wrote before.
        val joiner = ReplyJoiner()
        var requests = 0
        do {
            requests += 1
            joiner.modelResumes()
            val hasActed = round(plan, progress, joiner)
        } while (hasActed && requests < MAXIMUM_REQUESTS)
        currentCoroutineContext().ensureActive()
        withContext(background) { citations.sources(progress.reply.toString()) }?.let { emit(Event.DocumentSources(it)) }
        progress.finalStatistics?.let { emit(Event.Statistics(it)) }
    }.catch { throw remapping(it) }

    private fun plan(turn: Turn, projectFiles: ProjectFiles): Plan {
        val baseUrl = turn.settings.chatUrl(turn.model)
        val searchUrl = turn.settings.searchUrl
        return Plan(
            turn,
            baseUrl,
            searchUrl,
            isAutomatic = turn.searchMode == SearchMode.AUTOMATIC && searchUrl != null && turn.model.canUseTools,
            canRemember = turn.remember != null && turn.model.canUseTools && !carriesOutsideText(turn.history, turn.project, turn.isImported),
            builder = PromptBuilder(
                turn.settings.customInstructions,
                turn.memories,
                turn.isPrivate,
                turn.project,
                profile = turn.settings.profile,
                persona = turn.persona,
                projectFiles = projectFiles,
            ),
            // A spoken reply should come quickly, so the model is not asked to think first.
            thinking = if (turn.style == ReplyStyle.CHAT) turn.settings.thinkingLevel else ThinkingLevel.OFF,
        )
    }

    /** Searches before the model is asked, where every message is to be searched for. */
    private suspend fun FlowCollector<Event>.searchedUpfront(plan: Plan): MutableList<SearchSource> {
        val upfront = mutableListOf<SearchSource>()
        val searchUrl = plan.searchUrl
        if (plan.turn.searchMode == SearchMode.ALWAYS && searchUrl != null) {
            plan.builder.searchQuery(plan.turn.history)?.let { query ->
                upfront += found(SearchRequest(query), searchUrl, emptyList())
                emit(Event.Sources(upfront.toList()))
            }
        }
        return upfront
    }

    /** Asks the model once and carries out what it asked for. Whether it asked for anything, and so is to be asked again. */
    private suspend fun FlowCollector<Event>.round(plan: Plan, progress: Progress, joiner: ReplyJoiner): Boolean {
        val offersSearch = plan.isAutomatic && progress.searchRounds < MAXIMUM_SEARCH_ROUNDS
        // Once anything from the web is in the turn, memory is closed: a web page must not be able to plant a memory.
        val offersMemory = plan.canRemember && progress.sources.isEmpty() && progress.memoryWrites < MAXIMUM_MEMORY_WRITES
        val request = ChatRequest(plan.turn.model, progress.messages.toList(), plan.thinking, offersSearch, offersMemory)
        val searches = mutableListOf<SearchRequest>()
        val memoryChanges = mutableListOf<MemoryRequest>()
        chat.streamChat(plan.baseUrl, request).collect { delta ->
            when (delta) {
                is ChatDelta.Thinking -> {
                    progress.firstWordAt = progress.firstWordAt ?: now()
                    emit(Event.Thinking(delta.text))
                }
                is ChatDelta.Text -> {
                    progress.firstWordAt = progress.firstWordAt ?: now()
                    val written = joiner.join(delta.text)
                    progress.reply.append(written)
                    emit(Event.Text(written))
                }
                is ChatDelta.SearchRequested -> searches += delta.request
                is ChatDelta.MemoryRequested -> memoryChanges += delta.request
                is ChatDelta.Statistics -> progress.statistics = progress.statistics.adding(delta.statistics)
            }
        }
        val hasRemembered = offersMemory && remembered(plan, memoryChanges, progress)
        val hasSearched = offersSearch && searched(plan, searches, progress)
        return hasRemembered || hasSearched
    }

    /** Makes the changes to memory the model asked for, as far as its allowance goes. Whether it asked for any. */
    private suspend fun FlowCollector<Event>.remembered(plan: Plan, changes: List<MemoryRequest>, progress: Progress): Boolean {
        val remember = plan.turn.remember
        if (remember == null || changes.isEmpty()) return false
        for (change in changes.take(MAXIMUM_MEMORY_WRITES - progress.memoryWrites)) {
            val outcome = remember(change)
            progress.memoryWrites += 1
            emit(Event.MemoryChanged(outcome))
            progress.messages += PromptMessage(PromptRole.ASSISTANT, "", memoryRequest = change)
            progress.messages += PromptMessage(PromptRole.TOOL, resultText(outcome), memoryRequest = change)
        }
        return true
    }

    /** Makes the searches the model asked for and hands it what they found. Whether it asked for any. */
    private suspend fun FlowCollector<Event>.searched(plan: Plan, searches: List<SearchRequest>, progress: Progress): Boolean {
        val searchUrl = plan.searchUrl
        if (searchUrl == null || searches.isEmpty()) return false
        progress.searchRounds += 1
        val fresh = mutableListOf<SearchSource>()
        for (search in searches) {
            fresh += found(search, searchUrl, progress.sources + fresh)
        }
        val pages = if (plan.turn.settings.isPageReadingEnabled) pageTexts(fresh) else emptyMap()
        val results = plan.builder.searchResultsText(
            fresh,
            // Numbered on from the passages of files the turn began with, so that a number is one thing.
            numberedFrom = progress.numbersTaken + progress.sources.size + 1,
            pages = pages,
            isLastSearch = progress.searchRounds >= MAXIMUM_SEARCH_ROUNDS,
        )
        progress.messages += PromptMessage(PromptRole.ASSISTANT, "", searchQueries = searches.map { it.query })
        progress.messages += PromptMessage(PromptRole.TOOL, results)
        progress.sources += fresh
        emit(Event.Sources(progress.sources.toList()))
        return true
    }

    /** A few words naming the conversation, written by the model. */
    suspend fun title(userText: String, model: ChatModel, settings: ServerSettings): String {
        val baseUrl = settings.chatUrl(model)
        val prompt = "Write a title of at most five words for a conversation that begins with the message below. " +
            "Reply with the title only, without quotes or a full stop.\n\n${userText.clipped(600)}"
        val answer = chat.complete(baseUrl, ChatRequest(model, listOf(PromptMessage(PromptRole.USER, prompt)), ThinkingLevel.OFF))
        return generatedTitle(answer)
    }

    /** Questions the user might ask next, written by the model. Empty when there is nothing to go on. */
    suspend fun followUps(history: List<Message>, model: ChatModel, settings: ServerSettings): List<String> {
        val transformer = FollowUpTransformer()
        if (settings.ollamaUrl == null && model.isOnServer) return emptyList()
        val baseUrl = settings.ollamaUrl
        val prompt = transformer.prompt(history) ?: return emptyList()
        return transformer.questions(chat.complete(baseUrl, ChatRequest(model, listOf(PromptMessage(PromptRole.USER, prompt)), ThinkingLevel.OFF)))
    }

    /**
     * Searches the web and returns the leading results not already in [known]. A failed search is reported
     * and the turn carries on without it: the reply matters more.
     */
    private suspend fun FlowCollector<Event>.found(request: SearchRequest, searchUrl: String, known: List<SearchSource>): List<SearchSource> {
        emit(Event.Searching(request.query))
        return try {
            search.search(searchUrl, request).filter { result -> known.none { it.url == result.url } }.take(MAXIMUM_SOURCES)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emit(Event.SearchFailed)
            emptyList()
        }
    }

    /**
     * Reads the pages behind the leading results, all at once. A page that cannot be read is simply
     * left out: the result's snippet still stands, and the reply matters more than any one page.
     */
    private suspend fun pageTexts(sources: List<SearchSource>): Map<String, String> = coroutineScope {
        sources.take(MAXIMUM_PAGES_READ).map { source ->
            async {
                val html = try {
                    search.fetchPage(source.url)
                } catch (_: IOException) {
                    null
                }
                // A page can be a megabyte of markup, so it is read through away from the main thread.
                val text = html?.let { withContext(Dispatchers.Default) { HtmlTextTransformer().text(it, PAGE_EXCERPT_LENGTH) } }
                source.url to text?.takeIf { it.length > 200 }
            }
        }.awaitAll().mapNotNull { (url, text) -> text?.let { url to it } }.toMap()
    }

    companion object {
        /**
         * Whether a conversation puts anything in front of the model that the user did not type.
         *
         * Memory is written only from what the user types. A file, a photo (which may hold text) or a web search
         * anywhere in the conversation stays in front of the model for the rest of it, so memory is allowed only
         * while the conversation holds nothing but plain typed text and replies to it. A project's reference files
         * are in front of the model in the same way, so a project that has any closes memory too; a project with
         * instructions alone does not, since the user typed those. A chat brought in from another service's export
         * holds replies written elsewhere, from whatever that service read, so it closes memory as well.
         */
        fun carriesOutsideText(history: List<Message>, project: Project?, isImported: Boolean = false): Boolean = isImported ||
            history.any { it.sources.isNotEmpty() || it.documents.isNotEmpty() || it.images.isNotEmpty() } ||
            project?.documents?.isNotEmpty() == true

        /** How many results are kept from one search. */
        private const val MAXIMUM_SOURCES = 5

        /** How many times in one turn the model may go back to the web before it must answer. */
        private const val MAXIMUM_SEARCH_ROUNDS = 3

        /** How many of a search's results have their pages read, and how much text is taken from each. */
        private const val MAXIMUM_PAGES_READ = 3
        private const val PAGE_EXCERPT_LENGTH = 2500

        /** How many changes to its memory the model may make in one turn. */
        private const val MAXIMUM_MEMORY_WRITES = 2

        /** How many times the model is called in one turn, whatever it keeps asking for. */
        private const val MAXIMUM_REQUESTS = 7

        private const val MILLISECONDS_PER_SECOND = 1000.0

        /** What the model is told became of its request, so that it can carry on. */
        internal fun resultText(outcome: MemoryOutcome): String = when (outcome) {
            is MemoryOutcome.Saved -> "Saved as ${outcome.memory.id.raw}. Carry on with your reply."
            is MemoryOutcome.Updated -> "Updated ${outcome.memory.id.raw}. Carry on with your reply."
            is MemoryOutcome.Deleted -> "Forgot ${outcome.memory.id.raw}. Carry on with your reply."
            is MemoryOutcome.Refused -> when (outcome.reason) {
                MemoryRefusal.EMPTY -> "Nothing was saved: the memory was empty."
                MemoryRefusal.ALREADY_SAVED -> "That is already remembered. Carry on with your reply."
                MemoryRefusal.FULL -> "Memory is full. Update or delete an entry instead, or carry on."
                MemoryRefusal.NOT_FOUND -> "There is no memory with that id. Carry on with your reply."
                MemoryRefusal.WRITTEN_BY_USER ->
                    "The user wrote that memory themselves, so only they can change it, in Settings. Tell them so, then carry on."
                MemoryRefusal.NOT_STORED -> "The memory could not be stored just now. Carry on with your reply."
            }
        }
    }
}
