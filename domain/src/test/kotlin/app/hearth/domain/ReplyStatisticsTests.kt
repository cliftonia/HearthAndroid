package app.hearth.domain

import app.hearth.data.MessageDto
import app.hearth.data.OllamaChatChunkDto
import app.hearth.data.SyncWire
import app.hearth.data.hearthJson
import java.util.Locale
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test

/** How fast and how long a reply was: read from the server, summed over a turn, kept with each attempt, and written. */
class ReplyStatisticsTests {
    private val english = ReplyStatisticsFormatter(Locale.US)
    private val full = ReplyStatistics(outputTokens = 512, generationSeconds = 12.25, promptTokens = 1204, firstWordSeconds = 0.75)

    private fun reply(text: String, thinking: String = "") = Message(role = MessageRole.ASSISTANT, text = text, thinking = thinking, createdAt = WHEN)

    /** The events of one turn over a model that plays back one scripted reply per request. */
    private suspend fun events(rounds: List<List<ChatDelta>>, mode: SearchMode = SearchMode.OFF): List<ChatInteractor.Event> {
        var asked = 0
        val interactor = ChatInteractor(
            chat = ChatDataProvider(
                fetchModels = { emptyList() },
                streamChat = { _, _ -> rounds[asked++].let { deltas -> flow { deltas.forEach { emit(it) } } } },
                complete = { _, _ -> "" },
            ),
            search = SearchDataProvider(search = { _, _ -> listOf(SearchSource("Tides", "https://tides.example/a", "06:12")) }),
            // The clock stands still, so the first word is timed at nothing.
            now = { 0 },
        )
        val turn = ChatInteractor.Turn(
            history = listOf(Message(role = MessageRole.USER, text = "Question")),
            model = ChatModel(ModelId("m"), canUseTools = true),
            settings = ServerSettings(ollamaAddress = "chat.example", searchAddress = "search.example", isPageReadingEnabled = false),
            searchMode = mode,
        )
        return interactor.run(turn).toList()
    }

    // Working out and writing the figures

    @Test
    fun `the speed is the tokens written over the time they took, written whole from ten up`() {
        assertEquals(512 / 12.25, ReplyStatisticsFormatter.tokensPerSecond(full))
        assertEquals(
            ReplyStatisticsFormatter.Parts(tokensPerSecond = "42", outputTokens = 512, promptTokens = 1204, firstWordSeconds = "0.8"),
            english.parts(full),
        )
    }

    @Test
    fun `a speed under ten keeps one decimal place, and one that rounds to ten does not`() {
        val cases = listOf(Triple(48, 10.0, "4.8"), Triple(99, 10.0, "9.9"), Triple(999, 100.0, "10"), Triple(100, 10.0, "10"), Triple(3000, 2.0, "1,500"))
        cases.forEach { (tokens, seconds, expected) ->
            assertEquals(expected, english.parts(ReplyStatistics(outputTokens = tokens, generationSeconds = seconds)).tokensPerSecond)
        }
    }

    @Test
    fun `numbers are written the way the user's region writes them`() {
        val german = ReplyStatisticsFormatter(Locale.GERMANY)

        assertEquals("4,8", german.parts(ReplyStatistics(outputTokens = 48, generationSeconds = 10.0)).tokensPerSecond)
        assertEquals("1.204", german.count(1204))
        assertEquals("1,204", english.count(1204))
    }

    @Test
    fun `no speed is worked out from a time that is nothing or missing`() {
        listOf(0.0, -1.0, null).forEach { seconds ->
            val statistics = ReplyStatistics(outputTokens = 512, generationSeconds = seconds, promptTokens = 1204)

            assertNull(ReplyStatisticsFormatter.tokensPerSecond(statistics))
            assertEquals(ReplyStatisticsFormatter.Parts(outputTokens = 512, promptTokens = 1204), english.parts(statistics))
        }
    }

    @Test
    fun `only the figures that are known are shown, and without any from the server nothing is`() {
        val promptOnly = english.parts(ReplyStatistics(promptTokens = 30))

        assertEquals(ReplyStatisticsFormatter.Parts(promptTokens = 30), promptOnly)
        assertFalse(promptOnly.isEmpty)
        assertTrue(english.parts(null).isEmpty)
        assertTrue(english.parts(ReplyStatistics(firstWordSeconds = 0.5)).isEmpty)
        assertTrue(english.parts(ReplyStatistics(outputTokens = 0, generationSeconds = 0.0, promptTokens = 0)).isEmpty)
    }

    // From the server

    @Test
    fun `the figures are read from the last piece of a reply, its time in seconds`() {
        val last = OllamaChatChunkDto.fromLine("""{"done":true,"prompt_eval_count":1204,"eval_count":512,"eval_duration":12250000000}""")
        val earlier = OllamaChatChunkDto.fromLine("""{"message":{"role":"assistant","content":"Hi"},"done":false}""")
        val silent = OllamaChatChunkDto.fromLine("""{"message":{"role":"assistant","content":""},"done":true}""")

        assertEquals(ReplyStatistics(outputTokens = 512, generationSeconds = 12.25, promptTokens = 1204), ChatDataProvider.statistics(last))
        assertNull(ChatDataProvider.statistics(earlier))
        assertNull(ChatDataProvider.statistics(silent))
    }

    @Test
    fun `a turn that went back to the web sums what was written and keeps the last call's prompt`() = runTest {
        val events = events(
            listOf(
                listOf(
                    ChatDelta.SearchRequested(SearchRequest("tides")),
                    ChatDelta.Statistics(ReplyStatistics(outputTokens = 20, generationSeconds = 1.0, promptTokens = 100)),
                ),
                listOf(ChatDelta.Text("High at six."), ChatDelta.Statistics(ReplyStatistics(outputTokens = 80, generationSeconds = 3.0, promptTokens = 900))),
            ),
            SearchMode.AUTOMATIC,
        )

        assertEquals(
            ChatInteractor.Event.Statistics(ReplyStatistics(outputTokens = 100, generationSeconds = 4.0, promptTokens = 900, firstWordSeconds = 0.0)),
            events.last(),
        )
        assertEquals(1, events.count { it is ChatInteractor.Event.Statistics })
    }

    @Test
    fun `a server that reports nothing leaves a turn without figures`() = runTest {
        val events = events(listOf(listOf(ChatDelta.Thinking("Hm"), ChatDelta.Text("Hello"))))

        assertEquals(listOf(ChatInteractor.Event.Thinking("Hm"), ChatInteractor.Event.Text("Hello")), events)
    }

    @Test
    fun `figures add up over the calls of a turn, a missing one taken as nothing`() {
        val first = ReplyStatistics(outputTokens = 20, promptTokens = 100)
        val second = ReplyStatistics(generationSeconds = 3.0)

        assertEquals(ReplyStatistics(outputTokens = 20, generationSeconds = 3.0, promptTokens = 100), first.adding(second))
        assertEquals(ReplyStatistics(), ReplyStatistics().adding(ReplyStatistics()))
        assertTrue(ReplyStatistics(firstWordSeconds = 1.0).isEmpty)
    }

    // Kept with each attempt

    @Test
    fun `each attempt at a reply keeps its own figures, whichever is shown`() {
        val slow = ReplyStatistics(outputTokens = 10, generationSeconds = 5.0)
        val first = reply("First.", thinking = "Hm").keeping(slow)

        val second = first.startingNewVersion().copy(text = "Second.")
        val finished = second.keeping(full)

        assertEquals("Hm", first.thinking)
        assertNull(second.statistics)
        assertEquals(listOf(slow, full), finished.allVersions.map { it.statistics })
        assertEquals(slow, finished.showingVersion(0).statistics)
        assertEquals(listOf(slow, full), finished.showingVersion(0).allVersions.map { it.statistics })
        assertEquals(full, finished.copy(text = "Second, longer.").statistics)
        assertEquals(full, finished.summarising("Earlier.").statistics)
    }

    // Saved and synced

    @Test
    fun `the figures are saved with a message and its other attempts, and old data reads without any`() {
        val reply = reply("Second.").copy(
            otherVersions = listOf(ReplyVersion("First.", statistics = full)),
            versionIndex = 1,
        ).keeping(ReplyStatistics(outputTokens = 7))
        val old = """{"id":"${UUID.randomUUID()}","role":"ASSISTANT","text":"Second.","createdAt":0,""" +
            """"otherVersions":[{"text":"First.","thinking":"","sources":[]}],"versionIndex":1}"""

        val back = hearthJson.decodeFromString(Message.serializer(), hearthJson.encodeToString(Message.serializer(), reply))
        val read = hearthJson.decodeFromString(Message.serializer(), old)

        assertEquals(reply, back)
        assertEquals(listOf(full, ReplyStatistics(outputTokens = 7)), back.allVersions.map { it.statistics })
        assertEquals(listOf(null, null), read.allVersions.map { it.statistics })
        assertFalse("statistics" in hearthJson.encodeToString(Message.serializer(), reply("Plain.")))
    }

    @Test
    fun `the figures go to the wire as statistics and back, and a reply without any writes none`() {
        val reply = reply("Second.").copy(otherVersions = listOf(ReplyVersion("First.", statistics = full)), versionIndex = 1)
            .keeping(ReplyStatistics(outputTokens = 7, generationSeconds = 0.5))

        val json = SyncWire.toJson(MessageDto.serializer(), messageBody(reply))
        val back = messageFrom(SyncWire.fromJson(MessageDto.serializer(), json))
        val plain = SyncWire.toJson(MessageDto.serializer(), messageBody(reply("Plain.")))

        assertEquals(JsonPrimitive(7), json.getValue("statistics").jsonObject["outputTokens"])
        assertNull(json.getValue("statistics").jsonObject["promptTokens"])
        assertEquals(JsonPrimitive(1204), json.getValue("otherVersions").jsonArray[0].jsonObject.getValue("statistics").jsonObject["promptTokens"])
        assertEquals(reply.allVersions.map { it.statistics }, back.allVersions.map { it.statistics })
        assertNull(plain["statistics"])
    }

    @Test
    fun `figures from another device that name nothing a server reported are read as none`() {
        val json = SyncWire.toJson(MessageDto.serializer(), messageBody(reply("Second.").keeping(ReplyStatistics(firstWordSeconds = 0.5))))

        assertNull(messageFrom(SyncWire.fromJson(MessageDto.serializer(), json)).statistics)
    }

    private companion object {
        /** 2026-11-16T09:30:12.345Z */
        const val WHEN = 1_794_821_412_345L
    }
}
