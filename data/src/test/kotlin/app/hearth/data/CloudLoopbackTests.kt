package app.hearth.data

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test

/**
 * What the real client does on a real connection, which a stand-in inside the client cannot show: a redirect is not
 * followed, and a reply that is stopped closes its connection. The server is this machine's own, on a port of its
 * choosing; nothing leaves it.
 */
class CloudLoopbackTests {
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val asked = CopyOnWriteArrayList<Pair<String, String?>>()
    private val request = OpenAiChatRequestDto(model = "gpt-x", messages = listOf(OpenAiMessageDto("user", "Hello")))

    private val endpoint get() = ChatEndpoint("http://127.0.0.1:${server.address.port}/v1", ApiKey.of(SECRET))

    private fun serve(path: String, handler: (HttpExchange) -> Unit) {
        server.createContext(path) { exchange ->
            asked += exchange.requestURI.path to exchange.requestHeaders.getFirst("Authorization")
            handler(exchange)
        }
    }

    @After
    fun stop() = server.stop(0)

    @Test
    fun `a redirect is never followed, so the key never goes where it was not sent`() {
        serve("/v1/") { exchange ->
            exchange.responseHeaders.add("Location", "http://127.0.0.1:${server.address.port}/elsewhere/models")
            exchange.sendResponseHeaders(307, -1)
            exchange.close()
        }
        serve("/elsewhere/") { exchange ->
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        server.start()
        val subject = OpenAiChatService()

        val listing = assertFailsWith<HttpError.Status> { runBlocking { subject.fetchModels(endpoint) } }
        val replying = assertFailsWith<HttpError.Status> { runBlocking { subject.streamChat(endpoint, request).collect { } } }

        assertEquals(listOf(307, 307), listOf(listing.code, replying.code))
        assertEquals(listOf("/v1/models" to "Bearer $SECRET", "/v1/chat/completions" to "Bearer $SECRET"), asked.toList())
    }

    @Test
    fun `stopping a reply being written closes its connection`() {
        val closed = CountDownLatch(1)
        serve("/v1/") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            val body = exchange.responseBody
            try {
                body.write("data: {\"choices\":[{\"delta\":{\"content\":\"Hel\"}}]}\n\n".toByteArray())
                // Goes on writing until the other end is gone.
                while (true) {
                    body.write(": still writing\n\n".toByteArray())
                    body.flush()
                    Thread.sleep(10)
                }
            } catch (_: IOException) {
                closed.countDown()
            }
        }
        server.start()

        val first = runBlocking { OpenAiChatService().streamChat(endpoint, request).first() }

        assertEquals("Hel", first.choices?.firstOrNull()?.delta?.content)
        assertTrue(closed.await(10, TimeUnit.SECONDS))
    }

    private companion object {
        /** A made-up key, long enough to stand for a real one. */
        const val SECRET = "sk-made-up-for-tests-0000wxyz"
    }
}
