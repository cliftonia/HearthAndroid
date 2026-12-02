package app.hearth.data

import java.util.concurrent.TimeUnit
import kotlinx.serialization.KSerializer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Asks the cloud service that hosts cloud models how much of the account's plan has been used.
 *
 * These questions go to the service itself, not through the user's own server, and only with the key the user gave
 * for the purpose.
 */
class CloudUsageService internal constructor(client: OkHttpClient, private val baseUrl: String = BASE_URL) {
    constructor() : this(HearthHttp.client)

    /** The service answers at once or not at all; nothing here waits on a model. Nothing it says is kept on disk. */
    private val client = client.newBuilder().readTimeout(20, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).cache(null).build()

    /** `GET /api/balance`: what is left of the plan's allowance and of any credit bought. */
    suspend fun balance(key: String): CloudBalanceDto = get("api/balance", key, CloudBalanceDto.serializer())

    /** `GET /api/usage?range=7d`: what was asked of the service over the last seven days. */
    suspend fun weekUsage(key: String): CloudUsageDto = get("api/usage", key, CloudUsageDto.serializer(), "range" to "7d")

    /** The answer read as the given shape. A failure status is thrown, and so is an answer of another shape. */
    private suspend fun <Value> get(path: String, key: String, serializer: KSerializer<Value>, vararg query: Pair<String, String>): Value {
        val url = HearthHttp.url(baseUrl, path).toHttpUrl().newBuilder()
            .apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }
            .build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $key").header("Accept", "application/json").build()
        return client.newCall(request).await { response ->
            val body = response.body.string()
            if (!response.isSuccessful) throw HttpError.Status(response.code, body.take(500))
            hearthJson.decodeFromString(serializer, body)
        }
    }

    companion object {
        /** Where the service's account questions are answered. */
        const val BASE_URL = "https://ollama.com"
    }
}
