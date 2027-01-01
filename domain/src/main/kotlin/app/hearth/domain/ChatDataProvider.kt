package app.hearth.domain

import app.hearth.data.OllamaChatChunkDto
import app.hearth.data.OllamaChatRequestDto
import app.hearth.data.OllamaMessageDto
import app.hearth.data.OllamaModelDto
import app.hearth.data.OllamaOptionsDto
import app.hearth.data.OllamaService
import app.hearth.data.OllamaToolArgumentsDto
import app.hearth.data.OllamaToolCallDto
import app.hearth.data.OllamaToolFunctionDto
import app.hearth.data.OllamaTools
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transform

/**
 * The models as the domain sees them, wherever they are found. Each function takes the chat server's address first,
 * which a cloud provider's model does not need: the model's identifier says where it is found (`ChatRouter`).
 */
class ChatDataProvider(
    /** The models the chat server can hold a conversation with. The cloud providers' are asked for by their store. */
    val fetchModels: suspend (String) -> List<ChatModel>,
    /** A reply as it is written, piece by piece. */
    val streamChat: (String?, ChatRequest) -> Flow<ChatDelta>,
    /** A whole reply at once, for short jobs such as naming a conversation. */
    val complete: suspend (String?, ChatRequest) -> String,
    /** The most tokens the given model can take in at once; `null` when that is not known. */
    val contextLimit: suspend (String?, ChatModel) -> Int? = { _, _ -> null },
) {
    companion object {
        /** The provider that talks to a real Ollama server, and to the cloud providers the user has keys for. */
        fun live(cloud: CloudProviderDataProvider): ChatDataProvider = live(OllamaService(), cloud)

        internal fun live(service: OllamaService, cloud: CloudProviderDataProvider = CloudProviderDataProvider.inMemory()): ChatDataProvider =
            routed(ChatRouter(server = ollama(service), cloud = cloud.transport, endpoint = cloud::endpoint))

        /** Sends each request by the transport its model is found at. */
        fun routed(router: ChatRouter): ChatDataProvider = ChatDataProvider(
            fetchModels = { serverUrl -> router.server.fetchModels(CloudEndpoint(serverUrl)) },
            streamChat = { serverUrl, request ->
                flow {
                    val route = router.route(request.model, serverUrl)
                    emitAll(route.transport.streamChat(route.endpoint, request))
                }
            },
            complete = { serverUrl, request ->
                val route = router.route(request.model, serverUrl)
                route.transport.complete(route.endpoint, request)
            },
            contextLimit = { serverUrl, model ->
                val route = try {
                    router.route(model, serverUrl)
                } catch (_: ChatError) {
                    null
                }
                route?.let { it.transport.contextLimit(it.endpoint, model) }
            },
        )

        /** The transport that talks to an Ollama server. */
        internal fun ollama(service: OllamaService): ChatTransport {
            val contexts = ContextRoomCache { baseUrl, model ->
                val shown = service.showModel(baseUrl, model.raw)
                ModelContext(limit = shown.contextLength, fixed = shown.fixedContextLength)
            }
            return ChatTransport(
                fetchModels = { endpoint -> service.fetchModels(endpoint.baseUrl).mapNotNull(::chatModel) },
                streamChat = { endpoint, request ->
                    flow {
                        val room = contexts.room(request, endpoint.baseUrl)
                        emitAll(service.streamChat(endpoint.baseUrl, requestDto(request, stream = true, room = room)))
                    }.transform { chunk ->
                        chunk.message?.thinking?.takeIf { it.isNotEmpty() }?.let { emit(ChatDelta.Thinking(it)) }
                        chunk.message?.content?.takeIf { it.isNotEmpty() }?.let { emit(ChatDelta.Text(it)) }
                        chunk.message?.toolCalls.orEmpty().mapNotNull(::delta).forEach { emit(it) }
                        statistics(chunk)?.let { emit(ChatDelta.Statistics(it)) }
                    }
                },
                complete = { endpoint, request ->
                    val room = contexts.room(request, endpoint.baseUrl)
                    service.chat(endpoint.baseUrl, requestDto(request, stream = false, room = room)).message?.content.orEmpty()
                },
                contextLimit = { endpoint, model -> contexts.limit(model.id, endpoint.baseUrl) },
            )
        }

        /**
         * The figures on the last piece of a streamed reply; `null` for a piece that carries none, as every piece
         * before the last does, and as the last does from a server that does not report them.
         */
        internal fun statistics(chunk: OllamaChatChunkDto): ReplyStatistics? = ReplyStatistics(
            outputTokens = chunk.evalCount,
            generationSeconds = chunk.evalDurationNanoseconds?.let { it / NANOSECONDS_PER_SECOND },
            promptTokens = chunk.promptEvalCount,
        ).takeUnless { it.isEmpty }

        private const val NANOSECONDS_PER_SECOND = 1_000_000_000.0

        /** `null` for models that cannot hold a conversation, such as embedding models. */
        internal fun chatModel(dto: OllamaModelDto): ChatModel? {
            val capabilities = dto.capabilities?.toSet() ?: setOf("completion")
            if ("completion" !in capabilities) return null
            return ChatModel(
                id = ModelId(dto.name),
                isCloud = dto.remoteHost != null,
                parameterSize = dto.details?.parameterSize,
                canThink = "thinking" in capabilities,
                canSee = "vision" in capabilities,
                canUseTools = "tools" in capabilities,
            )
        }

        /** The request a tool call stands for; `null` for a call the app does not know or that lacks what it needs. */
        internal fun delta(call: OllamaToolCallDto): ChatDelta? {
            val arguments = call.function.arguments
            val text = arguments.text?.takeIf { it.isNotEmpty() }
            val id = arguments.id?.takeIf { it.isNotEmpty() }?.let(::MemoryId)
            return when (call.function.name) {
                OllamaTools.WEB_SEARCH -> arguments.query?.takeIf { it.isNotEmpty() }?.let { query ->
                    val kind = if (arguments.category == OllamaTools.NEWS_CATEGORY) SearchKind.NEWS else SearchKind.GENERAL
                    ChatDelta.SearchRequested(SearchRequest(query, kind))
                }
                OllamaTools.SAVE_MEMORY -> text?.let { ChatDelta.MemoryRequested(MemoryRequest.Save(it)) }
                OllamaTools.UPDATE_MEMORY -> if (id != null && text != null) ChatDelta.MemoryRequested(MemoryRequest.Update(id, text)) else null
                OllamaTools.DELETE_MEMORY -> id?.let { ChatDelta.MemoryRequested(MemoryRequest.Delete(it)) }
                else -> null
            }
        }

        /**
         * The request as Ollama takes it. Tools and thinking are offered only to models that have them. [room] is how
         * many tokens of conversation to ask the server to make room for; `null` leaves the server to its own size.
         */
        internal fun requestDto(request: ChatRequest, stream: Boolean, room: Int? = null): OllamaChatRequestDto {
            val canUseTools = request.model.canUseTools
            val tools = buildList {
                if (canUseTools && request.isWebSearchOffered) add(OllamaTools.webSearch)
                if (canUseTools && request.isMemoryOffered) addAll(OllamaTools.memory)
            }
            val think = when {
                !request.model.canThink -> null
                request.thinking == ThinkingLevel.OFF -> OllamaTools.thinkSwitch(false)
                else -> OllamaTools.thinkLevel(request.thinking.name.lowercase())
            }
            return OllamaChatRequestDto(
                model = request.model.id.raw,
                messages = request.messages.map(::messageDto),
                stream = stream,
                think = think,
                tools = tools.ifEmpty { null },
                options = room?.let(::OllamaOptionsDto),
            )
        }

        /** One message as Ollama takes it, with the tool calls it made or the tool it is the result of. */
        private fun messageDto(message: PromptMessage): OllamaMessageDto {
            val isToolResult = message.role == PromptRole.TOOL
            val memoryCall = message.memoryRequest?.let(::toolCall)
            val calls = message.searchQueries.map { query ->
                OllamaToolCallDto(OllamaToolFunctionDto(OllamaTools.WEB_SEARCH, OllamaToolArgumentsDto(query = query)))
            } + listOfNotNull(memoryCall)
            return OllamaMessageDto(
                role = message.role.name.lowercase(),
                content = message.text,
                images = message.images.ifEmpty { null },
                toolCalls = calls.takeIf { !isToolResult && it.isNotEmpty() },
                toolName = if (isToolResult) memoryCall?.function?.name ?: OllamaTools.WEB_SEARCH else null,
            )
        }

        /** A memory change written back as the tool call the model made to ask for it. */
        private fun toolCall(request: MemoryRequest): OllamaToolCallDto = when (request) {
            is MemoryRequest.Save -> OllamaToolCallDto(OllamaToolFunctionDto(OllamaTools.SAVE_MEMORY, OllamaToolArgumentsDto(text = request.text)))
            is MemoryRequest.Update -> OllamaToolCallDto(
                OllamaToolFunctionDto(OllamaTools.UPDATE_MEMORY, OllamaToolArgumentsDto(text = request.text, id = request.id.raw)),
            )
            is MemoryRequest.Delete -> OllamaToolCallDto(OllamaToolFunctionDto(OllamaTools.DELETE_MEMORY, OllamaToolArgumentsDto(id = request.id.raw)))
        }
    }
}
