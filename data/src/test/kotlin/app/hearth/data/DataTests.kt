package app.hearth.data

import java.io.IOException
import java.net.InetAddress
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test

class PageAddressPolicyTests {

    @Test
    fun `public https pages are allowed`() {
        assertTrue(PageAddressPolicy.isAllowedForm("https://example.com/article"))
        assertTrue(PageAddressPolicy.isAllowedForm("https://news.example.co.uk/a?b=c"))
    }

    @Test
    fun `anything but a public https name is refused`() {
        val refused = listOf(
            "http://example.com/",
            "https://192.168.1.1/",
            "https://8.8.8.8/",
            "https://[::1]/",
            "https://localhost/",
            "https://router.local/",
            "https://server.tailnet.ts.net/",
            "https://printer.lan/",
            "https://user:secret@example.com/",
            "file:///etc/passwd",
            "not an address",
        )
        refused.forEach { assertFalse(PageAddressPolicy.isAllowedForm(it), it) }
    }

    @Test
    fun `private and special addresses are not public`() {
        val notPublic = listOf(
            "10.0.0.1", "172.16.0.1", "192.168.1.1", "100.64.0.1", "127.0.0.1", "169.254.169.254", "0.0.0.0", "224.0.0.1",
            "::1", "fe80::1", "fc00::1", "fd7a:115c:a1e0::1", "::ffff:192.168.1.1", "64:ff9b::a00:1", "2002:c0a8:101::1",
            "2001:0:1::1", "2001:db8::1", "::",
        )
        notPublic.forEach { assertFalse(PageAddressPolicy.isPublic(InetAddress.getByName(it).address), it) }
    }

    @Test
    fun `ordinary addresses are public`() {
        listOf("93.184.216.34", "1.1.1.1", "2606:4700:4700::1111", "64:ff9b::5db8:d822").forEach {
            assertTrue(PageAddressPolicy.isPublic(InetAddress.getByName(it).address), it)
        }
    }

    @Test
    fun `an address of the wrong length is not public`() {
        assertFalse(PageAddressPolicy.isPublic(byteArrayOf(1, 2, 3)))
    }
}

class OllamaDtoTests {

    @Test
    fun `a streamed line decodes text thinking and tool calls`() {
        val line = """{"message":{"role":"assistant","content":"Hi","thinking":"hm",""" +
            """"tool_calls":[{"function":{"name":"web_search","arguments":{"query":"weather","category":"news"}}}]},"done":false,"extra":1}"""
        val chunk = OllamaChatChunkDto.fromLine(line)
        assertEquals("Hi", chunk.message?.content)
        assertEquals("hm", chunk.message?.thinking)
        assertEquals("weather", chunk.message?.toolCalls?.single()?.function?.arguments?.query)
        assertEquals("news", chunk.message?.toolCalls?.single()?.function?.arguments?.category)
    }

    @Test
    fun `a tool call with an argument of the wrong kind is still read, without that argument`() {
        fun arguments(sent: String): OllamaToolArgumentsDto {
            val line = """{"message":{"content":"Hi","tool_calls":[{"function":{"name":"update_memory","arguments":$sent}}]}}"""
            val chunk = OllamaChatChunkDto.fromLine(line)
            assertEquals("Hi", chunk.message?.content)
            return chunk.message!!.toolCalls!!.single().function.arguments
        }
        // A number is its digits, which is how a model often names a memory.
        assertEquals(OllamaToolArgumentsDto(text = "Likes tea", id = "3"), arguments("""{"id":3,"text":"Likes tea"}"""))
        // A list, an object, a truth value or `null` is no argument at all, and the ones beside it are kept.
        assertEquals(OllamaToolArgumentsDto(category = "news"), arguments("""{"query":["a","b"],"category":"news","text":{"a":1},"id":null}"""))
        assertEquals(OllamaToolArgumentsDto(), arguments("""{"query":true,"id":false}"""))
        // Arguments of the right kind are read as they always were, and written as plain text.
        val whole = OllamaToolArgumentsDto(query = "weather", category = "news", text = "t", id = "m1")
        assertEquals(whole, arguments("""{"query":"weather","category":"news","text":"t","id":"m1"}"""))
        assertEquals(
            """{"query":"weather","id":"7"}""",
            hearthJson.encodeToString(OllamaToolArgumentsDto.serializer(), OllamaToolArgumentsDto(query = "weather", id = "7")),
        )
    }

    @Test
    fun `a request leaves out think and tools when they are not set`() {
        val request = OllamaChatRequestDto("m", listOf(OllamaMessageDto("user", "hello")), stream = true)
        val text = hearthJson.encodeToString(OllamaChatRequestDto.serializer(), request)
        assertFalse("think" in text)
        assertFalse("tools" in text)
        assertFalse("tool_calls" in text)
        assertTrue("\"stream\":true" in text)
    }

    @Test
    fun `a request carries the thinking level and the tools`() {
        val request = OllamaChatRequestDto(
            "m",
            emptyList(),
            stream = true,
            think = OllamaTools.thinkLevel("high"),
            tools = listOf(OllamaTools.webSearch) + OllamaTools.memory,
        )
        val text = hearthJson.encodeToString(OllamaChatRequestDto.serializer(), request)
        assertTrue("\"think\":\"high\"" in text)
        listOf("web_search", "save_memory", "update_memory", "delete_memory").forEach { assertTrue("\"name\":\"$it\"" in text, it) }
    }

    @Test
    fun `a context size is sent as num_ctx among the options, and left out when there is none`() {
        val sized = OllamaChatRequestDto("m", emptyList(), stream = true, options = OllamaOptionsDto(contextLength = 8192))
        val plain = OllamaChatRequestDto("m", emptyList(), stream = true)

        assertTrue("\"options\":{\"num_ctx\":8192}" in hearthJson.encodeToString(OllamaChatRequestDto.serializer(), sized))
        assertFalse("options" in hearthJson.encodeToString(OllamaChatRequestDto.serializer(), plain))
    }

    @Test
    fun `what a model can read at once, and any size its settings fix, are read from its description`() {
        val open = """{"parameters": "top_p 0.95\ntemperature    1", """ +
            """"model_info": {"general.name": "x", "qwen35.context_length": 262144, "tokens": ["a"]}}"""
        val fixed = """{"parameters": "stop \"<end>\"\nnum_ctx                        131072", """ +
            """"model_info": {"gemma3.context_length": 131072}}"""

        assertEquals(OllamaModelShowDto(contextLength = 262_144, fixedContextLength = null), OllamaModelShowDto.fromJson(open))
        assertEquals(OllamaModelShowDto(contextLength = 131_072, fixedContextLength = 131_072), OllamaModelShowDto.fromJson(fixed))
        assertEquals(OllamaModelShowDto(contextLength = null, fixedContextLength = null), OllamaModelShowDto.fromJson("{}"))
    }

    @Test
    fun `a model without capabilities decodes`() {
        val tags = hearthJson.decodeFromString(OllamaTagsDto.serializer(), """{"models":[{"name":"a:latest","details":{"parameter_size":"7B"}}]}""")
        assertEquals("7B", tags.models.single().details?.parameterSize)
        assertNull(tags.models.single().capabilities)
    }
}

class OllamaServiceTests {

    /** A service whose server always gives this answer, without a network. */
    private fun service(body: String, code: Int = 200) = OllamaService(
        OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("")
                .body(body.toResponseBody("text/plain".toMediaType()))
                .build()
        }.build(),
    )

    @Test
    fun `the models of a proper answer are listed`() = runBlocking {
        val models = service("""{"models":[{"name":"a:latest"},{"name":"b:latest"}]}""").fetchModels("http://host.example")
        assertEquals(listOf("a:latest", "b:latest"), models.map { it.name })
    }

    @Test
    fun `an answer that is not a list of models is a failure of the server`() = runBlocking {
        val answers = listOf("<html><body>Welcome</body></html>", "", "[1,2,3]", """{"models":"none"}""", """{"models":[{"nam""")
        answers.forEach { answer ->
            val failure = assertFailsWith<HttpError.Status>(answer) { service(answer).fetchModels("http://host.example") }
            assertEquals(200, failure.code)
            assertEquals(answer, failure.body)
        }
    }

    @Test
    fun `a model's description is read, and an answer that is not one is a failure of the server`() = runBlocking {
        val shown = service("""{"model_info":{"gemma3.context_length":131072}}""").showModel("http://host.example", "gemma3:latest")
        assertEquals(OllamaModelShowDto(contextLength = 131_072, fixedContextLength = null), shown)

        val failure = assertFailsWith<HttpError.Status> { service("<html></html>").showModel("http://host.example", "gemma3:latest") }
        assertEquals(200, failure.code)
    }

    @Test
    fun `a refusal is reported with its status`() = runBlocking {
        val failure = assertFailsWith<HttpError.Status> { service("not found", code = 404).fetchModels("http://host.example") }
        assertEquals(404, failure.code)
        // A refusal is an input/output failure, so callers that catch those catch it too.
        val asIoFailure: IOException = failure
        assertEquals(failure, asIoFailure)
    }
}

class FileStoreServiceTests {

    @Test
    fun `a file set aside keeps its text and is no longer loaded`() = runBlocking {
        val directory = Files.createTempDirectory("hearth").toFile()
        try {
            val store = FileStoreService(directory)
            assertNull(store.load("a.json"))
            assertFalse(store.setAside("a.json"))
            store.save("first", "a.json")
            store.save("other", "b.json")
            assertEquals("first", store.load("a.json"))
            assertTrue(store.setAside("a.json"))
            assertNull(store.load("a.json"))
            assertEquals(listOf("other"), store.loadAll())
            assertEquals("first", directory.resolve("a.json.corrupt").readText())
            // A second damaged file takes the place of the first copy.
            store.save("second", "a.json")
            assertTrue(store.setAside("a.json"))
            assertEquals("second", directory.resolve("a.json.corrupt").readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `a text flushed to the disk before it takes its name reads back as it was written, and leaves nothing half written`() = runBlocking {
        val directory = Files.createTempDirectory("hearth").toFile()
        try {
            val store = FileStoreService(directory)
            val text = "Sandy loam — 🙂\n".repeat(50_000)
            store.save("old", "a.txt")
            store.save(text, "a.txt", isDurable = true)
            store.saveEncoded("b.json", isDurable = true) { "{}" }

            assertEquals(text, store.load("a.txt"))
            assertEquals("{}", store.load("b.json"))
            assertEquals(listOf("a.txt", "b.json"), directory.list().orEmpty().sorted())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `files are read and made into values one at a time, leaving out those that make nothing and those set aside`() = runBlocking {
        val directory = Files.createTempDirectory("hearth").toFile()
        try {
            val store = FileStoreService(directory)
            assertTrue(store.loadEach { it }.isEmpty())
            store.save("12", "a.json")
            store.save("not a number", "b.json")
            store.save("30", "c.json")
            store.save("99", "d.json")
            assertTrue(store.setAside("d.json"))
            directory.resolve("e.json.tmp").writeText("7")

            assertEquals(listOf(12, 30), store.loadEach { it.toIntOrNull() }.sorted())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `bytes are kept and read back, and deleting everything leaves nothing behind`() = runBlocking {
        val directory = Files.createTempDirectory("hearth").toFile()
        try {
            val store = FileStoreService(directory)
            assertNull(store.loadBytes("photo.jpg"))
            store.saveBytes(byteArrayOf(1, 2, 3), "photo.jpg")
            store.saveBytes(byteArrayOf(9), "photo.jpg")
            assertEquals(listOf<Byte>(9), store.loadBytes("photo.jpg")?.toList())
            store.save("damaged", "a.json")
            assertTrue(store.setAside("a.json"))
            store.deleteAll()
            assertTrue(directory.listFiles().orEmpty().isEmpty())
            // Nothing to delete is not a failure.
            store.deleteAll()
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `saves of one name asked for together land in the order they were asked for`() = runBlocking {
        val directory = Files.createTempDirectory("hearth").toFile()
        try {
            val store = FileStoreService(directory)
            repeat(20) {
                // Each is begun before the one before it has been written.
                (1..50).map { number -> launch { store.save("$number", "a.json") } }.joinAll()
                assertEquals("50", store.load("a.json"))
                (1..50).map { number -> launch { store.saveBytes(byteArrayOf(number.toByte()), "photo.jpg") } }.joinAll()
                assertEquals(listOf<Byte>(50), store.loadBytes("photo.jpg")?.toList())
            }
            assertEquals(listOf("a.json", "photo.jpg"), directory.list().orEmpty().sorted())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `text that is slow to make is not overtaken by a save or removal asked for after it`() = runBlocking {
        val directory = Files.createTempDirectory("hearth").toFile()
        try {
            val store = FileStoreService(directory)
            val caller = Thread.currentThread()
            var encodedOnCaller = false
            repeat(20) {
                val slow = launch {
                    store.saveEncoded("a.json") {
                        encodedOnCaller = encodedOnCaller || Thread.currentThread() === caller
                        Thread.sleep(20)
                        "slow"
                    }
                }
                val quick = launch { store.save("quick", "a.json") }
                val gone = launch { store.saveEncoded("b.json") { Thread.sleep(20); "gone" } }
                val removal = launch { store.delete("b.json") }
                joinAll(slow, quick, gone, removal)
                assertEquals("quick", store.load("a.json"))
                assertNull(store.load("b.json"))
            }
            assertFalse(encodedOnCaller)
        } finally {
            directory.deleteRecursively()
        }
    }
}

class CancellationTests {

    @Test
    fun `a request whose caller is cancelled is closed, not left running`() = runBlocking {
        val started = CountDownLatch(1)
        val closed = CountDownLatch(1)
        // A server that never answers: the request ends only when it is cancelled.
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            started.countDown()
            while (!chain.call().isCanceled()) Thread.sleep(5)
            closed.countDown()
            throw IOException("Canceled")
        }.build()

        val asking = launch(Dispatchers.Default) { SearchService(client).search("https://search.example", "heat pumps") }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        asking.cancelAndJoin()

        assertTrue(closed.await(5, TimeUnit.SECONDS))
    }

    /** A client whose server never answers, so that a request ends only when it is cancelled. */
    private fun silentClient(started: CountDownLatch, closed: CountDownLatch) = OkHttpClient.Builder().addInterceptor { chain ->
        started.countDown()
        while (!chain.call().isCanceled()) Thread.sleep(5)
        closed.countDown()
        throw IOException("Canceled")
    }.build()

    @Test
    fun `listing models, unloading them and speech are closed when their caller is cancelled`() = runBlocking {
        val asks = listOf<suspend (OkHttpClient) -> Unit>(
            { OllamaService(it).fetchModels("http://host.example") },
            { OllamaService(it).unloadModels("http://host.example") },
            { SpeechService(it).synthesize("http://host.example", "Hello", "voice") },
            { SpeechService(it).fetchVoices("http://host.example") },
        )
        asks.forEach { ask ->
            val started = CountDownLatch(1)
            val closed = CountDownLatch(1)
            val client = silentClient(started, closed)
            var failure: Throwable? = null
            val asking = launch(Dispatchers.Default) {
                try {
                    ask(client)
                } catch (thrown: Throwable) {
                    failure = thrown
                    throw thrown
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            asking.cancelAndJoin()

            assertTrue(closed.await(5, TimeUnit.SECONDS))
            // The closed connection is a cancellation to the caller, never a network failure to show.
            assertTrue(failure is CancellationException, failure.toString())
        }
    }

    @Test
    fun `a streamed reply whose collector is cancelled is closed, and ends as a cancellation`() = runBlocking {
        val started = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val service = OllamaService(silentClient(started, closed))
        var failure: Throwable? = null
        val reading = launch(Dispatchers.Default) {
            try {
                service.streamChat("http://host.example", OllamaChatRequestDto(model = "a", messages = emptyList(), stream = true)).collect {}
            } catch (thrown: Throwable) {
                failure = thrown
                throw thrown
            }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        reading.cancelAndJoin()

        assertTrue(closed.await(5, TimeUnit.SECONDS))
        assertTrue(failure is CancellationException, failure.toString())
    }

    @Test
    fun `a failure while reading the answer reaches the caller`() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(503).message("")
                .body("busy".toResponseBody("text/plain".toMediaType())).build()
        }.build()

        val failure = assertFailsWith<HttpError.Status> { SearchService(client).search("https://search.example", "heat pumps") }

        assertEquals(503, failure.code)
        assertEquals("busy", failure.body)
    }
}
