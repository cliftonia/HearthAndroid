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
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/**
 * What is sent to a service that speaks the OpenAI chat format, and how its streamed replies and its refusals are
 * read. No request leaves the test: a stand-in answers in the service's place.
 */
class OpenAiChatServiceTests {
    private fun endpoint(address: String = "https://openai-compatible.invalid/v1", key: String? = SECRET) = ChatEndpoint(address, key?.let(ApiKey::of))

    private val request = OpenAiChatRequestDto(
        model = "gpt-x",
        messages = listOf(OpenAiMessageDto("system", "Be brief."), OpenAiMessageDto("user", "What is this?", imagesBase64 = listOf("QUJD"))),
    )

    private fun answering(vararg pieces: String, status: Int = 200) = ProviderStandIn(ProviderStandIn.Answer(*pieces, status = status))

    @Test
    fun `the models are asked for at the address, with the key as a bearer and nowhere else`() = runBlocking {
        val standIn = answering("""{"object":"list","data":[{"id":"gpt-x"},{"id":"gpt-y","context_length":8000}]}""")

        val models = OpenAiChatService(standIn.client).fetchModels(endpoint())

        val asked = standIn.asked.single()
        assertEquals("GET", asked.method)
        assertEquals("https://openai-compatible.invalid/v1/models", asked.url.toString())
        assertEquals("Bearer $SECRET", asked.header("Authorization"))
        assertEquals(1, standIn.headersHolding(SECRET))
        assertEquals(listOf("gpt-x", "gpt-y"), models.map { it.id })
        assertEquals(8000, models.last().contextLength)
    }

    @Test
    fun `a reply is asked for as a stream with its token counts, the picture as a data address`() = runBlocking {
        val standIn = answering("data: [DONE]\n\n")

        collected(OpenAiChatService(standIn.client).streamChat(endpoint(), request))

        val asked = standIn.asked.single()
        val json = standIn.json
        val messages = json.getValue("messages").jsonArray
        val parts = messages.last().jsonObject.getValue("content").jsonArray
        assertEquals("POST", asked.method)
        assertEquals("https://openai-compatible.invalid/v1/chat/completions", asked.url.toString())
        assertTrue(asked.body?.contentType().toString().startsWith("application/json"))
        assertEquals("Bearer $SECRET", asked.header("Authorization"))
        assertEquals(1, standIn.headersHolding(SECRET))
        assertEquals(JsonPrimitive("gpt-x"), json["model"])
        assertEquals(JsonPrimitive(true), json["stream"])
        assertEquals(JsonPrimitive(true), json.getValue("stream_options").jsonObject["include_usage"])
        assertNull(json["reasoning"])
        assertEquals(JsonPrimitive("Be brief."), messages.first().jsonObject["content"])
        assertEquals("What is this?", parts.first().jsonObject.getValue("text").jsonPrimitive.content)
        assertEquals("data:image/jpeg;base64,QUJD", parts.last().jsonObject.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content)
        assertFalse(SECRET in standIn.bodies.single())
        assertFalse(SECRET in asked.url.toString())
    }

    @Test
    fun `how hard to think is sent only when it is given`() = runBlocking {
        val standIn = answering("data: [DONE]\n\n")

        collected(OpenAiChatService(standIn.client).streamChat(endpoint(), request.copy(reasoning = OpenAiReasoningDto("none"))))

        assertEquals(JsonObject(mapOf("effort" to JsonPrimitive("none"))), standIn.json["reasoning"])
    }

    @Test
    fun `a service that asks for no key is sent none`() = runBlocking {
        val standIn = answering("""{"data":[]}""")

        OpenAiChatService(standIn.client).fetchModels(endpoint(key = null))

        assertNull(standIn.asked.single().header("Authorization"))
    }

    @Test
    fun `nothing is sent to a plain address out on the internet`() {
        val standIn = answering("""{"data":[]}""")
        val subject = OpenAiChatService(standIn.client)
        val plain = endpoint("http://openai-compatible.invalid/v1")

        assertFailsWith<CloudAddressError> { runBlocking { subject.fetchModels(plain) } }
        assertFailsWith<CloudAddressError> { runBlocking { collected(subject.streamChat(plain, request)) } }

        assertTrue(standIn.asked.isEmpty())
    }

    @Test
    fun `a reply is read whole though its lines arrive in pieces, past comments and up to the line that ends it`() = runBlocking {
        val standIn = answering(
            ": OPENROUTER PROCESSING\n\n",
            """data: {"choices":[{"delta":{"role":"assistant","reasoning":"Let me "}}]}""" + "\n\ndata: {\"choices\":[{\"delta\":{\"con",
            "tent\":\"Hel\"}}]}\n\n",
            "data: {\"choices\":[{\"delta\":{\"content\":\"lo\"},\"finish_reason\":\"stop\"}],\"usage\":null}\r\n\r\n",
            """data: {"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":5,"total_tokens":17}}""" + "\n\n",
            "data: [DONE]\n\n",
            """data: {"choices":[{"delta":{"content":"never read"}}]}""" + "\n\n",
        )

        val chunks = collected(OpenAiChatService(standIn.client).streamChat(endpoint(), request))

        assertEquals(listOf("Let me "), chunks.mapNotNull { it.choices?.firstOrNull()?.delta?.reasoning })
        assertEquals(listOf("Hel", "lo"), chunks.mapNotNull { it.choices?.firstOrNull()?.delta?.content })
        assertEquals(OpenAiUsageDto(promptTokens = 12, completionTokens = 5), chunks.last().usage)
        assertEquals(4, chunks.size)
    }

    @Test
    fun `thinking is read under each of the names services give it`() {
        fun delta(json: String) = OpenAiChatChunkDto.delta(hearthJson.decodeFromString(JsonObject.serializer(), json))
        val plain = delta("""{"reasoning_content":"thinking"}""")
        val detailed = delta("""{"content":null,"reasoning_details":[{"type":"reasoning.text","text":"step "},{"text":"two"}]}""")
        val both = delta("""{"reasoning":"once","reasoning_details":[{"text":"once"}]}""")
        val odd = delta("""{"content":7,"reasoning":{"a":1},"reasoning_details":"none"}""")

        assertEquals("thinking", plain.reasoning)
        assertEquals(OpenAiDeltaDto(content = null, reasoning = "step two"), detailed)
        assertEquals("once", both.reasoning)
        assertEquals(OpenAiDeltaDto(), odd)
    }

    @Test
    fun `a failure reported in the middle of a reply ends it, with the status it gives`() {
        val standIn = answering(
            """data: {"choices":[{"delta":{"content":"Hel"}}]}""" + "\n\n",
            """data: {"error":{"code":429,"message":"Rate limited"},"choices":[{"delta":{"content":""},"finish_reason":"error"}]}""" + "\n\n",
            """data: {"choices":[{"delta":{"content":"never read"}}]}""" + "\n\n",
        )
        val texts = mutableListOf<String>()

        val failure = assertFailsWith<HttpError.Status> {
            runBlocking {
                OpenAiChatService(standIn.client).streamChat(endpoint(), request).collect { chunk ->
                    texts += chunk.choices.orEmpty().mapNotNull { it.delta?.content }
                }
            }
        }

        assertEquals(429 to "Rate limited", failure.code to failure.body)
        assertEquals(listOf("Hel"), texts)
    }

    @Test
    fun `a failure in a reply that gives a word for its code is the service's own complaint, without the key`() {
        val standIn = answering("""data: {"error":{"code":"bad_key","message":"Key $SECRET is wrong"}}""" + "\n\n")

        val failure = assertFailsWith<HttpError.Server> { runBlocking { collected(OpenAiChatService(standIn.client).streamChat(endpoint(), request)) } }

        assertEquals("Key … is wrong", failure.detail)
    }

    @Test
    fun `a refusal is thrown with the service's own message, without the key it repeats`() {
        val message = """{"error":{"message":"Incorrect API key provided: $SECRET.","type":"invalid_request_error","code":"invalid_api_key"}}"""

        val listing = assertFailsWith<HttpError.Status> {
            runBlocking { OpenAiChatService(answering(message, status = 401).client).fetchModels(endpoint()) }
        }
        val replying = assertFailsWith<HttpError.Status> {
            runBlocking { collected(OpenAiChatService(answering(message, status = 401).client).streamChat(endpoint(), request)) }
        }

        assertEquals(401 to "Incorrect API key provided: ….", listing.code to listing.body)
        assertEquals(401 to "Incorrect API key provided: ….", replying.code to replying.body)
        assertFalse(SECRET in listing.toString() + listing.message + replying.toString() + replying.message)
    }

    @Test
    fun `an account out of credit is told apart from one that asks too often`() {
        fun status(type: String, code: String) = assertFailsWith<HttpError.Status> {
            val body = """{"error":{"message":"No","type":"$type","param":null,"code":"$code"}}"""
            runBlocking { collected(OpenAiChatService(answering(body, status = 429).client).streamChat(endpoint(), request)) }
        }.code

        assertEquals(402, status("insufficient_quota", "insufficient_quota"))
        assertEquals(402, status("insufficient_quota", "credit_balance_exhausted"))
        assertEquals(402, status("insufficient_quota", "project_spend_limit_exceeded"))
        assertEquals(429, status("requests", "rate_limit_exceeded"))
        assertEquals(429, status("rate_limit_error", "slow_down"))
    }

    @Test
    fun `a refusal is put into words wherever the service wrote them, and never with the key`() {
        fun refusal(body: String) = assertFailsWith<HttpError.Status> {
            runBlocking { OpenAiChatService(answering(body, status = 400).client).fetchModels(endpoint()) }
        }.body

        assertEquals("Bad key …", refusal("""{"error":"Bad key $SECRET"}"""))
        assertEquals("No such model", refusal("""{"message":"No such model"}"""))
        assertEquals("Quota used up", refusal("""[{"error":{"code":429,"message":"Quota used up"}}]"""))
        assertEquals("<html>… was refused</html>", refusal("<html>$SECRET was refused</html>"))
        assertEquals(500, refusal("x".repeat(2000)).length)
    }

    private companion object {
        /** A made-up key, long enough to stand for a real one. */
        const val SECRET = "sk-made-up-for-tests-0000wxyz"
    }
}
