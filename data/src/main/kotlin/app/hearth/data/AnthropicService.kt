package app.hearth.data

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.Request

/** Talks to Anthropic's Messages API: lists its models and streams its replies. */
class AnthropicService internal constructor(private val client: OkHttpClient) {
    constructor() : this(CloudHttp.client)

    /** Every model the API lists, read page by page. Cancelling the caller closes the connection. */
    suspend fun fetchModels(endpoint: ChatEndpoint): List<AnthropicModelDto> {
        val models = mutableListOf<AnthropicModelDto>()
        var after: String? = null
        repeat(MAXIMUM_PAGES) {
            val body = CloudHttp.quick(client).cloudData(modelsRequest(endpoint, after), endpoint.key)
            val page = runCatching { hearthJson.decodeFromString(AnthropicModelListDto.serializer(), body) }.getOrNull() ?: throw HttpError.InvalidResponse()
            models += page.data
            after = page.lastId?.takeIf { page.hasMore == true } ?: return models
        }
        return models
    }

    /** The reply as it is written, one event per line of data. Cancelling the collector closes the connection. */
    fun streamMessages(endpoint: ChatEndpoint, request: AnthropicMessagesRequestDto): Flow<AnthropicStreamEventDto> = client.cloudEvents(
        key = endpoint.key,
        request = { messagesRequest(endpoint, request) },
        decode = { payload -> runCatching { hearthJson.decodeFromString(AnthropicStreamEventDto.serializer(), payload) }.getOrNull() },
        check = { event ->
            if (event.type == "error") throw CloudHttp.failure(event.error?.message, statuses[event.error?.type], endpoint.key)
        },
    )

    internal companion object {
        /** The version of the API the app was written against. */
        const val VERSION = "2026-10-21"
        private const val PAGE_SIZE = 1000

        /** How many pages of models are read at most, so that a list that never ends is not read without end. */
        private const val MAXIMUM_PAGES = 5

        /** The status each kind of failure reported inside a stream stands for. */
        private val statuses = mapOf(
            "authentication_error" to 401, "billing_error" to 402, "permission_error" to 403, "not_found_error" to 404,
            "rate_limit_error" to 429, "api_error" to 500, "timeout_error" to 504, "overloaded_error" to 529,
        )

        fun modelsRequest(endpoint: ChatEndpoint, after: String? = null): Request {
            val query = listOf("limit" to PAGE_SIZE.toString()) + listOfNotNull(after?.let { "after_id" to it })
            return endpoint.request("v1/models", query = query, headers = headers(endpoint))
        }

        fun messagesRequest(endpoint: ChatEndpoint, body: AnthropicMessagesRequestDto): Request =
            endpoint.request("v1/messages", headers = headers(endpoint), body = hearthJson.encodeToString(body))

        /** The API's version, and the key in the header that is its own. */
        private fun headers(endpoint: ChatEndpoint): Map<String, String> =
            mapOf("anthropic-version" to VERSION) + endpoint.key?.let { mapOf("x-api-key" to it.revealed) }.orEmpty()
    }
}
