package app.hearth.domain

import app.hearth.data.ApiKey
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test

/**
 * The cloud transports from end to end: what a provider's list says of a model is used in the requests made to it,
 * a reply's figures follow its words, and a refusal reaches the chat as a failure it has words for. The provider is
 * a stand-in on this machine, on a port of its choosing; nothing leaves it and no real key is used.
 */
class CloudTransportLoopbackTests {
    /** What was asked: the path, the request's body, and the headers that carry a key. */
    private class Asked(val path: String, val body: String, val bearer: String?, val apiKey: String?)

    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val asked = CopyOnWriteArrayList<Asked>()
    private val endpoint get() = CloudEndpoint("http://127.0.0.1:${server.address.port}/v1", ApiKey.of(SECRET))
    private val messages = listOf(PromptMessage(PromptRole.SYSTEM, "Be brief."), PromptMessage(PromptRole.USER, "Hello"))

    private fun serve(path: String, status: Int = 200, answer: () -> String) {
        server.createContext(path) { exchange: HttpExchange ->
            val headers = exchange.requestHeaders
            val body = exchange.requestBody.readBytes().decodeToString()
            asked += Asked(exchange.requestURI.toString(), body, headers.getFirst("Authorization"), headers.getFirst("x-api-key"))
            val bytes = answer().toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
    }

    @After
    fun stop() = server.stop(0)

    @Test
    fun `an OpenRouter model that must think is not told to stop, and a reply's figures follow its words`() = runBlocking {
        serve("/v1/models") {
            """{"data":[{"id":"vendor/thinker","context_length":64000,"architecture":{"input_modalities":["text"],"output_modalities":["text"]},""" +
                """"supported_parameters":["reasoning"],"reasoning":{"mandatory":true}},""" +
                """{"id":"vendor/embedder","architecture":{"output_modalities":["embeddings"]}}]}"""
        }
        serve("/v1/chat/completions") {
            "data: {\"choices\":[{\"delta\":{\"reasoning\":\"Hm\"}}]}\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"Hi\"}}]}\n\n" +
                "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":5}}\n\ndata: [DONE]\n\n"
        }
        server.start()
        var clock = 1000L
        val subject = OpenAiTransport.transport(CloudProviderKind.OPENROUTER, now = { clock.also { clock += 2000 } })

        val models = subject.fetchModels(endpoint)
        val thinker = models.single()
        val deltas = subject.streamChat(endpoint, ChatRequest(thinker, messages, ThinkingLevel.OFF, isWebSearchOffered = true, isMemoryOffered = true)).toList()
        val text = subject.complete(endpoint, ChatRequest(thinker, messages, ThinkingLevel.LOW))

        assertEquals(ChatModel(ModelId("openrouter::vendor/thinker"), canThink = true, canSee = false), thinker)
        assertEquals(64_000, subject.contextLimit(endpoint, thinker))
        val statistics = ReplyStatistics(outputTokens = 5, generationSeconds = 2.0, promptTokens = 12)
        assertEquals(listOf(ChatDelta.Thinking("Hm"), ChatDelta.Text("Hi"), ChatDelta.Statistics(statistics)), deltas)
        assertEquals("Hi", text)
        assertEquals(listOf("/v1/models", "/v1/chat/completions", "/v1/chat/completions"), asked.map { it.path })
        assertTrue(asked.all { it.bearer == "Bearer $SECRET" && it.apiKey == null && SECRET !in it.body && SECRET !in it.path })
        // Thinking is off and the model must think: no `reasoning` is sent. Asked to think a little, it is told so.
        assertFalse("\"reasoning\"" in asked[1].body)
        assertTrue("\"reasoning\":{\"effort\":\"low\"}" in asked[2].body)
        // No tool is offered to a model its list does not say can call one, whatever the turn would offer.
        assertFalse(asked.any { "\"tools\"" in it.body })
        assertTrue("\"model\":\"vendor/thinker\"" in asked[1].body)
    }

    @Test
    fun `a refusal reaches the chat as a failure it has words for, without the key the provider repeated`() {
        serve("/v1/models", status = 401) { """{"error":{"message":"Incorrect API key provided: $SECRET."}}""" }
        serve("/v1/chat/completions", status = 429) { """{"error":{"message":"Slow down, $SECRET"}}""" }
        server.start()
        val subject = OpenAiTransport.transport(CloudProviderKind.CUSTOM)
        val model = ChatModel(ModelAddress.of(CloudProviderKind.CUSTOM, "llama3:8b").id)

        val listing = assertFailsWith<ChatError.Cloud> { runBlocking { subject.fetchModels(endpoint) } }
        val replying = assertFailsWith<ChatError.Cloud> { runBlocking { subject.streamChat(endpoint, ChatRequest(model, messages)).toList() } }
        val completing = assertFailsWith<ChatError.Cloud> { runBlocking { subject.complete(endpoint, ChatRequest(model, messages)) } }

        assertEquals(CloudFailureKind.KEY_REJECTED, listing.kind)
        assertEquals(listOf(CloudFailureKind.LIMIT_REACHED, CloudFailureKind.LIMIT_REACHED), listOf(replying.kind, completing.kind))
        assertFalse(SECRET in listing.toString() + listing.message + replying.toString() + replying.message)
        assertNull(runBlocking { subject.contextLimit(endpoint, model) })
    }

    @Test
    fun `a provider that is not there is the provider not reached, and a plain address out on the internet is refused unasked`() {
        val port = server.address.port
        server.stop(0)
        val subject = OpenAiTransport.transport(CloudProviderKind.CUSTOM)
        val model = ChatModel(ModelAddress.of(CloudProviderKind.CUSTOM, "llama3:8b").id)
        val gone = CloudEndpoint("http://127.0.0.1:$port/v1", null)
        val plain = CloudEndpoint("http://api.example.com/v1", ApiKey.of(SECRET))

        val unreachable = assertFailsWith<ChatError.Cloud> { runBlocking { subject.fetchModels(gone) } }
        val refused = assertFailsWith<ChatError.Cloud> { runBlocking { subject.streamChat(plain, ChatRequest(model, messages)).toList() } }

        assertEquals(CloudFailureKind.UNREACHABLE, unreachable.kind)
        assertEquals(CloudFailureKind.ADDRESS_REFUSED, refused.kind)
    }

    @Test
    fun `Anthropic is asked in the way its list says each model takes, with the key in its own header`() = runBlocking {
        serve("/v1/v1/models") {
            """{"data":[{"id":"model-x","max_input_tokens":200000,"max_tokens":64000,"capabilities":{"image_input":{"supported":true},""" +
                """"thinking":{"supported":true,"types":{"adaptive":{"supported":true}}},""" +
                """"effort":{"supported":true,"high":{"supported":true}}}}],"has_more":false}"""
        }
        serve("/v1/v1/messages") {
            "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":20,\"cache_read_input_tokens\":5}}}\n\n" +
                "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"Hm\"}}\n\n" +
                "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Hi\"}}\n\n" +
                "data: {\"type\":\"message_delta\",\"usage\":{\"output_tokens\":7}}\n\ndata: {\"type\":\"message_stop\"}\n\n"
        }
        server.start()
        val subject = AnthropicTransport.transport(now = { 0 })

        val model = subject.fetchModels(endpoint).single()
        val deltas = subject.streamChat(endpoint, ChatRequest(model, messages, ThinkingLevel.HIGH, isWebSearchOffered = true)).toList()

        assertEquals(ChatModel(ModelId("anthropic::model-x"), canThink = true, canSee = true, canUseTools = true), model)
        assertEquals(200_000, subject.contextLimit(endpoint, model))
        val statistics = ReplyStatistics(outputTokens = 7, generationSeconds = 0.0, promptTokens = 25)
        assertEquals(listOf(ChatDelta.Thinking("Hm"), ChatDelta.Text("Hi"), ChatDelta.Statistics(statistics)), deltas)
        assertEquals(listOf("/v1/v1/models?limit=1000", "/v1/v1/messages"), asked.map { it.path })
        assertTrue(asked.all { it.apiKey == SECRET && it.bearer == null && SECRET !in it.body && SECRET !in it.path })
        val sent = asked.last().body
        assertTrue("\"system\":\"Be brief.\"" in sent && "\"max_tokens\":32000" in sent && "\"model\":\"model-x\"" in sent)
        assertTrue("\"thinking\":{\"type\":\"adaptive\",\"display\":\"summarized\"}" in sent && "\"output_config\":{\"effort\":\"high\"}" in sent)
        assertTrue("\"name\":\"web_search\"" in sent && "save_memory" !in sent)
    }

    private companion object {
        /** A made-up key, long enough to stand for a real one. */
        const val SECRET = "sk-made-up-for-tests-0000wxyz"
    }
}
