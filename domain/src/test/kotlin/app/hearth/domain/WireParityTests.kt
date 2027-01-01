package app.hearth.domain

import app.hearth.data.ConversationBodyDto
import app.hearth.data.MessageBranchDto
import app.hearth.data.SyncUnknownFieldsDto
import app.hearth.data.SyncWire
import app.hearth.data.hearthJson
import java.nio.file.Files
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/**
 * What the other apps write into a chat is read, kept, and written back as it came: a summary of its earlier part,
 * the model and figures of every attempt at a reply, its persona, and its other versions.
 */
class WireParityTests {

    /**
     * A chat as the iPhone app writes it, carrying everything of the five, with identifiers in capitals as it writes them.
     * Fields it writes as `null` are left out, as this app has always written them.
     */
    private val wireBody: JsonObject = run {
            val first = UUID.randomUUID().toString().uppercase()
            val second = UUID.randomUUID().toString().uppercase()
            val aside = UUID.randomUUID().toString().uppercase()
            val text = """
                {
                  "schema": 1,
                  "title": "Tides",
                  "modelId": "example-model:latest",
                  "isPinned": false,
                  "createdAt": "2026-11-16T09:30:12.345Z",
                  "lastActivityAt": "2026-11-16T09:31:12.345Z",
                  "messages": [
                    {"id": "$first", "role": "user", "text": "When?", "thinking": "", "sources": [],
                     "images": [], "documents": [], "otherVersions": [], "versionIndex": 0, "isResearch": false,
                     "createdAt": "2026-11-16T09:30:12.345Z", "contextSummary": "Goal\nA trip."},
                    {"id": "$second", "role": "assistant", "text": "At six.", "thinking": "", "sources": [],
                     "images": [], "documents": [],
                     "otherVersions": [{"text": "Early.", "thinking": "", "sources": [],
                       "modelId": "another-model:latest", "statistics": {"outputTokens": 48, "generationSeconds": 3.2, "promptTokens": 310}}],
                     "versionIndex": 1, "isResearch": false, "createdAt": "2026-11-16T09:30:13.345Z",
                     "modelId": "example-model:latest",
                     "statistics": {"outputTokens": 512, "generationSeconds": 12.25, "promptTokens": 1204, "firstWordSeconds": 0.75}}
                  ],
                  "branches": [
                    {"id": "${UUID.randomUUID().toString().uppercase()}", "parentId": "$first", "messages": [
                      {"id": "$aside", "role": "assistant", "text": "At seven.", "thinking": "", "sources": [],
                       "images": [], "documents": [], "otherVersions": [], "versionIndex": 0, "isResearch": false,
                       "createdAt": "2026-11-16T09:30:12.845Z", "modelId": "another-model:latest",
                       "statistics": {"outputTokens": 9, "generationSeconds": 0.5}, "contextSummary": "Older."}
                    ]},
                    {"id": "${UUID.randomUUID().toString().uppercase()}", "messages": [
                      {"id": "${UUID.randomUUID().toString().uppercase()}", "role": "user", "text": "Where?", "thinking": "",
                       "sources": [], "images": [], "documents": [], "otherVersions": [], "versionIndex": 0,
                       "isResearch": false, "createdAt": "2026-11-16T09:29:12.345Z"}
                    ]}
                  ],
                  "persona": {"name": "Harbour master", "instructions": "Answer as a harbour master would."}
                }
            """.trimIndent()
            Json.parseToJsonElement(text).jsonObject
        }

    private fun read(body: JsonObject, id: ConversationId = ConversationId.new()): Conversation =
        conversationFrom(SyncWire.fromJson(ConversationBodyDto.serializer(), body), id, WHEN)

    private fun written(conversation: Conversation): JsonObject = SyncWire.toJson(ConversationBodyDto.serializer(), conversationBody(conversation))

    /** The body with every identifier in lowercase, as every app reads them. */
    private fun lowered(body: JsonObject): JsonObject {
        val ids = Regex("\"(id|parentId)\":\"([0-9A-Fa-f-]{36})\"")
        val text = ids.replace(Json.encodeToString(JsonObject.serializer(), body)) { "\"${it.groupValues[1]}\":\"${it.groupValues[2].lowercase()}\"" }
        return Json.parseToJsonElement(text).jsonObject
    }

    @Test
    fun `a chat carrying a summary, models, figures, a persona and other versions is read with all of them`() {
        val conversation = read(wireBody)

        assertEquals("Goal\nA trip.", conversation.messages[0].contextSummary)
        assertEquals(ModelId("example-model:latest"), conversation.messages[1].modelId)
        assertEquals(ReplyStatistics(512, 12.25, 1204, 0.75), conversation.messages[1].statistics)
        assertEquals(ModelId("another-model:latest"), conversation.messages[1].otherVersions.single().modelId)
        assertEquals(ReplyStatistics(48, 3.2, 310), conversation.messages[1].otherVersions.single().statistics)
        assertEquals(ChatPersona("Harbour master", "Answer as a harbour master would."), conversation.persona)
        assertEquals(listOf(conversation.messages[0].id, null), conversation.branches.map { it.parentId })
        val aside = conversation.branches[0].messages.single()
        assertEquals(listOf("At seven.", "Older."), listOf(aside.text, aside.contextSummary))
        assertEquals(ReplyStatistics(outputTokens = 9, generationSeconds = 0.5), aside.statistics)
    }

    @Test
    fun `such a chat is written back to the wire exactly as it came`() {
        val body = wireBody

        assertEquals(lowered(body), written(read(body)))
    }

    @Test
    fun `such a chat is saved on this device and loaded again with nothing lost`() = runTest {
        val directory = Files.createTempDirectory("hearth").toFile()
        try {
            val conversation = read(wireBody)

            ConversationDataProvider.live(directory).save(conversation)
            val loaded = ConversationDataProvider.live(directory).loadAll().single()

            assertEquals(conversation, loaded)
            assertEquals(lowered(wireBody), written(loaded))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `appending a message to such a chat, and renaming it, drops none of what it carried`() = runTest {
        val files = mutableMapOf<ConversationId, Conversation>()
        val provider = ConversationDataProvider(
            loadAll = { files.values.toList() },
            save = { files[it.id] = it },
            delete = { files.remove(it) },
            deleteAll = { files.clear() },
        )
        val store = ConversationStore(provider)
        val received = read(wireBody)
        store.save(received)
        val added = Message(role = MessageRole.USER, text = "And tomorrow?", createdAt = WHEN + 5_000)

        store.save(received.copy(messages = received.messages + added))
        store.rename(received.id, "Tides at dawn")

        // What is on disk is what another launch reads; it goes through the saved form to be sure of that.
        val kept = hearthJson.decodeFromString(Conversation.serializer(), hearthJson.encodeToString(Conversation.serializer(), files.getValue(received.id)))
        val after = written(kept)
        val before = lowered(wireBody)
        assertEquals("Tides at dawn", after.getValue("title").jsonPrimitive.content)
        assertEquals(before.getValue("messages").jsonArray.toList(), after.getValue("messages").jsonArray.take(2))
        assertEquals("And tomorrow?", after.getValue("messages").jsonArray[2].jsonObject.getValue("text").jsonPrimitive.content)
        assertEquals(before["branches"], after["branches"])
        assertEquals(before["persona"], after["persona"])
    }

    @Test
    fun `what an earlier version kept beside a chat, not knowing it, is taken into the chat and still reaches the hub`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val id = ConversationId.new()
        val full = read(wireBody, id)
        // The chat as the earlier version held it: read without the five, which it kept in the journal to send back.
        val bare = full.copy(
            messages = full.messages.map { it.copy(contextSummary = null, modelId = null, statistics = null) },
            branches = emptyList(),
            persona = null,
        )
        val key = SyncItemKey(SyncItemKind.CONVERSATION, id.raw)
        val earlierKnown = SyncWire.conversationFields - setOf("branches", "persona")
        val kept = SyncUnknownFieldsDto(
            body = lowered(wireBody).filterKeys { it !in earlierKnown },
            messages = lowered(wireBody).getValue("messages").jsonArray.associate { message ->
                val fields = message.jsonObject
                fields.getValue("id").jsonPrimitive.content to fields.filterKeys { it in setOf("contextSummary", "modelId", "statistics") }
            },
        )
        device.conversations.save(bare)
        device.sync.updateJournal { it.copy(unknownFields = it.unknownFields + (key to kept)) }

        device.syncNow()
        // An edit made here afterwards, which makes a version of its own, loses none of those that were received.
        val adopted = assertNotNull(device.conversations.conversation(id))
        val edited = MessageVersions.settingAside(adopted.messages[1].id, adopted)
        device.conversations.save(edited)
        device.syncNow()

        assertEquals(full.messages, adopted.messages)
        assertEquals(full.branches to full.persona, adopted.branches to adopted.persona)
        assertNull(device.sync.journal.unknownFields[key])
        val onHub = SyncSamples.conversation(hub.envelope(SyncItemKind.CONVERSATION, id.raw))
        assertEquals(full.branches, onHub.branches.take(2))
        assertEquals(3, onHub.branches.size)
        assertEquals(full.persona, onHub.persona)
        assertEquals("Goal\nA trip.", onHub.messages[0].contextSummary)
    }

    @Test
    fun `a chat with none of them writes none of their fields, to the wire or to this device`() {
        val plain = Conversation(
            title = "Plain",
            messages = listOf(Message(role = MessageRole.ASSISTANT, text = "Hi", otherVersions = listOf(ReplyVersion("Hello")), versionIndex = 1)),
        )

        val wire = written(plain)
        val message = wire.getValue("messages").jsonArray[0].jsonObject
        val saved = hearthJson.encodeToString(Conversation.serializer(), plain)

        assertNull(wire["branches"])
        assertNull(wire["persona"])
        listOf("contextSummary", "modelId", "statistics").forEach { assertNull(message[it], it) }
        listOf("modelId", "statistics").forEach { assertNull(message.getValue("otherVersions").jsonArray[0].jsonObject[it], it) }
        listOf("branches", "persona", "contextSummary", "statistics").forEach { assertTrue(it !in saved, it) }
    }

    @Test
    fun `a branch with no messages is passed over, and one whose identifiers are not identifiers is not read`() {
        val id = UUID.randomUUID().toString()
        val empty = ConversationBodyDto(schema = 1, createdAt = WHEN, branches = listOf(MessageBranchDto(id = id, messages = emptyList())))

        assertTrue(conversationFrom(empty, ConversationId.new(), WHEN).branches.isEmpty())
        listOf(MessageBranchDto(id = "nope", messages = emptyList()), MessageBranchDto(id = id, parentId = "nope", messages = emptyList())).forEach { branch ->
            assertEquals(SyncMappingError.Kind.INVALID_IDENTIFIER, assertFailsWith<SyncMappingError> { branchFrom(branch) }.kind)
        }
    }

    @Test
    fun `a persona without instructions is read as none`() {
        val body = JsonObject(wireBody + ("persona" to Json.parseToJsonElement("""{"name":"Empty","instructions":""}""")))

        assertNull(read(body).persona)
    }

    @Test
    fun `the persona's role is told to the model after the project and before what is known of the user`() {
        val builder = PromptBuilder(
            instructions = "Be brief.",
            memories = listOf(Memory(MemoryId("m1"), "Lives in Brisbane", isFromUser = true, createdAt = 0, updatedAt = 0)),
            persona = ChatPersona("Harbour\nmaster", "  Answer as a harbour master would.\n"),
        )

        val system = builder.messages(listOf(Message(role = MessageRole.USER, text = "Hi")), emptyList(), now = WHEN).first().text

        val role = "For this conversation, take on this role the user has set up, named \"Harbour master\":\nAnswer as a harbour master would."
        assertTrue(role in system)
        assertTrue(system.indexOf("Be brief.") < system.indexOf(role) && system.indexOf(role) < system.indexOf("Lives in Brisbane"))
        assertNull(PromptBuilder.personaPart(ChatPersona("Empty", "  ")))
    }

    private companion object {
        /** 2026-11-16T09:30:12.345Z */
        const val WHEN = 1_794_821_412_345L
    }
}
