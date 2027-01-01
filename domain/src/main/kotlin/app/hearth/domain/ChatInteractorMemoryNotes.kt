package app.hearth.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

// Two side requests about what is remembered: learning ways of working from one chat, and tidying the list.

/**
 * The ways of working a conversation shows, written by the model as notes beginning "How to"; empty when it finds
 * none worth keeping, or none that is not already remembered.
 *
 * The request is not streamed, offers no tools and asks for no thinking. A long chat is sent as its requests are:
 * from the message its summary is kept on, and without its pictures. Wording the request reads the chat through,
 * so it is done away from the caller's thread ([ChatInteractor.background]).
 */
suspend fun ChatInteractor.lessons(history: List<Message>, memories: List<Memory>, model: ChatModel, settings: ServerSettings): List<String> {
    val prompt = withContext(background) { PromptBuilder(instructions = "").lessonsPrompt(ChatCompactor.sent(history).messages, memories) }
    return MemoryLessons().notes(answer(prompt, model, settings), memories)
}

/**
 * What the model proposes to change to make the list of memories tidier; `null` when its answer is refused or would
 * change nothing. Nothing is changed here.
 *
 * The request is not streamed, offers no tools and asks for no thinking.
 */
suspend fun ChatInteractor.tidyPlan(memories: List<Memory>, model: ChatModel, settings: ServerSettings): MemoryTidyPlan? {
    val tidy = MemoryTidy()
    return tidy.notes(answer(PromptBuilder.tidyPrompt(memories), model, settings), memories)?.let { tidy.plan(it, memories) }
}

/**
 * The model's whole answer to one plain request: not streamed, offered no tools and asked for no thinking. A failure
 * of the server is given its meaning.
 */
private suspend fun ChatInteractor.answer(prompt: String, model: ChatModel, settings: ServerSettings): String {
    return try {
        chat.complete(settings.chatUrl(model), ChatRequest(model, listOf(PromptMessage(PromptRole.USER, prompt)), ThinkingLevel.OFF))
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: Exception) {
        throw remapping(failure)
    }
}
