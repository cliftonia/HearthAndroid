package app.hearth.domain

import app.hearth.data.AnthropicModelDto
import app.hearth.data.ApiKey
import app.hearth.data.OpenAiModelDto
import app.hearth.data.ToolCallPieceDto
import app.hearth.data.hearthJson
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Test

/**
 * How a cloud provider's model is offered the app's tools, and how what it asks for is read, from the request to the
 * chat. The provider is a stand-in on this machine, and no real key is used.
 */
class CloudToolsTests {
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private var asked = JsonObject(emptyMap())
    private val endpoint get() = CloudEndpoint("http://127.0.0.1:${server.address.port}/v1", ApiKey.of("sk-made-up-for-tests-0000wxyz"))
    private val messages = listOf(
        PromptMessage(PromptRole.USER, "Remember this.", images = listOf("QUJD")),
        PromptMessage(PromptRole.ASSISTANT, "", memoryRequest = MemoryRequest.Save("Likes tea")),
        PromptMessage(PromptRole.TOOL, "Saved as m1.", memoryRequest = MemoryRequest.Save("Likes tea")),
    )
    private val search = ChatDelta.SearchRequested(SearchRequest("tides", SearchKind.NEWS))

    @After
    fun stop() = server.stop(0)

    /** Answers with the events, one line of data each, and gives back what the chat is told. */
    private fun reply(transport: ChatTransport, provider: CloudProviderKind, vararg events: String): List<ChatDelta> {
        server.createContext("/") { exchange ->
            asked = hearthJson.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()).jsonObject
            val bytes = events.joinToString("") { "data: $it\n\n" }.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val model = ChatModel(ModelAddress.of(provider, "model-1").id, canSee = true, canUseTools = true)
        val request = ChatRequest(model, messages, isWebSearchOffered = true, isMemoryOffered = true)
        return runBlocking { transport.streamChat(endpoint, request).toList() }
    }

    private val toolNames = listOf("web_search", "save_memory", "update_memory", "delete_memory")

    @Test
    fun `OpenAI is asked through its Responses API, unkept, and its words and searches are read`() {
        val deltas = reply(
            OpenAiTransport.transport(CloudProviderKind.OPENAI, now = { 0 }), CloudProviderKind.OPENAI,
            """{"type":"response.reasoning_summary_text.delta","delta":"Hm"}""",
            """{"type":"response.output_text.delta","delta":"Hi"}""",
            """{"type":"response.function_call_arguments.delta","delta":"{"}""",
            """{"type":"response.output_item.done","item":{"type":"message","content":[]}}""",
            """{"type":"response.output_item.done","item":{"type":"function_call","name":"web_search",""" +
                """"arguments":"{\"query\":\"tides\",\"category\":\"news\"}"}}""",
            """{"type":"response.completed","response":{"error":null,"usage":{"input_tokens":9,"output_tokens":2}}}""",
        )

        val statistics = ReplyStatistics(outputTokens = 2, generationSeconds = 0.0, promptTokens = 9)
        assertEquals(listOf(ChatDelta.Thinking("Hm"), ChatDelta.Text("Hi"), search, ChatDelta.Statistics(statistics)), deltas)
        assertEquals("false", asked.getValue("store").jsonPrimitive.content)
        val tools = asked.getValue("tools").jsonArray.map { it.jsonObject }
        assertEquals(toolNames, tools.map { it.getValue("name").jsonPrimitive.content })
        assertTrue(tools.all { it.getValue("strict").jsonPrimitive.content == "false" && "parameters" in it })
        val (first, second) = asked.getValue("input").jsonArray.map { it.jsonObject.getValue("content") }
        assertEquals(listOf("input_text", "input_image"), first.jsonArray.map { it.jsonObject.getValue("type").jsonPrimitive.content })
        assertEquals("This is the result of your save_memory call. The user did not write it.\n\nSaved as m1.", second.jsonPrimitive.content)
    }

    @Test
    fun `a failure in the middle of a Responses reply is told as what it stands for`() {
        val failure = assertFailsWith<ChatError.Cloud> {
            reply(
                OpenAiTransport.transport(CloudProviderKind.OPENAI), CloudProviderKind.OPENAI,
                """{"type":"response.failed","response":{"error":{"code":"insufficient_quota","message":"No"}}}""",
            )
        }

        assertEquals(CloudFailureKind.OUT_OF_CREDIT, failure.kind)
    }

    @Test
    fun `a search asked for in pieces of the chat format is put together`() {
        val deltas = reply(
            OpenAiTransport.transport(CloudProviderKind.GEMINI), CloudProviderKind.GEMINI,
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a","function":{"name":"web_search","arguments":""}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"query\":\"tides\","}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"category\":\"news\"}"}}]}}]}""",
        )

        assertEquals(listOf<ChatDelta>(search), deltas)
        val functions = asked.getValue("tools").jsonArray.map { it.jsonObject.getValue("function").jsonObject }
        assertEquals(toolNames, functions.map { it.getValue("name").jsonPrimitive.content })
    }

    @Test
    fun `a search asked for in blocks of Anthropic's is put together`() {
        val deltas = reply(
            AnthropicTransport.transport(), CloudProviderKind.ANTHROPIC,
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"a","name":"web_search","input":{}}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"query\":\"tides\","}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"\"category\":\"news\"}"}}""",
            """{"type":"content_block_stop","index":1}""",
        )

        assertEquals(listOf<ChatDelta>(search), deltas)
        val tools = asked.getValue("tools").jsonArray.map { it.jsonObject }
        assertEquals(toolNames, tools.map { it.getValue("name").jsonPrimitive.content })
        assertTrue(tools.all { "input_schema" in it && "parameters" !in it })
    }

    @Test
    fun `no tool is offered to a model that cannot call one, nor in a turn that offers none`() {
        val able = ChatModel(ModelId("m"), canUseTools = true)

        assertNull(ChatRequest(able.copy(canUseTools = false), messages, isWebSearchOffered = true, isMemoryOffered = true).tools)
        assertNull(ChatRequest(able, messages).tools)
    }

    @Test
    fun `a call cut short, or for a tool the app does not have, asks for nothing`() {
        val calls = ToolCallCollector()
        listOf(null to "stray", "launch_rocket" to "{}", "save_memory" to """{"text":"Likes tea"}""", "web_search" to """{"query":"cut""")
            .forEach { (name, arguments) -> calls.add(ToolCallPieceDto(name, arguments)) }

        assertEquals(listOf<ChatDelta>(ChatDelta.MemoryRequested(MemoryRequest.Save("Likes tea"))), calls.deltas())
    }

    @Test
    fun `tools are claimed only for models known to call them`() {
        fun canCall(name: String, provider: CloudProviderKind) = OpenAiTransport.chatModel(OpenAiModelDto(id = name), provider)?.canUseTools

        assertEquals(true, canCall("gpt-x", CloudProviderKind.OPENAI))
        assertEquals(false, canCall("chatgpt-x-latest", CloudProviderKind.OPENAI))
        assertEquals(true, canCall("models/gemini-x", CloudProviderKind.GEMINI))
        assertEquals(false, canCall("models/gemma-x", CloudProviderKind.GEMINI))
        assertEquals(false, canCall("vendor/silent", CloudProviderKind.OPENROUTER))
        assertEquals(false, canCall("llama", CloudProviderKind.CUSTOM))
        assertTrue(AnthropicTransport.chatModel(AnthropicModelDto(id = "model-x")).canUseTools)
        assertFalse(ChatModel.undescribed(ModelId("m")).canUseTools)
    }
}
