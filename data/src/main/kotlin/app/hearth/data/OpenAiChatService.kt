package app.hearth.data

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.Request

/** Talks to a service that speaks the OpenAI chat format: lists its models and streams its replies. */
class OpenAiChatService internal constructor(private val client: OkHttpClient) {
    constructor() : this(CloudHttp.client)

    /** Every model the service lists. Cancelling the caller closes the connection. */
    suspend fun fetchModels(endpoint: ChatEndpoint): List<OpenAiModelDto> {
        val body = CloudHttp.quick(client).cloudData(modelsRequest(endpoint), endpoint.key)
        // An answer that is not a list of models, such as another service's page at that address, is not an answer.
        return runCatching { hearthJson.decodeFromString(OpenAiModelListDto.serializer(), body).data }.getOrNull() ?: throw HttpError.InvalidResponse()
    }

    /** The reply as it is written, one piece per line of data. Cancelling the collector closes the connection. */
    fun streamChat(endpoint: ChatEndpoint, request: OpenAiChatRequestDto): Flow<OpenAiChatChunkDto> = client.cloudEvents(
        key = endpoint.key,
        request = { chatRequest(endpoint, request) },
        decode = OpenAiChatChunkDto::fromJson,
        check = { chunk -> chunk.error?.let { throw CloudHttp.failure(it.message, it.code, endpoint.key) } },
    )

    internal companion object {
        fun modelsRequest(endpoint: ChatEndpoint): Request = endpoint.request("models", headers = headers(endpoint))

        fun chatRequest(endpoint: ChatEndpoint, body: OpenAiChatRequestDto): Request =
            endpoint.request("chat/completions", headers = headers(endpoint), body = hearthJson.encodeToString(body))

        /** The key as a bearer token, and no header at all for a service that asks for no key. */
        private fun headers(endpoint: ChatEndpoint): Map<String, String> =
            endpoint.key?.let { mapOf("Authorization" to "Bearer ${it.revealed}") }.orEmpty()
    }
}
