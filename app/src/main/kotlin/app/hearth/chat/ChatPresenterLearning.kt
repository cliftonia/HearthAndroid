package app.hearth.chat

import android.util.Log
import app.hearth.domain.ChatInteractor
import app.hearth.domain.ChatModel
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.MemoryOutcome
import app.hearth.domain.MemoryRefusal
import app.hearth.domain.MemoryRequest
import app.hearth.domain.MessageRole
import app.hearth.domain.Project
import app.hearth.domain.ServerSettings
import app.hearth.domain.lessons
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

// Learning from the open chat, when the user asks from its menu: the model is asked once what the chat shows about
// how the user wants a kind of task done, and what it notes is remembered as a memory a model saved would be.

/** What is said under the latest reply about memory. */
sealed interface MemoryNotice {
    /** A reply remembered, changed or forgot something. */
    data class Changed(val outcome: MemoryOutcome) : MemoryNotice

    /** The chat is being learned from at this moment. */
    data object Learning : MemoryNotice

    /** This many ways of working were learned from the chat. */
    data class Learned(val count: Int) : MemoryNotice

    /** The chat was learned from, and showed nothing new. */
    data object NothingLearned : MemoryNotice
}

/** How a chat was learned from: how many notes were remembered, and what went wrong, if anything did. */
private data class LearnedLessons(val savedCount: Int = 0, val error: ErrorViewConfiguration? = null)

/**
 * Whether the chat can be learned from: it has a reply, and it may use memory, which a private chat may not and no
 * chat may while memory is switched off.
 *
 * A chat that holds a file, a photo or a web search, belongs to a project with reference files, or was imported from
 * another service, cannot be learned from either. A reply in such a chat is not given the memory tools, so that text
 * from outside cannot be remembered, and learning would hand the same text to a model that is asked what to remember.
 */
fun ChatViewModel.canLearn(settings: ServerSettings, project: Project?): Boolean =
    settings.allowsMemory(conversation) &&
        !ChatInteractor.carriesOutsideText(conversation.messages, project, conversation.isImported) &&
        conversation.messages.any { it.role == MessageRole.ASSISTANT && it.text.isNotEmpty() }

/** Whether the open chat is being learned from, which is when it is not to be asked again. */
val ChatViewModel.isLearningFromChat: Boolean
    get() = conversation.id in learningChatIds

/**
 * The line under the latest reply: what was just remembered, changed or forgotten, or, with nothing newer to say,
 * that the open chat is being learned from. That it is being learned from is said in that chat only.
 */
val ChatViewModel.shownMemoryNotice: MemoryNotice?
    get() = memoryNotice ?: MemoryNotice.Learning.takeIf { isLearningFromChat }

/**
 * Asks the chat's model what the open chat shows about how the user works, and remembers what it notes.
 *
 * One request at a time for each chat, and none while a reply is being written. Opening another chat does not give
 * it up, but that it is under way, and what came of it, is only said in the chat it was asked in.
 */
fun ChatPresenter.learnFromChatAction() {
    val current = state.value
    val conversation = current.conversation
    val canLearn = current.canLearn(dependencies.settingsStore.settings.value, chatProject)
    if (!canLearn || current.isStreaming || conversation.id in learnJobs) return
    // What is learned from a cloud provider's chat is worked out by the chat server where there is one.
    val model = current.selectedModel?.let(::sideRequestModel)
    if (model == null) {
        state.update { it.copy(error = ErrorViewConfiguration(ErrorKind.NO_MODEL)) }
        return
    }
    // Whatever was last said under the reply makes way for the line that says the chat is being learned from.
    state.update { it.copy(learningChatIds = it.learningChatIds + conversation.id, memoryNotice = null) }
    learnJobs[conversation.id] = scope.launch {
        try {
            learn(conversation, model)?.let { show(it, conversation.id) }
        } finally {
            learnJobs.remove(conversation.id)
            state.update { it.copy(learningChatIds = it.learningChatIds - conversation.id) }
        }
    }
}

/** Gives up whatever is being learned and waits for it to end, so that nothing is remembered after everything has been erased. */
internal suspend fun ChatPresenter.settleLearning() {
    learnJobs.values.toList().forEach { it.cancelAndJoin() }
}

/**
 * Gives up what is being learned from one chat, so that nothing is remembered from a chat after it has been deleted.
 * What is being learned from any other chat carries on.
 */
internal fun ChatPresenter.cancelLearning(id: ConversationId) {
    learnJobs[id]?.cancel()
}

/**
 * Asks for the notes and remembers them. `null` when memory was switched off while the request was on its way, in
 * which case nothing is remembered and nothing said.
 */
private suspend fun ChatPresenter.learn(conversation: Conversation, model: ChatModel): LearnedLessons? {
    val store = dependencies.memoryStore
    return try {
        val notes = dependencies.chat.lessons(conversation.messages, store.memories.value, model, dependencies.settingsStore.settings.value)
        if (!coroutineContext.isActive || !dependencies.settingsStore.settings.value.isMemoryEnabled) null else remember(notes)
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: Exception) {
        Log.e(ChatPresenter.TAG, "Learning from the chat failed: ${failure.javaClass.simpleName}")
        // The banner's retry asks for the last reply again, which is not what failed.
        LearnedLessons(error = ErrorViewConfiguration.from(failure).withoutRetry)
    }
}

/**
 * Remembers each note as a memory saved by a model, counting only those that were kept. It stops at the first that
 * cannot be: memory is full, or the list could not be written.
 */
private suspend fun ChatPresenter.remember(notes: List<String>): LearnedLessons {
    var savedCount = 0
    for (note in notes) {
        val outcome = dependencies.memoryStore.apply(MemoryRequest.Save(note), isFromUser = false)
        val stopped = when ((outcome as? MemoryOutcome.Refused)?.reason) {
            MemoryRefusal.FULL -> ErrorKind.MEMORY_FULL
            MemoryRefusal.NOT_STORED -> ErrorKind.MEMORY_NOT_STORED
            else -> null
        }
        if (stopped != null) return LearnedLessons(savedCount, ErrorViewConfiguration(stopped, isRetryOffered = false))
        if (outcome is MemoryOutcome.Saved) savedCount += 1
    }
    return LearnedLessons(savedCount)
}

/**
 * Says what came of learning, under the latest reply of the chat it was asked in: how many notes were remembered, or
 * that there was nothing new, and above the composer whatever went wrong. Nothing is said once another chat is open.
 */
private fun ChatPresenter.show(learned: LearnedLessons, id: ConversationId) = state.update { current ->
    if (current.conversation.id != id) return@update current
    val notice = when {
        learned.savedCount > 0 -> MemoryNotice.Learned(learned.savedCount)
        learned.error == null -> MemoryNotice.NothingLearned
        else -> current.memoryNotice
    }
    current.copy(memoryNotice = notice, error = learned.error ?: current.error)
}
