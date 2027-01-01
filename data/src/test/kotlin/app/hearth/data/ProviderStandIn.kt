package app.hearth.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

/**
 * Answers in a cloud provider's place, without a network: each request is given the next of the answers it was made
 * with, and what was asked is kept to be looked at.
 */
internal class ProviderStandIn(vararg answers: Answer) {
    /** One answer: its status and its body, given here in the pieces a stream might arrive in. */
    class Answer(vararg val pieces: String, val status: Int = 200)

    private val waiting = ArrayDeque(answers.toList())
    val asked = mutableListOf<Request>()
    val bodies = mutableListOf<String>()

    /** The cloud client itself, with its settings, answered here before anything is sent. */
    val client: OkHttpClient = CloudHttp.client.newBuilder().addInterceptor { chain ->
        val request = chain.request()
        asked += request
        bodies += request.body?.let { body -> Buffer().also(body::writeTo).readUtf8() }.orEmpty()
        val answer = waiting.removeFirstOrNull() ?: Answer()
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(answer.status)
            .message("")
            .body(answer.pieces.joinToString("").toResponseBody("text/event-stream".toMediaType()))
            .build()
    }.build()

    /** The body of the first request, read as JSON. */
    val json: JsonObject get() = hearthJson.decodeFromString(JsonObject.serializer(), bodies.first())

    /** How many of a request's headers hold the text: a key belongs in exactly one. */
    fun headersHolding(text: String, request: Request = asked.first()): Int = request.headers.count { (_, value) -> text in value }
}

internal suspend fun <T> collected(flow: Flow<T>): List<T> = flow.toList()
