package app.hearth.data

import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Test

/** Asking the chat server for the vectors of texts: what is sent, what is read, and what counts as no answer. */
class OllamaEmbedTests {
    /** What the service asked, as it was about to be sent. */
    private val asked = mutableListOf<Request>()

    /** A service whose server always gives this answer, without a network. */
    private fun service(body: String, code: Int = 200) = OllamaService(
        OkHttpClient.Builder().addInterceptor { chain ->
            asked += chain.request()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build(),
    )

    @Test
    fun `the texts are posted with the model's name, and a vector is read for each in their order`() = runBlocking {
        val subject = service("""{"model":"made-up-embedder","embeddings":[[0.5,-1,0],[0,0.25,2]],"total_duration":12}""")

        val vectors = subject.embed("http://host.example/", "made-up-embedder", listOf("first text", "second text"))

        assertEquals(2, vectors.size)
        assertContentEquals(floatArrayOf(0.5f, -1f, 0f), vectors[0])
        assertContentEquals(floatArrayOf(0f, 0.25f, 2f), vectors[1])
        val request = asked.single()
        assertEquals("POST", request.method)
        assertEquals("http://host.example/api/embed", request.url.toString())
        val sent = hearthJson.decodeFromString(JsonObject.serializer(), Buffer().also { request.body?.writeTo(it) }.readUtf8())
        assertEquals(setOf("model", "input"), sent.keys)
        assertEquals("made-up-embedder", sent.getValue("model").jsonPrimitive.content)
        assertEquals(listOf("first text", "second text"), sent.getValue("input").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `a refusal is reported with its status`() = runBlocking {
        val refusing = service("""{"error":"model not found"}""", code = 404)
        val failure = assertFailsWith<HttpError.Status> { refusing.embed("http://host.example", "gone", listOf("text")) }

        assertEquals(404, failure.code)
    }

    @Test
    fun `another number of vectors than texts, or an answer that is not vectors, is no answer`() = runBlocking {
        val answers = listOf("""{"embeddings":[[1,0]]}""", """{"embeddings":[]}""", "<html></html>", """{"embeddings":"none"}""", "{}")
        answers.forEach { answer ->
            assertFailsWith<HttpError.InvalidResponse>(answer) { service(answer).embed("http://host.example", "made-up-embedder", listOf("one", "two")) }
        }
    }
}
