package app.hearth.domain

import kotlinx.coroutines.withContext

// Summarising the older turns of a long chat, so that later requests need not carry all of it.

/** A summary of the earlier part of a chat, and the message it is to be kept on. */
data class ContextCheckpoint(
    /** The first message still sent word for word; the summary covers everything before it. */
    val messageId: MessageId,
    val summary: String,
)

/**
 * Roughly how many tokens a message takes up when it is sent: its text with any attached files, and the pictures the
 * user showed. It is the figure [ContextRoom] sizes a request by, worked out from lengths alone
 * ([PromptBuilder.textLength]): the text that is sent is not built to be measured.
 */
fun estimatedTokens(message: Message): Int = ContextRoom.tokens(
    characters = PromptBuilder.textLength(message),
    images = if (message.role == MessageRole.USER) message.images.size else 0,
)

/**
 * Summarises the older turns of the chat if it has grown long.
 *
 * When a chat is due is reckoned from [model], the one the chat is sent to. The summary is written by [writer], which
 * may be another (`SideRequestRule`), and one request for it carries no more than the smaller of the two can read.
 *
 * The request is not streamed, offers no tools and asks for no thinking. `null` when the chat is short enough as it
 * stands, when nothing older than its recent turns is left to summarise, or when the model wrote nothing.
 *
 * Deciding what to summarise and wording the request read the whole chat through, so both are done away from the
 * caller's thread ([ChatInteractor.background]).
 */
suspend fun ChatInteractor.contextCheckpoint(
    history: List<Message>,
    model: ChatModel,
    settings: ServerSettings,
    writer: ChatModel = model,
): ContextCheckpoint? {
    val baseUrl = settings.chatUrl(writer)
    val limit = chat.contextLimit(settings.ollamaUrl, model)
    val writerLimit = if (writer == model) null else chat.contextLimit(baseUrl, writer)
    val (firstKeptId, prompt) = withContext(background) {
        ChatCompactor.plan(history, limit, ::estimatedTokens, writerLimit)?.let { plan ->
            plan.firstKeptId to PromptBuilder(instructions = "").summaryPrompt(plan.summarised, plan.previousSummary)
        }
    } ?: return null
    val request = ChatRequest(writer, listOf(PromptMessage(PromptRole.USER, prompt)), ThinkingLevel.OFF)
    val summary = chat.complete(baseUrl, request).trim()
    if (summary.isEmpty()) return null
    return ContextCheckpoint(messageId = firstKeptId, summary = summary.clipped(MAXIMUM_SUMMARY_LENGTH))
}
