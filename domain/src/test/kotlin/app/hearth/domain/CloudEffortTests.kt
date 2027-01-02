package app.hearth.domain

import app.hearth.data.OpenAiModelDto
import app.hearth.data.hearthJson
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.encodeToString
import org.junit.Test

/** Which of OpenAI's and Gemini's models are taken to think, and the level each is told. */
class CloudEffortTests {
    private fun thinks(name: String, provider: CloudProviderKind) = OpenAiTransport.chatModel(OpenAiModelDto(id = name), provider)?.canThink

    private fun request(name: String, provider: CloudProviderKind, level: ThinkingLevel, canThink: Boolean = true) =
        ChatRequest(ChatModel(ModelAddress.of(provider, name).id, canThink = canThink), listOf(PromptMessage(PromptRole.USER, "Hi")), level)

    @Test
    fun `models known to think offer a choice of effort, and no others`() {
        val openAi = listOf("gpt-5.4-nano", "gpt-6.3-astra", "gpt-10", "o9-mini", "gpt-4.1", "gpt-4o", "gpt-5-chat-latest")
        val gemini = listOf("models/gemini-2.5-pro", "models/gemini-4-neon", "models/gemini-flash-latest", "models/gemini-2.0-flash", "models/gemma-4")

        assertEquals(listOf<Boolean?>(true, true, true, true, false, false, false), openAi.map { thinks(it, CloudProviderKind.OPENAI) })
        assertEquals(listOf<Boolean?>(true, true, true, false, false), gemini.map { thinks(it, CloudProviderKind.GEMINI) })
        assertEquals(false, thinks("gpt-6", CloudProviderKind.CUSTOM))
    }

    @Test
    fun `OpenAI is told a level the model has, and the least of them for off where it cannot stop`() {
        fun told(name: String) = ThinkingLevel.entries.associateWith {
            OpenAiResponsesTransport.requestDto(request(name, CloudProviderKind.OPENAI, it)).reasoning?.effort
        }
        fun words(off: String, low: String): Map<ThinkingLevel, String?> = mapOf(
            ThinkingLevel.OFF to off,
            ThinkingLevel.LOW to low,
            ThinkingLevel.MEDIUM to "medium",
            ThinkingLevel.HIGH to "high",
        )

        assertEquals(words(off = "none", low = "low"), told("gpt-5.4-nano"))
        assertEquals(words(off = "low", low = "low"), told("gpt-6.3-astra"))
        assertEquals(words(off = "medium", low = "medium"), told("gpt-5.4-pro"))
        assertNull(OpenAiResponsesTransport.requestDto(request("gpt-4o", CloudProviderKind.OPENAI, ThinkingLevel.HIGH, canThink = false)).reasoning)
    }

    @Test
    fun `Gemini is told in the field it reads, and for off as little as it allows`() {
        fun body(name: String, level: ThinkingLevel) =
            hearthJson.encodeToString(OpenAiTransport.requestDto(request(name, CloudProviderKind.GEMINI, level), CloudProviderKind.GEMINI))

        assertTrue("\"reasoning_effort\":\"none\"" in body("gemini-2.5-flash", ThinkingLevel.OFF))
        assertTrue("\"reasoning_effort\":\"low\"" in body("gemini-4-neon", ThinkingLevel.OFF))
        assertTrue("\"reasoning_effort\":\"high\"" in body("gemini-4-neon", ThinkingLevel.HIGH))
        assertTrue("\"reasoning\"" !in body("gemini-4-neon", ThinkingLevel.HIGH))
        assertNull(OpenAiTransport.requestDto(request("m", CloudProviderKind.CUSTOM, ThinkingLevel.HIGH), CloudProviderKind.CUSTOM).reasoningEffort)
    }
}
