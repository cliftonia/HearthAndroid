package app.hearth.data

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * How the bytes of a streamed reply are told into lines, and what is made of an answer that was no stream at all.
 * No request leaves the test: a stand-in answers in the service's place.
 */
class CloudStreamTests {
    private val endpoint = ChatEndpoint("https://cloud-stream.invalid/v1", ApiKey.of("sk-made-up-for-tests-0000wxyz"))
    private val request = OpenAiChatRequestDto(model = "gpt-x", messages = listOf(OpenAiMessageDto("user", "Hello")))

    private fun service(vararg pieces: String) = OpenAiChatService(ProviderStandIn(ProviderStandIn.Answer(*pieces)).client)

    private fun lines(text: String): List<String> {
        val buffer = ServerSentLineBuffer()
        return text.toByteArray().toList().mapNotNull(buffer::append) + listOfNotNull(buffer.finish())
    }

    @Test
    fun `a line ends at a line feed and nowhere else, and loses the carriage return before it`() {
        assertEquals(listOf("one", "two", "", "three"), lines("one\ntwo\r\n\nthree"))
        val separators = "a\u2028b\u2029c\u0085d\u000Be\u000Cf\rg"
        assertEquals(listOf(separators), lines(separators + "\n"))
        assertEquals(emptyList(), lines(""))
    }

    @Test
    fun `a line longer than about a megabyte is refused`() {
        val buffer = ServerSentLineBuffer()
        repeat(ServerSentLineBuffer.MAXIMUM_LENGTH) { assertNull(buffer.append(0x61)) }

        assertFailsWith<HttpError.InvalidResponse> { buffer.append(0x61) }
    }

    @Test
    fun `a line separator inside the words of a reply does not break the reply`() = runBlocking {
        val words = "one\u2028two\u2029three\u0085four"
        val subject = service("data: {\"choices\":[{\"delta\":{\"content\":\"$words\"}}]}\n\n", "data: [DONE]\n\n")

        val chunks = collected(subject.streamChat(endpoint, request))

        assertEquals(listOf(words), chunks.mapNotNull { it.choices?.firstOrNull()?.delta?.content })
    }

    @Test
    fun `an answer with no line feed in it is given up, not read without end`() {
        val subject = service("a".repeat(ServerSentLineBuffer.MAXIMUM_LENGTH + 1))

        assertFailsWith<HttpError.InvalidResponse> { runBlocking { collected(subject.streamChat(endpoint, request)) } }
    }

    @Test
    fun `an answer that is not a stream of events is a failure, not an empty reply`() {
        val bodies = listOf("""{"id":"x","choices":[{"message":{"role":"assistant","content":"Hello"}}]}""", "<html><body>Sign in</body></html>", "")

        bodies.forEach { body ->
            assertFailsWith<HttpError.InvalidResponse> { runBlocking { collected(service(body).streamChat(endpoint, request)) } }
        }
    }

    @Test
    fun `a stream that ends without the line that says so is still read to its end`() = runBlocking {
        val subject = service("""data: {"choices":[{"delta":{"content":"Hel"}}]}""")

        val chunks = collected(subject.streamChat(endpoint, request))

        assertEquals(listOf("Hel"), chunks.mapNotNull { it.choices?.firstOrNull()?.delta?.content })
    }

    @Test
    fun `the list of models says which of them must think, and any other use of the field is passed over`() = runBlocking {
        val list = """{"data":[{"id":"a/must","reasoning":{"mandatory":true}},{"id":"a/may","reasoning":{"mandatory":false}},""" +
            """{"id":"b/odd","reasoning":"yes"},{"id":"b/odder","reasoning":{"mandatory":"yes"}},{"id":"b/plain"}]}"""

        val models = service(list).fetchModels(endpoint)

        assertEquals(listOf("a/must", "a/may", "b/odd", "b/odder", "b/plain"), models.map { it.id })
        assertEquals(listOf(true, false, null, null, null), models.map { it.reasoning?.mandatory })
    }

    @Test
    fun `an answer that is not a list of models is a failure`() {
        assertFailsWith<HttpError.InvalidResponse> { runBlocking { service("<html><body>Sign in</body></html>").fetchModels(endpoint) } }
    }
}
