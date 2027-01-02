package app.hearth.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource

// What the cloud providers' services share: the client their requests are made with, how a streamed reply is read
// line by line, and how a refusal is put into words that never hold the key.

/** One line of a stream of server-sent events, as far as the app reads them. */
internal sealed interface ServerSentLine {
    /** A line of data: what follows `data:`. */
    data class Data(val payload: String) : ServerSentLine

    /** The line that ends the stream, `data: [DONE]`. */
    data object Done : ServerSentLine

    /** A comment, an event's name, a blank line, or anything else that carries nothing to read. */
    data object Skipped : ServerSentLine

    companion object {
        private const val PREFIX = "data:"

        fun of(line: String): ServerSentLine {
            if (!line.startsWith(PREFIX)) return Skipped
            val payload = line.drop(PREFIX.length).trim(' ', '\t')
            return when {
                payload == "[DONE]" -> Done
                payload.isEmpty() -> Skipped
                else -> Data(payload)
            }
        }
    }
}

/**
 * Tells the bytes of a stream into lines. A line ends at a line feed and nowhere else: the separators Unicode adds
 * may stand inside the words of a reply, and must not cut a line of JSON in two. The carriage return before a line
 * feed is dropped.
 */
internal class ServerSentLineBuffer {
    private var bytes = ByteArray(INITIAL_SIZE)
    private var count = 0

    /** Takes one more byte; the line it ends, if it ends one. Throws for a line longer than [MAXIMUM_LENGTH]. */
    fun append(byte: Byte): String? {
        if (byte == LINE_FEED) return take()
        if (count >= MAXIMUM_LENGTH) throw HttpError.InvalidResponse()
        if (count == bytes.size) bytes = bytes.copyOf(minOf(bytes.size * 2, MAXIMUM_LENGTH))
        bytes[count] = byte
        count += 1
        return null
    }

    /** The last line, where the stream ended without a line feed after it; `null` when nothing is left. */
    fun finish(): String? = if (count == 0) null else take()

    private fun take(): String {
        val length = if (count > 0 && bytes[count - 1] == CARRIAGE_RETURN) count - 1 else count
        count = 0
        return String(bytes, 0, length, Charsets.UTF_8)
    }

    companion object {
        /** The longest line read, in bytes. An answer with no line feed in it is given up, not read without end. */
        const val MAXIMUM_LENGTH = 1_000_000
        private const val INITIAL_SIZE = 4096
        private const val LINE_FEED: Byte = 0x0A
        private const val CARRIAGE_RETURN: Byte = 0x0D
    }
}

/** The client the cloud providers are asked with, and the words made of their refusals. */
internal object CloudHttp {
    /** How much of a refusal's own words is kept. */
    private const val BODY_CLUE_LENGTH = 500

    /** How much of a refused stream is read to find those words. */
    private const val CLUE_LENGTH = 4000L

    /**
     * The app's one client, so that connections are reused, set so that a key goes only where it was sent: a
     * redirect is never followed, since the key would go with it, and nothing asked or answered is kept in a cache
     * or carried in a cookie.
     */
    val client: OkHttpClient = HearthHttp.client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cache(null)
        .cookieJar(CookieJar.NO_COOKIES)
        .build()

    /** The same client with a short wait, for a question that needs no model to answer it. */
    fun quick(client: OkHttpClient): OkHttpClient = client.newBuilder().readTimeout(30, TimeUnit.SECONDS).build()

    /**
     * A refusal with the status it came with, in the service's own words, without the key.
     *
     * OpenAI answers an account with no credit as it does one that asks too often, with a 429, and tells them apart in
     * the body alone. Want of credit is given the status that means it, 402, as other providers give it.
     */
    fun failure(code: Int, body: String, key: ApiKey?): HttpError {
        val answer = answer(body)
        val error = answer?.get("error") as? JsonObject
        val isOutOfCredit = code == 429 && saysOutOfCredit(listOfNotNull(text(error?.get("code")), text(error?.get("type"))))
        return HttpError.Status(if (isOutOfCredit) 402 else code, message(answer, body, key))
    }

    /** Whether the names a refusal goes by say it is for want of credit, or for a spending limit the account has reached. */
    fun saysOutOfCredit(marks: List<String>): Boolean = marks.any { mark ->
        listOf("insufficient_quota", "credit_balance", "spend_limit", "usage_limit").any { it in mark }
    }

    /** A service's answer as an object; some put the whole of it in a list. */
    private fun answer(body: String): JsonObject? {
        val json = runCatching { hearthJson.decodeFromString(JsonElement.serializer(), body) }.getOrNull()
        return json as? JsonObject ?: (json as? JsonArray)?.firstOrNull() as? JsonObject
    }

    /**
     * A failure a service reported inside a stream it had begun. One that gives a status of refusal is that status;
     * any other is the service's own complaint.
     */
    fun failure(message: String?, code: Int?, key: ApiKey?): HttpError {
        val text = (key?.scrubbing(message.orEmpty()) ?: message.orEmpty()).take(BODY_CLUE_LENGTH)
        return if (code != null && code in 400..599) HttpError.Status(code, text) else HttpError.Server(text)
    }

    /** The first of a refused stream's body, enough to find what the service said. */
    fun clue(response: Response): String = runCatching { response.peekBody(CLUE_LENGTH).string() }.getOrDefault("")

    /** What the service said went wrong, wherever in its answer it said it; failing that the answer itself. */
    private fun message(answer: JsonObject?, body: String, key: ApiKey?): String {
        val error = answer?.get("error")
        val message = text((error as? JsonObject)?.get("message")) ?: text(error) ?: text(answer?.get("message")) ?: body
        return (key?.scrubbing(message) ?: message).take(BODY_CLUE_LENGTH)
    }

    private fun text(element: JsonElement?): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
}

/** The body of the answer to a request. A status that is not a success is thrown, in the service's own words. */
internal suspend fun OkHttpClient.cloudData(request: Request, key: ApiKey?): String = newCall(request).await { response ->
    val body = response.body.string()
    if (!response.isSuccessful) throw CloudHttp.failure(response.code, body, key)
    body
}

/**
 * The events of a streamed answer, one for each line of data that [decode] can read. Cancelling the collector closes
 * the connection.
 *
 * @param request Makes the request; what it throws ends the stream, and nothing is sent.
 * @param decode Reads a line's data; `null` for data that is not an event the app knows, which is passed over.
 * @param check Throws for an event that reports a failure, which ends the stream.
 */
internal fun <Event : Any> OkHttpClient.cloudEvents(
    key: ApiKey?,
    request: () -> Request,
    decode: (String) -> Event?,
    check: (Event) -> Unit,
): Flow<Event> =
    channelFlow {
        val call = try {
            newCall(request())
        } catch (failure: IOException) {
            close(failure)
            return@channelFlow
        }
        launch(Dispatchers.IO) {
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw CloudHttp.failure(response.code, CloudHttp.clue(response), key)
                    readEvents(response.body.source(), decode) { event ->
                        check(event)
                        send(event)
                    }
                }
                close()
            } catch (failure: IOException) {
                close(failure)
            }
        }
        awaitClose { call.cancel() }
    }

/**
 * Reads a stream to the line that ends it, or to its end. An answer with no line of data in it at all was not a
 * stream of events, and is a failure rather than an empty reply.
 */
private suspend fun <Event : Any> readEvents(source: BufferedSource, decode: (String) -> Event?, yield: suspend (Event) -> Unit) {
    val lines = ServerSentLineBuffer()
    var hasData = false
    // Reads one line, and says whether it was the one that ends the stream.
    suspend fun isLast(line: String): Boolean = when (val read = ServerSentLine.of(line)) {
        is ServerSentLine.Data -> {
            hasData = true
            decode(read.payload)?.let { yield(it) }
            false
        }
        ServerSentLine.Done -> {
            hasData = true
            true
        }
        ServerSentLine.Skipped -> false
    }
    while (!source.exhausted()) {
        val line = lines.append(source.readByte()) ?: continue
        if (isLast(line)) return
    }
    // A last line with no line feed after it still counts.
    lines.finish()?.let { isLast(it) }
    if (!hasData) throw HttpError.InvalidResponse()
}
