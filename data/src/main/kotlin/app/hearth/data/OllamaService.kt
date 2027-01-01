package app.hearth.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Talks to an Ollama server: lists its models and runs chats. */
class OllamaService internal constructor(private val client: OkHttpClient) {
    constructor() : this(HearthHttp.client)

    /**
     * Every model the server has. Given a short timeout, since no model has to be loaded to answer.
     * Cancelling the caller closes the connection.
     */
    suspend fun fetchModels(baseUrl: String): List<OllamaModelDto> {
        val request = Request.Builder().url(HearthHttp.url(baseUrl, "api/tags")).build()
        return client.newBuilder().readTimeout(15, TimeUnit.SECONDS).build().newCall(request).await { response ->
            val body = response.body.string()
            if (!response.isSuccessful) throw HttpError.Status(response.code, body.take(500))
            // An answer that is not Ollama's, such as another service's page at that address, is the server's failure.
            val tags = runCatching { hearthJson.decodeFromString(OllamaTagsDto.serializer(), body) }.getOrNull()
            tags?.models ?: throw HttpError.Status(response.code, body.take(500))
        }
    }

    /**
     * What one model was built with: how much it can read at once, and whether its settings fix a context size.
     * Cancelling the caller closes the connection.
     */
    suspend fun showModel(baseUrl: String, name: String): OllamaModelShowDto {
        val body = hearthJson.encodeToString(OllamaShowRequestDto.serializer(), OllamaShowRequestDto(name))
        val request = Request.Builder().url(HearthHttp.url(baseUrl, "api/show")).post(body.toRequestBody(HearthHttp.jsonMediaType)).build()
        return client.newBuilder().readTimeout(15, TimeUnit.SECONDS).build().newCall(request).await { response ->
            val answer = response.body.string()
            if (!response.isSuccessful) throw HttpError.Status(response.code, answer.take(500))
            // An answer that is not Ollama's, such as another service's page at that address, is the server's failure.
            runCatching { OllamaModelShowDto.fromJson(answer) }.getOrNull() ?: throw HttpError.Status(response.code, answer.take(500))
        }
    }

    /**
     * The vectors the given model makes of the texts, one for each and in their order, for comparing what texts
     * mean. A server that answers with another number of vectors than it was sent texts, or with something that
     * is not vectors at all, has not answered. Cancelling the caller closes the connection.
     */
    suspend fun embed(baseUrl: String, model: String, input: List<String>): List<FloatArray> {
        val body = hearthJson.encodeToString(OllamaEmbedRequestDto.serializer(), OllamaEmbedRequestDto(model, input))
        val request = Request.Builder().url(HearthHttp.url(baseUrl, "api/embed")).post(body.toRequestBody(HearthHttp.jsonMediaType)).build()
        return client.newBuilder().readTimeout(60, TimeUnit.SECONDS).build().newCall(request).await { response ->
            val answer = response.body.string()
            if (!response.isSuccessful) throw HttpError.Status(response.code, answer.take(500))
            val embeddings = runCatching { hearthJson.decodeFromString(OllamaEmbedResponseDto.serializer(), answer) }.getOrNull()?.embeddings
            if (embeddings == null || embeddings.size != input.size) throw HttpError.InvalidResponse()
            embeddings.map { it.toFloatArray() }
        }
    }

    /**
     * Asks the server to let go of every model it has loaded, so its memory is free for other work.
     * A model that was unloaded is loaded again the next time it is spoken to. Cancelling the caller closes the
     * connection, and no further model is asked to unload.
     */
    suspend fun unloadModels(baseUrl: String) {
        val quick = client.newBuilder().readTimeout(30, TimeUnit.SECONDS).build()
        val loaded = quick.newCall(Request.Builder().url(HearthHttp.url(baseUrl, "api/ps")).build()).await { response ->
            val body = response.body.string()
            if (!response.isSuccessful) throw HttpError.Status(response.code, body.take(500))
            runCatching { hearthJson.decodeFromString(OllamaLoadedModelsDto.serializer(), body) }.getOrNull()
                ?: throw HttpError.Status(response.code, body.take(500))
        }
        for (model in loaded.models) {
            val body = hearthJson.encodeToString(OllamaUnloadRequestDto.serializer(), OllamaUnloadRequestDto(model.name))
            val request = Request.Builder().url(HearthHttp.url(baseUrl, "api/generate")).post(body.toRequestBody(HearthHttp.jsonMediaType)).build()
            quick.newCall(request).await { response ->
                if (!response.isSuccessful) throw HttpError.Status(response.code, "")
            }
        }
    }

    /** A single, non-streamed reply. Cancelling the caller closes the connection. */
    suspend fun chat(baseUrl: String, request: OllamaChatRequestDto): OllamaChatChunkDto =
        chatCall(baseUrl, request).await { response ->
            val body = response.body.string()
            val chunk = runCatching { OllamaChatChunkDto.fromLine(body) }.getOrNull()
            chunk?.error?.let { throw HttpError.Server(it) }
            if (!response.isSuccessful || chunk == null) throw HttpError.Status(response.code, body.take(500))
            chunk
        }

    /** The reply as it is written, one chunk per streamed line. Cancelling the collector closes the connection. */
    fun streamChat(baseUrl: String, request: OllamaChatRequestDto): Flow<OllamaChatChunkDto> = channelFlow {
        val call = chatCall(baseUrl, request)
        launch(Dispatchers.IO) {
            try {
                call.execute().use { response ->
                    val source = response.body.source()
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (line.isBlank()) continue
                        val chunk = runCatching { OllamaChatChunkDto.fromLine(line) }.getOrNull()
                        chunk?.error?.let { throw HttpError.Server(it) }
                        if (!response.isSuccessful || chunk == null) throw HttpError.Status(response.code, line.take(500))
                        send(chunk)
                    }
                    if (!response.isSuccessful) throw HttpError.Status(response.code, "")
                }
                close()
            } catch (failure: IOException) {
                close(failure)
            }
        }
        awaitClose { call.cancel() }
    }

    /**
     * The call both kinds of chat are made with. The whole conversation, its pictures included, is in the body, so
     * it is put into words off the caller's thread.
     */
    private suspend fun chatCall(baseUrl: String, request: OllamaChatRequestDto): Call = withContext(Dispatchers.Default) {
        val body = hearthJson.encodeToString(request).toRequestBody(HearthHttp.jsonMediaType)
        client.newCall(Request.Builder().url(HearthHttp.url(baseUrl, "api/chat")).post(body).build())
    }
}
