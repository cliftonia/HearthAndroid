package app.hearth.domain

import app.hearth.data.MessageDto
import app.hearth.data.SyncWire
import app.hearth.data.hearthJson
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/** The versions of a reply remember the model that wrote each, and a comparison opens on the right two of them. */
class ReplyComparisonTests {
    private val gemma = ModelId("gemma4:latest")
    private val qwen = ModelId("library/qwen3:cloud")

    /** A reply by one model with an earlier attempt by another, the later one shown. */
    private val reply = Message(
        role = MessageRole.ASSISTANT,
        text = "Second.",
        otherVersions = listOf(ReplyVersion("First.", modelId = gemma)),
        versionIndex = 1,
        modelId = qwen,
        createdAt = WHEN,
    )

    @Test
    fun `a comparison opens on the shown version and the one before it`() {
        // The version shown, how many there are, and the two the comparison opens on.
        val cases = listOf((0 to 2) to (0 to 1), (1 to 2) to (0 to 1), (2 to 3) to (1 to 2), (0 to 3) to (0 to 1), (4 to 5) to (3 to 4), (9 to 2) to (0 to 1))
        cases.forEach { (asked, expected) ->
            val (shown, count) = asked
            assertEquals(expected, ReplyComparison.openingPair(shown, count), "$shown of $count")
        }
    }

    @Test
    fun `a reply with one version has nothing to compare`() {
        assertNull(ReplyComparison.openingPair(0, 1))
        assertNull(ReplyComparison.openingPair(0, 0))
    }

    @Test
    fun `a side steps through the versions and stops at either end`() {
        assertEquals(2, ReplyComparison.stepped(1, 1, 3))
        assertEquals(2, ReplyComparison.stepped(2, 1, 3))
        assertEquals(0, ReplyComparison.stepped(0, -1, 3))
    }

    @Test
    fun `each version keeps its model as another is shown, asked for again or given up`() {
        assertEquals(listOf(gemma, qwen), reply.allVersions.map { it.modelId })
        val first = reply.showingVersion(0)
        assertEquals("First." to gemma, first.text to first.modelId)
        assertEquals(reply.allVersions, first.allVersions)

        val third = first.startingNewVersion(writtenBy = qwen)
        assertEquals(2 to qwen, third.versionIndex to third.modelId)
        assertEquals(listOf(gemma, qwen), third.otherVersions.map { it.modelId })
        // An attempt that came to nothing leaves the latest of the others shown, by the model that wrote it.
        val left = assertNotNull(third.droppingShownVersion())
        assertEquals(Triple("Second.", qwen, 2), Triple(left.text, left.modelId, left.versionCount))
    }

    @Test
    fun `the model is named only where the versions are not all by one`() {
        val alone = Message(role = MessageRole.ASSISTANT, text = "Only.", modelId = gemma)
        val same = Message(
            role = MessageRole.ASSISTANT,
            text = "b",
            otherVersions = listOf(ReplyVersion("a", modelId = gemma)),
            versionIndex = 1,
            modelId = gemma,
        )
        val older = Message(role = MessageRole.ASSISTANT, text = "b", otherVersions = listOf(ReplyVersion("a")), versionIndex = 1, modelId = gemma)

        assertNull(ReplyComparison.shownModelName(alone))
        assertNull(ReplyComparison.shownModelName(same))
        assertEquals("qwen3", ReplyComparison.shownModelName(reply))
        assertEquals("gemma4", ReplyComparison.shownModelName(reply.showingVersion(0)))
        // A version written before the model was kept is not known to be by the same one, and has no name itself.
        assertEquals("gemma4", ReplyComparison.shownModelName(older))
        assertNull(ReplyComparison.shownModelName(older.showingVersion(0)))
    }

    @Test
    fun `a saved reply keeps the model of every version, and one saved before models were kept still reads`() {
        val saved = hearthJson.decodeFromString(Message.serializer(), hearthJson.encodeToString(Message.serializer(), reply))
        assertEquals(reply, saved)

        val old = """{"id":"${UUID.randomUUID()}","role":"ASSISTANT","text":"Second.","createdAt":0,""" +
            """"otherVersions":[{"text":"First.","thinking":"","sources":[]}],"versionIndex":1}"""
        val read = hearthJson.decodeFromString(Message.serializer(), old)
        assertNull(read.modelId)
        assertEquals(listOf(null, null), read.allVersions.map { it.modelId })
        assertEquals(listOf("First.", "Second."), read.allVersions.map { it.text })
    }

    @Test
    fun `the model of every version goes to the wire as modelId and back`() {
        val json = SyncWire.toJson(MessageDto.serializer(), messageBody(reply))

        assertEquals("library/qwen3:cloud", json.getValue("modelId").jsonPrimitive.content)
        assertEquals("gemma4:latest", json.getValue("otherVersions").jsonArray[0].jsonObject.getValue("modelId").jsonPrimitive.content)
        val text = Json.encodeToString(JsonObject.serializer(), json)
        assertEquals(reply, messageFrom(SyncWire.fromJson(MessageDto.serializer(), Json.parseToJsonElement(text).jsonObject)))
    }

    @Test
    fun `a message from the wire without models reads with none, and writes none back`() {
        val json = JsonObject(
            mapOf(
                "id" to JsonPrimitive(reply.id.raw.lowercase()),
                "role" to JsonPrimitive("assistant"),
                "text" to JsonPrimitive("Second."),
                "createdAt" to JsonPrimitive("2026-11-16T09:30:12Z"),
                "versionIndex" to JsonPrimitive(1),
                "otherVersions" to JsonArray(listOf(JsonObject(mapOf("text" to JsonPrimitive("First."))))),
            ),
        )

        val message = messageFrom(SyncWire.fromJson(MessageDto.serializer(), json))

        assertEquals(listOf(null, null), message.allVersions.map { it.modelId })
        val written = SyncWire.toJson(MessageDto.serializer(), messageBody(message))
        assertNull(written["modelId"])
        assertNull(written.getValue("otherVersions").jsonArray[0].jsonObject["modelId"])
    }

    private companion object {
        /** 2026-11-16T09:30:12.345Z */
        const val WHEN = 1_794_821_412_345L
    }
}
