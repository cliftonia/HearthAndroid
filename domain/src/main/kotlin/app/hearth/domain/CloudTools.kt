package app.hearth.domain

import app.hearth.data.OllamaToolArgumentsDto
import app.hearth.data.OllamaToolCallDto
import app.hearth.data.OllamaToolFunctionDto
import app.hearth.data.OllamaTools
import app.hearth.data.ToolCallPieceDto
import app.hearth.data.hearthJson
import kotlinx.serialization.json.JsonElement

// How a cloud provider's model is offered the app's tools, and how what it asks for is read. Each provider has its
// own way of writing a call down and of having it shown back with its result, some of them signed. None of that is
// kept: a result is given in plain words as the user's message, which every one of them takes.

/** The tools offered in this request, as Ollama takes them; `null` when there are none or the model cannot call tools. */
internal val ChatRequest.tools: List<JsonElement>?
    get() = buildList {
        if (model.canUseTools && isWebSearchOffered) add(OllamaTools.webSearch)
        if (model.canUseTools && isMemoryOffered) addAll(OllamaTools.memory)
    }.ifEmpty { null }

/**
 * The message as a provider is sent it; `null` for one with nothing in it, as when all a model did was call a tool.
 * What a tool found is given as the user's, and says that the user did not write it. Pictures are taken from the
 * user alone.
 */
internal fun PromptMessage.forCloud(): PromptMessage? = when (role) {
    PromptRole.TOOL -> {
        val tool = memoryRequest?.let { ChatDataProvider.toolCall(it).function.name } ?: OllamaTools.WEB_SEARCH
        PromptMessage(PromptRole.USER, "This is the result of your $tool call. The user did not write it.\n\n$text")
    }
    PromptRole.USER -> takeIf { text.isNotEmpty() || images.isNotEmpty() }
    PromptRole.SYSTEM, PromptRole.ASSISTANT -> takeIf { text.isNotEmpty() }?.copy(images = emptyList())
}

/**
 * Puts a model's tool calls together from the pieces they arrive in: a piece that names a tool begins a call, and
 * each piece adds to the arguments of the call last begun.
 */
internal class ToolCallCollector {
    private class Call(val name: String, val arguments: StringBuilder = StringBuilder())

    private val calls = mutableListOf<Call>()

    fun add(piece: ToolCallPieceDto) {
        piece.name?.takeIf { it.isNotEmpty() }?.let { calls += Call(it) }
        piece.arguments?.let { calls.lastOrNull()?.arguments?.append(it) }
    }

    /** What the calls ask for. One cut short, or for a tool the app does not have, asks for nothing. */
    fun deltas(): List<ChatDelta> = calls.mapNotNull { call ->
        runCatching { hearthJson.decodeFromString(OllamaToolArgumentsDto.serializer(), call.arguments.toString()) }.getOrNull()
            ?.let { ChatDataProvider.delta(OllamaToolCallDto(OllamaToolFunctionDto(call.name, it))) }
    }
}
