package app.hearth.chat

import android.util.Log
import app.hearth.domain.ChatInteractor
import app.hearth.domain.ChatModel
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.MemoryOutcome
import app.hearth.domain.Message
import app.hearth.domain.MessageId
import app.hearth.domain.MessageRole
import app.hearth.domain.ReplyStyle
import app.hearth.domain.ResearchStepKind
import app.hearth.domain.SearchMode
import app.hearth.domain.SpokenReplyFeed
import app.hearth.domain.droppingShownVersion
import app.hearth.domain.keeping
import app.hearth.domain.startingNewVersion
import app.hearth.domain.titleAfterSending
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Making a reply: adding the message, streaming the answer, saving it, then naming the chat and suggesting what to ask next.

/** Adds the user's message and streams the reply. */
internal suspend fun ChatPresenter.submit(message: Message, style: ReplyStyle = ReplyStyle.CHAT, onDelta: ((String) -> Unit)? = null) {
    val model = state.value.selectedModel
    if (model == null) {
        state.update { it.copy(error = ErrorViewConfiguration(ErrorKind.NO_MODEL)) }
        return
    }
    val conversation = state.value.conversation
    val isFirstMessage = conversation.messages.isEmpty()
    val text = message.text.ifEmpty { message.documents.firstOrNull()?.name.orEmpty() }
    state.update {
        it.copy(
            conversation = conversation.copy(
                title = conversation.titleAfterSending(text),
                modelId = model.id,
                messages = conversation.messages + message,
            ),
        )
    }
    reply(model, style, onDelta = onDelta)
    when {
        !isFirstMessage -> Unit
        // A spoken reply is only finished being said once this returns, so the name is not waited for.
        style == ReplyStyle.VOICE -> namingJob = scope.launch { nameConversation(conversation.id, text, model) }
        else -> nameConversation(conversation.id, text, model)
    }
    if (style == ReplyStyle.CHAT) {
        summariseIfLong(model)
        suggestFollowUps(model)
    }
}

/**
 * Streams one reply into the conversation, piece by piece, reading it aloud as it comes if that is asked for.
 *
 * [previous] is the reply this one is another attempt at, whose versions it keeps behind it. [onDelta] receives
 * each piece of the reply's text, for a voice conversation to speak.
 */
internal suspend fun ChatPresenter.reply(model: ChatModel, style: ReplyStyle, previous: Message? = null, onDelta: ((String) -> Unit)? = null) {
    val conversation = state.value.conversation
    val visit = this.visit
    val written = WrittenReply(newReply(model, previous), now)
    beginReply(conversation, written.message)
    val turn = turn(model, style, conversation)
    stopSpeaking()
    val narration: SpokenReplyFeed? = if (style == ReplyStyle.CHAT) beginNarration(written.message.id) else null
    try {
        dependencies.chat.run(turn).collect { event ->
            written.take(event)
            if (event is ChatInteractor.Event.Text) {
                onDelta?.invoke(event.text)
                narration?.append(event.text)
            }
            show(event, written.message)
        }
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: Exception) {
        Log.e(ChatPresenter.TAG, "The reply failed: ${failure.javaClass.simpleName}")
        state.update { it.copy(error = ErrorViewConfiguration.from(failure)) }
    } finally {
        narration?.finish()
        // Whatever ended the reply, what arrived is kept and written down, even when the turn was cancelled.
        withContext(NonCancellable) {
            finish(conversation, written.message, visit)
            announceReplyFinished(written.message.id)
        }
    }
}

/**
 * A reply as it is written, for a chat's and a report's alike: what the model thinks and says is added to it, and how
 * long it thought before it spoke is timed.
 */
internal class WrittenReply(var message: Message, private val now: () -> Long) {
    private var thinkingSince: Long? = null

    fun think(text: String) {
        thinkingSince = thinkingSince ?: now()
        message = message.copy(thinking = message.thinking + text)
    }

    fun write(text: String) {
        val since = thinkingSince
        if (since != null && message.thinkingSeconds == null) {
            message = message.copy(thinkingSeconds = ((now() - since) / 1000).toInt())
        }
        message = message.copy(text = message.text + text)
    }
}

/** The empty reply a model is about to fill: a new version of [previous] when it is another attempt at that one. */
internal fun ChatPresenter.newReply(model: ChatModel, previous: Message?): Message =
    previous?.startingNewVersion(now(), writtenBy = model.id) ?: Message(role = MessageRole.ASSISTANT, text = "", createdAt = now(), modelId = model.id)

/**
 * Puts the reply about to be written at the end of the conversation, and clears from the screen what the last one
 * left there. A report begins at its first [researchStep].
 */
internal fun ChatPresenter.beginReply(conversation: Conversation, reply: Message, researchStep: ResearchStepKind? = null) {
    state.update {
        it.copy(
            conversation = conversation.copy(messages = conversation.messages + reply),
            isStreaming = true,
            researchStep = researchStep ?: it.researchStep,
            searchingFor = null,
            hasSearchFailed = false,
            followUps = emptyList(),
            memoryNotice = null,
            error = null,
        )
    }
}

/** What one turn is run with: the conversation as it stood when asked, and what of memory, search and the project goes with it. */
private fun ChatPresenter.turn(model: ChatModel, style: ReplyStyle, conversation: Conversation): ChatInteractor.Turn {
    val settings = turnSettings
    val canRemember = settings.allowsMemory(conversation)
    return ChatInteractor.Turn(
        history = conversation.messages,
        model = model,
        settings = settings,
        searchMode = searchMode(model),
        memories = if (canRemember) dependencies.memoryStore.memories.value else emptyList(),
        remember = if (canRemember) { request -> dependencies.memoryStore.apply(request, isFromUser = false) } else null,
        isPrivate = conversation.isPrivate,
        style = style,
        project = chatProject,
        persona = conversation.persona,
        isImported = conversation.isImported,
    )
}

/** Takes into the reply what an event of the turn adds to it. */
private fun WrittenReply.take(event: ChatInteractor.Event) {
    when (event) {
        is ChatInteractor.Event.Sources -> message = message.copy(sources = event.sources)
        is ChatInteractor.Event.DocumentSources -> message = message.copy(documentSources = event.sources)
        is ChatInteractor.Event.Thinking -> think(event.text)
        is ChatInteractor.Event.Text -> write(event.text)
        is ChatInteractor.Event.Statistics -> message = message.keeping(event.statistics)
        is ChatInteractor.Event.Searching, is ChatInteractor.Event.SearchFailed, is ChatInteractor.Event.MemoryChanged -> Unit
    }
}

/** Shows what an event of the turn changed: a search begun or failed, a memory changed, and the reply as it now stands. */
private fun ChatPresenter.show(event: ChatInteractor.Event, reply: Message) {
    when (event) {
        is ChatInteractor.Event.Searching -> state.update { it.copy(searchingFor = event.query) }
        is ChatInteractor.Event.SearchFailed -> state.update { it.copy(hasSearchFailed = true) }
        is ChatInteractor.Event.MemoryChanged -> if (event.outcome !is MemoryOutcome.Refused) {
            state.update { it.copy(memoryNotice = MemoryNotice.Changed(event.outcome)) }
        }
        is ChatInteractor.Event.Sources, is ChatInteractor.Event.DocumentSources, is ChatInteractor.Event.Thinking,
        is ChatInteractor.Event.Text, is ChatInteractor.Event.Statistics,
        -> Unit
    }
    state.update { current ->
        current.copy(
            conversation = current.conversation.replacingWritten(reply),
            searchingFor = if (event is ChatInteractor.Event.Searching) current.searchingFor else null,
        )
    }
}

/**
 * Ends a reply: one that came to nothing is dropped, and the conversation is saved. If it was another attempt at
 * an earlier reply, that earlier reply is shown again.
 *
 * [asked] is the conversation as the reply began, ending with the message it answers, and [visit] is the presenter's
 * count of conversations shown as it began. When another conversation has been opened meanwhile, [asked] is what is
 * saved, so that the message and what came of the reply are not lost. When the same conversation has been left and
 * opened again, it was read back without the turn, which is put back into it.
 */
internal suspend fun ChatPresenter.finish(asked: Conversation, reply: Message, visit: Int) {
    val isReopened = state.value.conversation.id == asked.id && visit != this.visit
    if (state.value.conversation.id != asked.id || isReopened) {
        val isBlank = reply.text.isEmpty() && reply.thinking.isEmpty()
        val kept = if (isBlank) reply.droppingShownVersion() else reply
        val left = asked.copy(messages = asked.messages + listOfNotNull(kept), updatedAt = now())
        val marks = takeLeftBookmarks(visit)
        if (isReopened) rejoin(asked, kept, marks) else saveLeft(left.bookmarkedAs(marks))
        onTurnEnded()
        return
    }
    state.update { current ->
        val isBlank = reply.text.isEmpty() && reply.thinking.isEmpty()
        val earlier = reply.droppingShownVersion()
        val messages = when {
            !isBlank -> current.conversation.messages
            earlier != null -> current.conversation.replacingWritten(earlier).messages
            else -> current.conversation.messages.filter { it.id != reply.id }
        }
        current.copy(
            conversation = current.conversation.copy(messages = messages, updatedAt = now()),
            isStreaming = false,
            searchingFor = null,
            researchStep = null,
        )
    }
    save(state.value.conversation)
    onTurnEnded()
}

/** Writes the conversation to disk, telling the user if it could not be kept. */
internal suspend fun ChatPresenter.save(conversation: Conversation) {
    try {
        dependencies.conversationStore.save(conversation)
    } catch (failure: IOException) {
        Log.e(ChatPresenter.TAG, "Saving the conversation failed: ${failure.javaClass.simpleName}")
        state.update { it.copy(error = ErrorViewConfiguration(ErrorKind.SAVE_FAILED)) }
    }
}

/**
 * Puts a turn back into its conversation, which was left and opened again before the turn had wound up, and saves it.
 *
 * [asked] is the conversation as the turn's answer began, ending with the message it answers. [answer] is what came
 * of the answer, if anything. Whichever of the two the open conversation lacks goes in after the last message it
 * shares with [asked]; an answer it already holds, as when it was asked for again, takes the place of the one held.
 * [marks] are the bookmarks the chat had on screen as it was left, which it was read back without.
 */
internal suspend fun ChatPresenter.rejoin(asked: Conversation, answer: Message?, marks: Map<MessageId, Long?> = emptyMap()) {
    val turn = listOfNotNull(asked.messages.lastOrNull(), answer)
    val known = asked.messages.map { it.id }.toSet()
    state.update { current ->
        if (current.conversation.id != asked.id) return@update current
        val held = current.conversation.messages.map { it.id }.toSet()
        val messages = current.conversation.messages.map { message -> answer?.takeIf { it.id == message.id } ?: message }
        val place = messages.indexOfLast { it.id in known } + 1
        val missing = turn.filter { it.id !in held }
        val rejoined = current.conversation.copy(messages = messages.take(place) + missing + messages.drop(place), updatedAt = now())
        current.copy(conversation = rejoined.bookmarkedAs(marks))
    }
    if (state.value.conversation.id == asked.id) save(state.value.conversation)
}

/**
 * Writes down a conversation that is no longer the open one. The open conversation is told nothing of it, so a
 * failure is only logged.
 */
internal suspend fun ChatPresenter.saveLeft(conversation: Conversation) {
    // A conversation that was deleted stays deleted, whatever its last turn had to add.
    if (conversation.id in deleted) return
    try {
        dependencies.conversationStore.save(conversation)
    } catch (failure: IOException) {
        Log.e(ChatPresenter.TAG, "Saving the conversation that was left failed: ${failure.javaClass.simpleName}")
    }
}

/** Swaps the opening words for a title the model writes. The opening words stand if it cannot. */
internal suspend fun ChatPresenter.nameConversation(id: ConversationId, text: String, model: ChatModel) {
    // A cloud provider's chat is named by the chat server where there is one, and not at all if that has no model.
    val writer = sideRequestModel(model) ?: return
    val title = try {
        dependencies.chat.title(text, writer, dependencies.settingsStore.settings.value)
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: Exception) {
        return
    }
    if (title.isBlank()) return
    conversationRenamed(id, title)
    try {
        dependencies.conversationStore.rename(id, title)
    } catch (failure: IOException) {
        Log.e(ChatPresenter.TAG, "Saving the title failed: ${failure.javaClass.simpleName}")
    }
}

/** Suggestions are an extra: when they cannot be had, the reply stands without them. */
internal suspend fun ChatPresenter.suggestFollowUps(model: ChatModel) {
    val settings = dependencies.settingsStore.settings.value
    val conversation = state.value.conversation
    if (!settings.isFollowUpsEnabled || state.value.error != null) return
    val writer = sideRequestModel(model) ?: return
    val questions = try {
        dependencies.chat.followUps(conversation.messages, writer, settings)
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: Exception) {
        return
    }
    state.update { if (it.conversation.id == conversation.id && !it.isStreaming) it.copy(followUps = questions) else it }
}

/** A model that can call tools searches when it chooses; any other only when the user has switched search on. */
private fun ChatPresenter.searchMode(model: ChatModel): SearchMode = when {
    dependencies.settingsStore.settings.value.searchUrl == null -> SearchMode.OFF
    model.canUseTools -> SearchMode.AUTOMATIC
    state.value.isSearchForced -> SearchMode.ALWAYS
    else -> SearchMode.OFF
}
