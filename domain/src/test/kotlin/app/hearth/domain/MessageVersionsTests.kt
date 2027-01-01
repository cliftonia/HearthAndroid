package app.hearth.domain

import app.hearth.data.hearthJson
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** Setting aside what followed an edited message, numbering the versions at one point, and stepping between them. */
class MessageVersionsTests {

    /** A message written at the given second, so that the order of the versions is known. */
    private fun message(text: String, second: Int, role: MessageRole = MessageRole.USER) = Message(role = role, text = text, createdAt = second * 1000L)

    /** A question and its reply, written at the given second and the one after. */
    private fun turn(text: String, second: Int) = listOf(message(text, second), message("Re: $text", second + 1, MessageRole.ASSISTANT))

    /** The chat as it stands once the message at the given place has been edited into the given turn. */
    private fun editing(conversation: Conversation, index: Int, text: String, second: Int): Conversation {
        val cut = MessageVersions.settingAside(conversation.messages[index].id, conversation)
        return cut.copy(messages = cut.messages + turn(text, second))
    }

    private fun texts(conversation: Conversation) = conversation.messages.map { it.text }

    /** Every message of the chat, on screen or set aside. */
    private fun everyId(conversation: Conversation) = (conversation.messages + conversation.branches.flatMap { it.messages }).map { it.id }

    /** Whether no message is held twice, no branch is empty, and every branch hangs from a message still held. */
    private fun isSound(conversation: Conversation): Boolean {
        val ids = everyId(conversation)
        val known = ids.toSet()
        return known.size == ids.size && conversation.branches.all { it.messages.isNotEmpty() && (it.parentId == null || it.parentId in known) }
    }

    private fun place(conversation: Conversation, index: Int) = MessageVersions.versions(conversation.messages[index].id, conversation)

    @Test
    fun `setting a message aside keeps it and what followed as a branch after the message before it`() {
        val chat = Conversation(messages = turn("One", 1) + turn("Two", 3))

        val cut = MessageVersions.settingAside(chat.messages[2].id, chat)

        assertEquals(chat.messages.take(2), cut.messages)
        val branch = cut.branches.single()
        assertEquals(chat.messages[1].id, branch.parentId)
        assertEquals(chat.messages.drop(2), branch.messages)
        assertEquals(chat, MessageVersions.settingAside(MessageId.new(), chat))
    }

    @Test
    fun `a message with no other version is the first of one`() {
        val chat = Conversation(messages = turn("One", 1))

        assertEquals(VersionPlace(0, 1), place(chat, 0))
        assertNull(MessageVersions.versions(MessageId.new(), chat))
    }

    @Test
    fun `the versions keep their numbers whichever of them is on screen`() {
        var chat = Conversation(messages = turn("One", 1) + turn("A", 3))
        chat = editing(chat, 2, "B", 10)
        chat = editing(chat, 2, "C", 20)
        val whole = everyId(chat).toSet()

        val seen = mutableListOf<String>()
        for (offset in listOf(0, -1, -1, 2, -1, 1)) {
            chat = MessageVersions.switching(chat.messages[2].id, offset, chat)
            val place = place(chat, 2)
            seen += "${chat.messages[2].text} ${(place?.index ?: -1) + 1}/${place?.count ?: 0}"
            assertTrue(isSound(chat))
            assertEquals(whole, everyId(chat).toSet())
        }

        assertEquals(listOf("C 3/3", "B 2/3", "A 1/3", "C 3/3", "B 2/3", "C 3/3"), seen)
        assertEquals(listOf("One", "Re: One", "C", "Re: C"), texts(chat))
    }

    @Test
    fun `stepping past either end, or from a message not on screen, changes nothing`() {
        val chat = editing(Conversation(messages = turn("A", 1)), 0, "B", 10)
        val shown = chat.messages[0].id

        assertEquals(chat, MessageVersions.switching(shown, 1, chat))
        assertEquals(chat, MessageVersions.switching(shown, -2, chat))
        assertEquals(chat, MessageVersions.switching(chat.branches[0].messages[0].id, 1, chat))
    }

    @Test
    fun `versions of the first message hang from nothing, and those inside a set-aside version return with it`() {
        val first = Conversation(messages = turn("One", 1) + turn("Two", 3))
        var chat = editing(first, 2, "Two again", 10)
        chat = editing(chat, 0, "One again", 20)

        assertTrue(chat.branches.any { it.parentId == null })
        assertEquals(listOf("One again", "Re: One again"), texts(chat))
        assertEquals(1, place(chat, 0)?.index)

        chat = MessageVersions.switching(chat.messages[0].id, -1, chat)
        assertEquals(listOf("One", "Re: One", "Two again", "Re: Two again"), texts(chat))
        assertEquals(VersionPlace(1, 2), place(chat, 2))

        chat = MessageVersions.switching(chat.messages[2].id, -1, chat)
        assertEquals(first.messages, chat.messages)
        assertTrue(isSound(chat))

        // There and back again leaves the same versions in the same places.
        chat = MessageVersions.switching(chat.messages[0].id, 1, chat)
        chat = MessageVersions.switching(chat.messages[0].id, -1, chat)
        assertEquals(first.messages, chat.messages)
        assertEquals(2, place(chat, 2)?.count)
    }

    @Test
    fun `an eleventh version drops the oldest one set aside, and the branches that hung inside it`() {
        // The first version holds a version of its own, at its second question.
        var chat = editing(Conversation(messages = turn("First", 1) + turn("Inner", 3)), 2, "Inner again", 5)
        for (number in 2..10) chat = editing(chat, 0, "Version $number", number * 10)
        assertEquals(MessageVersions.MAXIMUM_COUNT, place(chat, 0)?.count)
        assertEquals(10, MessageVersions.MAXIMUM_COUNT)
        assertEquals(10, chat.branches.size)

        chat = editing(chat, 0, "Version 11", 200)

        assertEquals(VersionPlace(9, MessageVersions.MAXIMUM_COUNT), place(chat, 0))
        val kept = chat.branches.flatMap { it.messages }.map { it.text }
        assertFalse("First" in kept)
        assertFalse("Inner" in kept)
        assertFalse("Inner again" in kept)
        assertTrue("Version 2" in kept)
        assertEquals(9, chat.branches.size)
        assertTrue(isSound(chat))
    }

    @Test
    fun `versions set aside with photos are dropped, oldest first, once together they are over the budget`() {
        // Three megabytes of picture in every question, as four million characters of Base64, so that three versions
        // set aside are over eight.
        val photo = "A".repeat(4 * 1024 * 1024)
        fun pictured(text: String, second: Int) = listOf(
            Message(role = MessageRole.USER, text = text, images = listOf(photo), createdAt = second * 1000L),
            message("Re: $text", second + 1, MessageRole.ASSISTANT),
        )
        var chat = Conversation(messages = pictured("Version 1", 1))
        for (number in 2..4) {
            val cut = MessageVersions.settingAside(chat.messages[0].id, chat)
            chat = cut.copy(messages = cut.messages + pictured("Version $number", number * 10))
        }

        assertEquals(listOf("Version 2", "Version 3"), chat.branches.map { it.messages[0].text })
        assertTrue(MessageVersions.attachmentBytes(chat.branches) <= MessageVersions.MAXIMUM_ATTACHMENT_BYTES)
        assertEquals("Version 4", chat.messages[0].text)
        assertTrue(isSound(chat))
    }

    @Test
    fun `the version just left is kept even when it is the oldest`() {
        var chat = Conversation(messages = turn("Version 1", 1))
        for (number in 2..10) chat = editing(chat, 0, "Version $number", number * 10)
        chat = MessageVersions.switching(chat.messages[0].id, -9, chat)
        assertEquals("Version 1", chat.messages[0].text)

        chat = editing(chat, 0, "Version 11", 200)

        val kept = chat.branches.map { it.messages[0].text }
        assertTrue("Version 1" in kept)
        assertFalse("Version 2" in kept)
        assertEquals(MessageVersions.MAXIMUM_COUNT, place(chat, 0)?.count)
    }

    @Test
    fun `two versions written at the same moment are numbered by their identifiers, whatever their case`() {
        val low = Message(id = MessageId("0000000a-0000-4000-8000-000000000000"), role = MessageRole.USER, text = "Low", createdAt = 5)
        val high = Message(id = MessageId("0000000B-0000-4000-8000-000000000000"), role = MessageRole.USER, text = "High", createdAt = 5)
        val chat = Conversation(messages = listOf(high), branches = listOf(MessageBranch(parentId = null, messages = listOf(low))))

        assertEquals(VersionPlace(1, 2), place(chat, 0))
        assertEquals("Low", MessageVersions.switching(high.id, -1, chat).messages.single().text)
    }

    @Test
    fun `the other versions of a chat survive a round trip through JSON, and a chat saved without any reads as having none`() {
        val question = Message(role = MessageRole.USER, text = "One")
        val edited = MessageVersions.settingAside(question.id, Conversation(title = "Kept", messages = listOf(question)))
            .copy(messages = listOf(Message(role = MessageRole.USER, text = "Two")))

        val decoded = hearthJson.decodeFromString(Conversation.serializer(), hearthJson.encodeToString(Conversation.serializer(), edited))
        val plain = hearthJson.encodeToString(Conversation.serializer(), Conversation(title = "Plain", messages = listOf(question)))

        assertEquals(edited, decoded)
        assertEquals(listOf(listOf(question)), decoded.branches.map { it.messages })
        assertFalse("branches" in plain)
        assertTrue(hearthJson.decodeFromString(Conversation.serializer(), plain).branches.isEmpty())
    }
}
