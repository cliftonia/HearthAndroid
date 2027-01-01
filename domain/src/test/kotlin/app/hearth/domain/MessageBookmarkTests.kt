package app.hearth.domain

import app.hearth.data.ConversationBodyDto
import app.hearth.data.SyncUnknownFieldsDto
import app.hearth.data.SyncWire
import app.hearth.data.hearthJson
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

/**
 * A bookmark on a message: set and taken away, kept on disk and through sync, and staying with its message as
 * replies are asked for again and versions of the chat are set aside.
 */
class MessageBookmarkTests {
    private val question = Message(role = MessageRole.USER, text = "Tomatoes?", createdAt = ASKED)
    private val reply = Message(role = MessageRole.ASSISTANT, text = "In spring.", createdAt = ASKED + 1_000)

    @Test
    fun `a message is bookmarked at a moment, and is as it was once the bookmark is taken away`() {
        val bookmarked = question.bookmarked(MARKED)

        assertFalse(question.isBookmarked)
        assertTrue(bookmarked.isBookmarked)
        assertEquals(MARKED, bookmarked.bookmarkedAt)
        assertEquals(question.id to question.text, bookmarked.id to bookmarked.text)
        assertEquals(question, bookmarked.bookmarked(null))
    }

    @Test
    fun `a bookmark is kept on disk, and a message saved before bookmarks reads as having none`() {
        val bookmarked = question.bookmarked(MARKED)

        val saved = hearthJson.encodeToString(Message.serializer(), bookmarked)
        val plain = hearthJson.encodeToString(Message.serializer(), question)

        assertEquals(bookmarked, hearthJson.decodeFromString(Message.serializer(), saved))
        assertFalse("bookmarkedAt" in plain)
        assertFalse(hearthJson.decodeFromString(Message.serializer(), plain).isBookmarked)
    }

    @Test
    fun `a bookmark goes to the wire and back, in the thread and in a set-aside version, and is left out where there is none`() {
        val branch = MessageBranch(messages = listOf(Message(role = MessageRole.USER, text = "Basil?", createdAt = ASKED).bookmarked(MARKED)))
        val chat = Conversation(title = "Garden", messages = listOf(question, reply.bookmarked(MARKED)), branches = listOf(branch), createdAt = ASKED)

        val body = conversationJson(chat)
        val back = conversationFrom(SyncWire.fromJson(ConversationBodyDto.serializer(), body), chat.id, chat.modifiedAt)

        val written = body.getValue("messages").objects()
        assertFalse("bookmarkedAt" in written.first())
        assertEquals(JsonPrimitive("2026-11-16T09:31:40.250Z"), written.last()["bookmarkedAt"])
        val aside = body.getValue("branches").objects().single().getValue("messages").objects().single()
        assertEquals(JsonPrimitive("2026-11-16T09:31:40.250Z"), aside["bookmarkedAt"])
        assertEquals(chat.messages, back.messages)
        assertEquals(listOf(branch), back.branches)
    }

    @Test
    fun `the wire example's bookmark is read into its reply, and no other message has one`() {
        val file = Spec.load("wire/conversation.json")
        val body = checkNotNull(file.child("put")?.child("body"))

        val conversation = conversationFrom(SyncWire.fromJson(ConversationBodyDto.serializer(), body), ConversationId(file.text("id").orEmpty()), 0)

        assertEquals(listOf(false, true), conversation.messages.map { it.isBookmarked })
        assertEquals(1_794_776_790_000, conversation.messages.last().bookmarkedAt)
        assertTrue(conversation.branches.flatMap { it.messages }.none { it.isBookmarked })
        // The field is one this app knows, so it is read and not kept aside as unknown.
        assertTrue(SyncUnknownFieldsDto.from(body, SyncWire.conversationFields).messages.values.none { "bookmarkedAt" in it })
    }

    @Test
    fun `a bookmark an earlier version kept beside a chat, not knowing it, is taken into the chat and still reaches the hub`() = runTest {
        val hub = FakeHub()
        val device = SyncDevice(hub)
        val aside = MessageBranch(messages = listOf(Message(role = MessageRole.USER, text = "Basil?", createdAt = ASKED - 1_000)))
        val bare = Conversation(title = "Garden", messages = listOf(question, reply), branches = listOf(aside), createdAt = ASKED)
        val key = SyncItemKey(SyncItemKind.CONVERSATION, bare.id.raw)
        // What the earlier version received with the reply, and with the message set aside, and could only keep to send back.
        val kept = mapOf("bookmarkedAt" to JsonPrimitive("2026-11-16T09:31:40.250Z"))
        device.conversations.save(bare)
        device.sync.updateJournal {
            it.copy(unknownFields = it.unknownFields + (key to SyncUnknownFieldsDto(messages = mapOf(reply.id.raw to kept, aside.messages[0].id.raw to kept))))
        }

        device.syncNow()

        val adopted = assertNotNull(device.conversations.conversation(bare.id))
        assertEquals(listOf(null, MARKED), adopted.messages.map { it.bookmarkedAt })
        assertEquals(listOf(MARKED), adopted.branches.single().messages.map { it.bookmarkedAt })
        assertNull(device.sync.journal.unknownFields[key])
        val onHub = SyncSamples.conversation(hub.envelope(SyncItemKind.CONVERSATION, bare.id.raw))
        assertEquals(adopted.messages to adopted.branches, onHub.messages to onHub.branches)
        // Taken away here afterwards, it is not put back from the old copy.
        device.conversations.save(adopted.replacing(adopted.messages[1].bookmarked(null)))
        device.syncNow()
        assertFalse(SyncSamples.conversation(hub.envelope(SyncItemKind.CONVERSATION, bare.id.raw)).messages[1].isBookmarked)
    }

    @Test
    fun `a reply keeps its bookmark when it is asked for again, and whichever of its attempts is shown`() {
        val bookmarked = reply.bookmarked(MARKED)

        val again = bookmarked.startingNewVersion().copy(text = "After the last frost.")

        assertEquals(MARKED, again.bookmarkedAt)
        assertEquals(MARKED, again.showingVersion(0).bookmarkedAt)
        assertEquals(MARKED, assertNotNull(again.droppingShownVersion()).bookmarkedAt)
        assertFalse(reply.startingNewVersion().isBookmarked)
    }

    @Test
    fun `a reply being written takes the place of its copy in the chat without touching the bookmark set there meanwhile`() {
        val chat = Conversation(title = "Garden", messages = listOf(question.bookmarked(MARKED), reply.bookmarked(MARKED)))

        val written = chat.replacingWritten(reply.copy(text = "In spring, after the frost."))
        val removed = chat.replacing(reply).replacingWritten(reply.bookmarked(MARKED))

        assertEquals(listOf("Tomatoes?", "In spring, after the frost."), written.messages.map { it.text })
        assertEquals(listOf(MARKED, MARKED), written.messages.map { it.bookmarkedAt })
        assertEquals(listOf(MARKED, null), removed.messages.map { it.bookmarkedAt })
    }

    @Test
    fun `a bookmark goes with its message into a version set aside, and comes back with it`() {
        val chat = Conversation(title = "Garden", messages = listOf(question.bookmarked(MARKED), reply))

        val cut = MessageVersions.settingAside(question.id, chat)
        val edited = cut.copy(messages = listOf(Message(role = MessageRole.USER, text = "Basil?", createdAt = ASKED + 60_000)))
        val back = MessageVersions.switching(edited.messages[0].id, -1, edited)

        assertTrue(edited.messages.none { it.isBookmarked })
        assertEquals(MARKED, edited.branches.first().messages.first().bookmarkedAt)
        assertEquals(chat.messages, back.messages)
        assertTrue(back.branches.flatMap { it.messages }.none { it.isBookmarked })
    }

    private companion object {
        /** 2026-11-16T09:30:12.000Z, and 2026-11-16T09:31:40.250Z. */
        const val ASKED = 1_794_821_412_000L
        const val MARKED = 1_794_821_500_250L
    }
}
