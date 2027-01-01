package app.hearth.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Whether the chat server answered when it was last asked. Unknown until it has been asked, or while no address is set. */
enum class ServerReachability { UNKNOWN, REACHABLE, UNREACHABLE }

/**
 * The models there are to chat with, shared by the chat, the drawer and the settings: the chat server's, and after
 * them those of the cloud providers the user has set up.
 *
 * Like every store, it is changed from the main thread only; its state is read anywhere through the flows.
 *
 * @param cloud The cloud providers, whose models are listed after the server's. One store of models follows one of these.
 */
class ModelStore(val cloud: CloudProviderStore, private val fetchModels: suspend (String) -> List<ChatModel>) {
    /** The chat server's models alone, with no cloud provider set up. */
    constructor(fetchModels: suspend (String) -> List<ChatModel>) : this(CloudProviderStore(CloudProviderDataProvider.inMemory()), fetchModels)

    private val serverState = MutableStateFlow<List<ChatModel>>(emptyList())
    private val modelState = MutableStateFlow(cloud.models)
    private val reachabilityState = MutableStateFlow(ServerReachability.UNKNOWN)

    /** The chat server's models alone, its own first and then those it passes on to a cloud. */
    val serverModels: StateFlow<List<ChatModel>> = serverState.asStateFlow()

    /** Every model: the chat server's, then each cloud provider's. */
    val models: StateFlow<List<ChatModel>> = modelState.asStateFlow()

    /** Whether the chat server answered. The cloud providers each keep their own account (`CloudProviderStore`). */
    val reachability: StateFlow<ServerReachability> = reachabilityState.asStateFlow()

    init {
        cloud.onChange = ::publish
    }

    private fun publish() {
        modelState.value = serverState.value + cloud.models
    }

    /**
     * Asks the server for its models afresh, local ones first and each group by name, and at the same time any cloud
     * provider that has not listed its models yet.
     *
     * Throws a [ChatError], and nothing else, when no address is set, the server cannot be asked or its answer
     * cannot be read; the cloud providers have been asked all the same, and keep their own failures. The server's
     * models known from an earlier asking are kept when the server cannot be reached, and cleared when there is no
     * address.
     */
    suspend fun refresh(settings: ServerSettings) = coroutineScope {
        val asking = launch { cloud.refresh(onlyMissing = true) }
        val failure = try {
            refreshServer(settings)
            null
        } catch (failure: ChatError) {
            failure
        }
        asking.join()
        failure?.let { throw it }
    }

    private suspend fun refreshServer(settings: ServerSettings) {
        val baseUrl = settings.ollamaUrl
        if (baseUrl == null) {
            serverState.value = emptyList()
            publish()
            reachabilityState.value = ServerReachability.UNKNOWN
            throw ChatError.ServerNotConfigured
        }
        try {
            serverState.value = fetchModels(baseUrl).sortedWith(compareBy({ it.isCloud }, { it.displayName }))
            publish()
            reachabilityState.value = ServerReachability.REACHABLE
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            reachabilityState.value = ServerReachability.UNREACHABLE
            // Whatever went wrong, callers are promised a ChatError: one with no meaning of its own is the server's.
            throw remapping(failure) as? ChatError ?: ChatError.Server(failure.message ?: failure.javaClass.simpleName)
        }
    }

    /** The model with this identifier, if it is still listed. */
    fun model(id: ModelId?): ChatModel? = modelState.value.firstOrNull { it.id == id }
}
