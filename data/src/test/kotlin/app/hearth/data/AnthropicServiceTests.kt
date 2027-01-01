package app.hearth.data

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test

/**
 * What is sent to Anthropic's Messages API, and how its stream of events and its refusals are read. No request
 * leaves the test: a stand-in answers in the API's place.
 */
class AnthropicServiceTests {
    private val endpoint = ChatEndpoint("https://anthropic.invalid", ApiKey.of(SECRET))

    private val request = AnthropicMessagesRequestDto(
        model = "model-x",
        maxTokens = 4096,
        system = "Be brief.",
        messages = listOf(AnthropicMessageDto("user", listOf(AnthropicContentBlockDto.imageJpeg("QUJD"), AnthropicContentBlockDto.text("What is this?")))),
        thinking = AnthropicThinkingDto.adaptive,
        outputConfig = AnthropicOutputConfigDto("high"),
    )

    private fun strings(vararg pairs: Pair<String, String>) = JsonObject(pairs.associate { (name, value) -> name to JsonPrimitive(value) })

    @Test
    fun `the models are asked for page by page, with the key in its own header and nowhere else`() = runBlocking {
        val first = """{"data":[{"id":"model-x","display_name":"X","max_input_tokens":200000,"max_tokens":64000,""" +
            """"capabilities":{"image_input":{"supported":true},""" +
            """"thinking":{"supported":true,"types":{"adaptive":{"supported":true},"enabled":{"supported":false}}},""" +
            """"effort":{"supported":true,"low":{"supported":true},"high":{"supported":true}}}}],"has_more":true,"last_id":"model-x"}"""
        val standIn = ProviderStandIn(
            ProviderStandIn.Answer(first),
            ProviderStandIn.Answer("""{"data":[{"id":"model-y","capabilities":null}],"has_more":false,"last_id":"model-y"}"""),
        )

        val models = AnthropicService(standIn.client).fetchModels(endpoint)

        val asked = standIn.asked
        assertEquals(
            listOf("https://anthropic.invalid/v1/models?limit=1000", "https://anthropic.invalid/v1/models?limit=1000&after_id=model-x"),
            asked.map { it.url.toString() },
        )
        assertEquals("GET", asked.first().method)
        assertEquals(SECRET, asked.first().header("x-api-key"))
        assertEquals("2026-10-21", asked.first().header("anthropic-version"))
        assertNull(asked.first().header("Authorization"))
        assertEquals(listOf(1, 1), asked.map { standIn.headersHolding(SECRET, it) })
        assertTrue(asked.none { SECRET in it.url.toString() })
        assertEquals(listOf("model-x", "model-y"), models.map { it.id })
        assertEquals(200_000 to 64_000, models.first().maxInputTokens to models.first().maxTokens)
        assertEquals(true, models.first().capabilities?.thinking?.types?.adaptive?.supported)
        assertEquals(true, models.first().capabilities?.effort?.high?.supported)
        assertNull(models.first().capabilities?.effort?.medium)
        assertNull(models.last().capabilities)
    }

    @Test
    fun `a list of models that never ends is read for a few pages and no more`() = runBlocking {
        val page = """{"data":[{"id":"model-x"}],"has_more":true,"last_id":"model-x"}"""
        val standIn = ProviderStandIn(*Array(8) { ProviderStandIn.Answer(page) })

        val models = AnthropicService(standIn.client).fetchModels(endpoint)

        assertEquals(5, standIn.asked.size)
        assertEquals(5, models.size)
    }

    @Test
    fun `a reply is asked for as a stream, the instructions apart and the picture as a block`() = runBlocking {
        val standIn = ProviderStandIn(ProviderStandIn.Answer("event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n"))

        collected(AnthropicService(standIn.client).streamMessages(endpoint, request))

        val asked = standIn.asked.single()
        val json = standIn.json
        val content = json.getValue("messages").jsonArray.first().jsonObject.getValue("content").jsonArray
        assertEquals("POST", asked.method)
        assertEquals("https://anthropic.invalid/v1/messages", asked.url.toString())
        assertEquals(SECRET, asked.header("x-api-key"))
        assertEquals(1, standIn.headersHolding(SECRET))
        assertEquals("2026-10-21", asked.header("anthropic-version"))
        assertTrue(asked.body?.contentType().toString().startsWith("application/json"))
        assertEquals(JsonPrimitive("model-x"), json["model"])
        assertEquals(JsonPrimitive(4096), json["max_tokens"])
        assertEquals(JsonPrimitive(true), json["stream"])
        assertEquals(JsonPrimitive("Be brief."), json["system"])
        assertEquals(strings("type" to "adaptive", "display" to "summarized"), json["thinking"])
        assertEquals(strings("effort" to "high"), json["output_config"])
        assertEquals(strings("type" to "base64", "media_type" to "image/jpeg", "data" to "QUJD"), content.first().jsonObject["source"])
        assertEquals(strings("type" to "text", "text" to "What is this?"), content.last())
        assertFalse(SECRET in standIn.bodies.single())
    }

    @Test
    fun `what is not asked for is left out of the request, not sent as nothing`() = runBlocking {
        val standIn = ProviderStandIn(ProviderStandIn.Answer("data: {\"type\":\"message_stop\"}\n\n"))
        val plain = AnthropicMessagesRequestDto(model = "model-x", maxTokens = 8192, messages = emptyList(), thinking = AnthropicThinkingDto.enabled(2048))

        collected(AnthropicService(standIn.client).streamMessages(endpoint, plain))

        assertEquals(setOf("model", "max_tokens", "messages", "thinking", "stream"), standIn.json.keys)
        assertEquals(JsonObject(mapOf("type" to JsonPrimitive("enabled"), "budget_tokens" to JsonPrimitive(2048))), standIn.json["thinking"])
    }

    @Test
    fun `the events of a reply are read though their lines arrive in pieces, past pings and kinds not known`() = runBlocking {
        val standIn = ProviderStandIn(
            ProviderStandIn.Answer(
                "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"id\":\"m\",\"usage\":{\"input_tokens\":25,\"output_tokens\":1}}}\n\n",
                "event: ping\ndata: {\"type\": \"ping\"}\n\n",
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_del",
                "ta\",\"thinking\":\"Let me \"}}\n\n",
                "event: content_block_delta\n",
                "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"signature_delta\",\"signature\":\"abc\"}}\n\n",
                "event: something_new\ndata: {\"type\":\"something_new\",\"value\":[1,2]}\n\n",
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"Hello\"}}\n\n",
                "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":15}}\n\n",
                "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n",
            ),
        )

        val events = collected(AnthropicService(standIn.client).streamMessages(endpoint, request))

        val delta = "content_block_delta"
        assertEquals(
            listOf("message_start", "ping", delta, delta, "something_new", delta, "message_delta", "message_stop"),
            events.map { it.type },
        )
        assertEquals(25, events.first().message?.usage?.promptTokens)
        assertEquals(listOf("Let me "), events.mapNotNull { it.delta?.thinking })
        assertEquals(listOf("Hello"), events.mapNotNull { it.delta?.text })
        assertEquals(listOf(15), events.mapNotNull { it.usage?.outputTokens })
    }

    @Test
    fun `what was read from and written to the cache counts as read for the request`() {
        assertEquals(60, AnthropicUsageDto(inputTokens = 10, cacheCreationInputTokens = 20, cacheReadInputTokens = 30).promptTokens)
        assertNull(AnthropicUsageDto(outputTokens = 5, cacheReadInputTokens = 30).promptTokens)
    }

    @Test
    fun `an error event in the middle of a reply ends it, with the status its kind stands for`() {
        val standIn = ProviderStandIn(
            ProviderStandIn.Answer(
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"Hel\"}}\n\n",
                "event: error\ndata: {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}\n\n",
                "event: content_block_delta\n" +
                    "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"never read\"}}\n\n",
            ),
        )
        val texts = mutableListOf<String>()

        val failure = assertFailsWith<HttpError.Status> {
            runBlocking { AnthropicService(standIn.client).streamMessages(endpoint, request).collect { event -> texts += listOfNotNull(event.delta?.text) } }
        }

        assertEquals(529 to "Overloaded", failure.code to failure.body)
        assertEquals(listOf("Hel"), texts)
    }

    @Test
    fun `a refusal is thrown with its status and the API's own message`() {
        val refusals = listOf(
            Triple(401, "authentication_error", "invalid x-api-key"),
            Triple(429, "rate_limit_error", "Slow down"),
            Triple(404, "not_found_error", "model: model-x"),
        )

        refusals.forEach { (status, kind, message) ->
            val body = """{"type":"error","error":{"type":"$kind","message":"$message"},"request_id":"req_1"}"""
            val standIn = ProviderStandIn(ProviderStandIn.Answer(body, status = status))

            val failure = assertFailsWith<HttpError.Status> { runBlocking { collected(AnthropicService(standIn.client).streamMessages(endpoint, request)) } }

            assertEquals(status to message, failure.code to failure.body)
        }
    }

    private companion object {
        /** A made-up key, long enough to stand for a real one. */
        const val SECRET = "sk-ant-made-up-for-tests-0000wxyz"
    }
}
