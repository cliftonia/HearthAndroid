package app.hearth.domain

import app.hearth.data.ApiKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow

/** Where a transport is to ask: an address, and for a cloud provider the user's key for it. */
class CloudEndpoint internal constructor(
    /** The address the service's paths are under. */
    val baseUrl: String,
    /** The key that goes with every request, kept in the type that will not write itself out; `null` where none is asked for. */
    internal val key: ApiKey?,
) {
    /** An address that is asked without a key, as the user's own chat server is. */
    constructor(baseUrl: String) : this(baseUrl, null)

    /** Whether a key goes with the requests. The key itself is never to be read here. */
    val hasKey: Boolean get() = key != null

    override fun equals(other: Any?): Boolean = other is CloudEndpoint && other.baseUrl == baseUrl && other.key == key

    override fun hashCode(): Int = baseUrl.hashCode()

    override fun toString(): String = "CloudEndpoint($baseUrl, key ${if (hasKey) "hidden" else "none"})"
}

/**
 * One way of reaching models: the user's own chat server, or one kind of cloud provider. Each speaks its own wire
 * format, and all of them look alike from here.
 */
class ChatTransport(
    /** The models that can hold a conversation, as the app describes them. */
    val fetchModels: suspend (CloudEndpoint) -> List<ChatModel>,
    /** A reply as it is written, piece by piece. */
    val streamChat: (CloudEndpoint, ChatRequest) -> Flow<ChatDelta>,
    /** A whole reply at once, for short jobs such as naming a conversation. */
    val complete: suspend (CloudEndpoint, ChatRequest) -> String,
    /** The most tokens the given model can take in at once; `null` when that is not known. */
    val contextLimit: suspend (CloudEndpoint, ChatModel) -> Int? = { _, _ -> null },
) {
    companion object {
        /** A transport that reaches nothing, where no provider is to be asked. */
        val unavailable: ChatTransport = ChatTransport(
            fetchModels = { throw ChatError.Cloud(CloudFailureKind.UNREACHABLE) },
            streamChat = { _, _ -> flow { throw ChatError.Cloud(CloudFailureKind.UNREACHABLE) } },
            complete = { _, _ -> throw ChatError.Cloud(CloudFailureKind.UNREACHABLE) },
        )

        /** The words of a reply, gathered from its stream; its thinking and its figures are left out. */
        internal suspend fun text(stream: Flow<ChatDelta>): String {
            val text = StringBuilder()
            stream.collect { delta -> if (delta is ChatDelta.Text) text.append(delta.text) }
            return text.toString()
        }

        /**
         * A cloud provider's reply with its figures added at the end: the token counts [read] returns, where the
         * provider gave any, and how long the reply took. A failure is given its meaning ([cloudRemapping]).
         */
        internal fun timedReply(now: () -> Long, read: suspend (emit: suspend (ChatDelta) -> Unit) -> TokenCounts?): Flow<ChatDelta> = flow {
            val startedAt = now()
            val tokens = read { emit(it) } ?: return@flow
            val seconds = (now() - startedAt) / MILLISECONDS_PER_SECOND
            emit(ChatDelta.Statistics(ReplyStatistics(outputTokens = tokens.output, generationSeconds = seconds, promptTokens = tokens.prompt)))
        }.catch { throw cloudRemapping(it) }

        private const val MILLISECONDS_PER_SECOND = 1000.0
    }
}

/** How many tokens a provider said a request read and its reply wrote. */
internal data class TokenCounts(val prompt: Int?, val output: Int?)

/**
 * Finds the transport for a model. The model's identifier says where it is found (`ModelAddress`): the chat server
 * at the address in the settings, or a cloud provider at its own address with the user's key.
 */
class ChatRouter(
    val server: ChatTransport,
    val cloud: (CloudProviderKind) -> ChatTransport,
    /** Where a provider is asked and with which key. Throws a [ChatError] for one that is not set up or may not be asked. */
    val endpoint: suspend (CloudProviderKind) -> CloudEndpoint,
    /** Whether the user has agreed to have chats sent to a recipient that is not their own server. */
    val isAllowed: (CloudRecipientKind) -> Boolean,
) {
    /** A transport and where it is to ask. */
    class Route(val transport: ChatTransport, val endpoint: CloudEndpoint)

    /**
     * Throws [ChatError.ServerNotConfigured] for a server's model while no address is set, and
     * [ChatError.NoModelSelected] for a model of a provider this app does not know, and [ChatError.ConsentNeeded] for
     * one whose recipient the user has not agreed to: none of them goes anywhere.
     */
    suspend fun route(model: ChatModel, serverUrl: String?): Route {
        if (CloudRecipientKind.of(model)?.let(isAllowed) == false) throw ChatError.ConsentNeeded
        return when (val source = ModelAddress.of(model.id).source) {
            ModelAddress.Source.Server -> Route(server, CloudEndpoint(serverUrl ?: throw ChatError.ServerNotConfigured))
            is ModelAddress.Source.Provider -> Route(cloud(source.kind), endpoint(source.kind))
            is ModelAddress.Source.UnknownProvider -> throw ChatError.NoModelSelected
        }
    }
}

/**
 * The address a request for this model takes with it: the chat server's, which a cloud provider's model does not
 * need. Throws [ChatError.ServerNotConfigured] for a server's model while no address is set.
 */
fun ServerSettings.chatUrl(model: ChatModel): String? {
    if (ollamaUrl == null && model.isOnServer) throw ChatError.ServerNotConfigured
    return ollamaUrl
}
