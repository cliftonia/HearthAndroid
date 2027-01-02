package app.hearth.data

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Where the app's one web client will send a request over plain HTTP. Every name leads to this machine's own server,
 * so a request that got through would be seen there, and nothing leaves the machine.
 */
class PlainHttpTests {
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val asked = CopyOnWriteArrayList<String>()
    private var redirect: String? = null

    private val subject = OllamaService(
        HearthHttp.client.newBuilder()
            .dns(object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getLoopbackAddress()) })
            .build(),
    )

    private fun address(host: String) = "http://$host:${server.address.port}"

    @Before
    fun start() {
        server.createContext("/") { exchange ->
            asked += exchange.requestHeaders.getFirst("Host").substringBefore(':')
            val next = redirect
            redirect = null
            if (next != null) exchange.responseHeaders.add("Location", next)
            val body = """{"models":[]}""".toByteArray()
            exchange.sendResponseHeaders(if (next != null) 307 else 200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    @Test
    fun `a server out on the internet is never asked over plain HTTP`() {
        assertFailsWith<CloudAddressError> { runBlocking { subject.fetchModels(address("chat.example.com")) } }

        assertTrue(asked.isEmpty())
    }

    @Test
    fun `the user's own servers are asked over plain HTTP, and may redirect to one another`() {
        redirect = address("box.example.ts.net") + "/api/tags"

        runBlocking { subject.fetchModels(address("my-server.local")) }

        assertEquals(listOf("my-server.local", "box.example.ts.net"), asked.toList())
    }

    @Test
    fun `a redirect from one's own server to plain HTTP on the internet is not followed`() {
        redirect = address("chat.example.com") + "/api/tags"

        assertFailsWith<CloudAddressError> { runBlocking { subject.fetchModels(address("my-server.local")) } }

        assertEquals(listOf("my-server.local"), asked.toList())
    }
}
