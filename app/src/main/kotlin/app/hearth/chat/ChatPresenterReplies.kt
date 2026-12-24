package app.hearth.chat

import android.util.Log
import app.hearth.domain.ChatInteractor
import app.hearth.domain.ChatModel
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.MemoryOutcome
import app.hearth.domain.Message
import app.hearth.domain.MessageRole
import app.hearth.domain.ReplyStyle
import app.hearth.domain.SearchMode
import app.hearth.domain.SpokenReplyFeed
import app.hearth.domain.droppingShownVersion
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
    if (style == ReplyStyle.CHAT) suggestFollowUps(model)
}

/**
 * Streams one reply into the conversation, piece by piece, reading it aloud as it comes if that is asked for.
 *
 * [previous] is the reply this one is another attempt at, whose versions it keeps behind it. [onDelta] receives
 * each piece of the reply's text, for a voice conversation to speak.
 */
internal suspend fun ChatPresenter.reply(model: ChatModel, style: ReplyStyle, previous: Message? = null, onDelta: ((String) -> Unit)? = null) {
    val settings = dependencies.settingsStore.settings.value
    val conversation = state.value.conversation
    val visit = this.visit
    val canRemember = settings.allowsMemory(conversation)
    var reply = previous?.startingNewVersion(now()) ?: Message(role = MessageRole.ASSISTANT, text = "", createdAt = now())
    var thinkingSince: Long? = null
    state.update {
        it.copy(
            conversation = conversation.copy(messages = conversation.messages + reply),
            isStreaming = true,
            searchingFor = null,
            hasSearchFailed = false,
            followUps = emptyList(),
            memoryNotice = null,
            error = null,
        )
    }
    val turn = ChatInteractor.Turn(
        history = conversation.messages,
        model = model,
        settings = settings,
        searchMode = searchMode(model),
        memories = if (canRemember) dependencies.memoryStore.memories.value else emptyList(),
        remember = if (canRemember) { request -> dependencies.memoryStore.apply(request, isFromUser = false) } else null,
        isPrivate = conversation.isPrivate,
        style = style,
        project = chatProject,
    )
    stopSpeaking()
    val narration: SpokenReplyFeed? = if (style == ReplyStyle.CHAT) beginNarration(reply.id) else null
    try {
        dependencies.chat.run(turn).collect { event ->
            when (event) {
                is ChatInteractor.Event.Searching -> state.update { it.copy(searchingFor = event.query) }
                is ChatInteractor.Event.Sources -> reply = reply.copy(sources = event.sources)
                is ChatInteractor.Event.SearchFailed -> state.update { it.copy(hasSearchFailed = true) }
                is ChatInteractor.Event.MemoryChanged -> if (event.outcome !is MemoryOutcome.Refused) {
                    state.update { it.copy(memoryNotice = event.outcome) }
                }
                is ChatInteractor.Event.Thinking -> {
                    thinkingSince = thinkingSince ?: now()
                    reply = reply.copy(thinking = reply.thinking + event.text)
                }
                is ChatInteractor.Event.Text -> {
                    val since = thinkingSince
                    if (since != null && reply.thinkingSeconds == null) {
                        reply = reply.copy(thinkingSeconds = ((now() - since) / 1000).toInt())
                    }
                    reply = reply.copy(text = reply.text + event.text)
                    onDelta?.invoke(event.text)
                    narration?.append(event.text)
                }
            }
            state.update { current ->
                current.copy(
                    conversation = current.conversation.replacing(reply),
                    searchingFor = if (event is ChatInteractor.Event.Searching) current.searchingFor else null,
                )
            }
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
            finish(conversation, reply, visit)
            announceReplyFinished(reply.id)
        }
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
        if (isReopened) rejoin(asked, kept) else saveLeft(asked.copy(messages = asked.messages + listOfNotNull(kept), updatedAt = now()))
        return
    }
    state.update { current ->
        val isBlank = reply.text.isEmpty() && reply.thinking.isEmpty()
        val earlier = reply.droppingShownVersion()
        val messages = when {
            !isBlank -> current.conversation.messages
            earlier != null -> current.conversation.replacing(earlier).messages
            else -> current.conversation.messages.filter { it.id != reply.id }
        }
        current.copy(conversation = current.conversation.copy(messages = messages, updatedAt = now()), isStreaming = false, searchingFor = null, researchStep = null)
    }
    save(state.value.conversation)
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
 */
internal suspend fun ChatPresenter.rejoin(asked: Conversation, answer: Message?) {
    val turn = listOfNotNull(asked.messages.lastOrNull(), answer)
    val known = asked.messages.map { it.id }.toSet()
    state.update { current ->
        if (current.conversation.id != asked.id) return@update current
        val held = current.conversation.messages.map { it.id }.toSet()
        val messages = current.conversation.messages.map { message -> answer?.takeIf { it.id == message.id } ?: message }
        val place = messages.indexOfLast { it.id in known } + 1
        val missing = turn.filter { it.id !in held }
        current.copy(conversation = current.conversation.copy(messages = messages.take(place) + missing + messages.drop(place), updatedAt = now()))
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
    val title = try {
        dependencies.chat.title(text, model, dependencies.settingsStore.settings.value)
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
    val questions = try {
        dependencies.chat.followUps(conversation.messages, model, settings)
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
