package app.hearth.domain

import app.hearth.data.ChatGptExport
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.SerializationException
import org.junit.Test

/**
 * Reading the chats of a ChatGPT export: which messages of the tree are taken, how they are joined, named and dated,
 * and what is made of a file that is not an export. Every sample here is written by hand.
 */
class ChatGptImportTests {
    private val subject = ChatGptImport(pictureLabel = "[picture]")

    /** One node of a chat's tree, as the export writes it. */
    private fun node(id: String, parent: String?, children: List<String> = emptyList(), message: String = "null"): String {
        val above = parent?.let { "\"$it\"" } ?: "null"
        val below = children.joinToString(",") { "\"$it\"" }
        return "\"$id\": {\"id\": \"$id\", \"parent\": $above, \"children\": [$below], \"message\": $message}"
    }

    /** A message of plain text. */
    private fun message(role: String, text: String, time: String = "null", kind: String = "text", isHidden: Boolean = false): String =
        """
        {"id": "m", "author": {"role": "$role"}, "create_time": $time,
         "content": {"content_type": "$kind", "parts": ["$text"]},
         "metadata": {"is_visually_hidden_from_conversation": $isHidden, "model_slug": "gpt-4o"}}
        """

    /** A message of the given parts, as a chat with pictures or a voice chat writes one. */
    private fun parts(role: String, vararg parts: String): String =
        "{\"author\": {\"role\": \"$role\"}, \"content\": {\"content_type\": \"multimodal_text\", \"parts\": [${parts.joinToString(",")}]}}"

    /** A whole chat of the given nodes. */
    private fun chat(
        id: String = "c1",
        title: String = "\"Trip\"",
        times: Pair<String, String> = "100.5" to "300.25",
        current: String?,
        nodes: List<String>,
    ): String {
        val shown = current?.let { "\"current_node\": \"$it\"," }.orEmpty()
        return """
        {"title": $title, "create_time": ${times.first}, "update_time": ${times.second}, "conversation_id": "$id", $shown
         "mapping": {${nodes.joinToString(",")}}}
        """
    }

    private fun readText(text: String, held: Set<ConversationId> = emptySet()): ChatGptImport.Result =
        subject.result(ChatGptExport.conversations(text.byteInputStream()), held, NOW)

    private fun read(vararg chats: String, held: Set<ConversationId> = emptySet()) = readText("[${chats.joinToString(",")}]", held)

    /** A question with two answers to it, the second of which was the one shown, and what followed that. */
    private val branched = chat(
        current = "a2b",
        nodes = listOf(
            node("root", parent = null, children = listOf("sys")),
            node("sys", parent = "root", children = listOf("u1"), message = message("system", "Be kind.")),
            node("u1", parent = "sys", children = listOf("a1", "a2"), message = message("user", "Where to?", time = "110")),
            node("a1", parent = "u1", message = message("assistant", "Rome.", time = "120")),
            node("a2", parent = "u1", children = listOf("a2b"), message = message("assistant", "Lisbon.", time = "130")),
            node("a2b", parent = "a2", message = message("assistant", "Or Porto.", time = "140")),
        ),
    )

    @Test
    fun `the path to the current node is taken, other branches are left, and replies in a row are joined`() {
        val result = read(branched)

        val conversation = result.conversations.single()
        assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT), conversation.messages.map { it.role })
        assertEquals(listOf("Where to?", "Lisbon.\n\nOr Porto."), conversation.messages.map { it.text })
        assertEquals(listOf(110_000L, 130_000L), conversation.messages.map { it.createdAt })
        assertEquals("Trip", conversation.title)
        assertEquals(100_500L, conversation.createdAt)
        assertEquals(300_250L, conversation.updatedAt)
        assertNull(conversation.modelId)
        assertTrue(!conversation.isPrivate && conversation.isImported)
        assertEquals(0, result.unreadableCount)
        assertFalse(result.isCapped)
    }

    @Test
    fun `with no current node the last child is followed down from the root`() {
        val nodes = listOf(
            node("root", parent = null, children = listOf("u1")),
            node("u1", parent = "root", children = listOf("a1", "a2"), message = message("user", "Hello")),
            node("a1", parent = "u1", message = message("assistant", "First")),
            node("a2", parent = "u1", message = message("assistant", "Second")),
        )

        assertEquals(listOf("Hello", "Second"), read(chat(current = null, nodes = nodes)).conversations.single().messages.map { it.text })
    }

    @Test
    fun `hidden, system, tool, code and reasoning messages are passed over`() {
        val nodes = listOf(
            node("root", parent = null, children = listOf("h")),
            node("h", parent = "root", children = listOf("u"), message = message("user", "My hidden profile", isHidden = true)),
            node("u", parent = "h", children = listOf("t"), message = message("user", "Add 2 and 2")),
            node("t", parent = "u", children = listOf("c"), message = message("tool", "4")),
            node("c", parent = "t", children = listOf("th"), message = message("assistant", "print(2 + 2)", kind = "code")),
            node("th", parent = "c", children = listOf("a"), message = message("assistant", "Thinking it over", kind = "thoughts")),
            node("a", parent = "th", message = message("assistant", "It is 4.")),
        )

        assertEquals(listOf("Add 2 and 2", "It is 4."), read(chat(current = "a", nodes = nodes)).conversations.single().messages.map { it.text })
    }

    @Test
    fun `a call the assistant made to a tool is not taken for something it said`() {
        val call = """{"author": {"role": "assistant"}, "recipient": "bio", "content": {"content_type": "text", "parts": ["User likes tea."]}}"""
        val said = """{"author": {"role": "assistant"}, "recipient": "all", "content": {"content_type": "text", "parts": ["Noted."]}}"""
        val nodes = listOf(
            node("u", parent = null, children = listOf("c"), message = message("user", "Remember I like tea")),
            node("c", parent = "u", children = listOf("a"), message = call),
            node("a", parent = "c", message = said),
        )

        val conversation = read(chat(current = "a", nodes = nodes)).conversations.single()

        assertEquals(listOf("Remember I like tea", "Noted."), conversation.messages.map { it.text })
        assertTrue(conversation.isImported)
    }

    @Test
    fun `what was said in a voice chat is read as text, not counted as a picture`() {
        val sound = """{"content_type": "audio_asset_pointer", "asset_pointer": "sediment://x"}"""
        val asked = """{"content_type": "audio_transcription", "text": "How deep is the harbour?", "direction": "in"}"""
        val answered = """{"content_type": "audio_transcription", "text": "About twelve metres.", "direction": "out"}"""
        val nodes = listOf(
            node("u", parent = null, children = listOf("a"), message = parts("user", asked, sound)),
            node("a", parent = "u", message = parts("assistant", answered, sound)),
        )

        val texts = read(chat(current = "a", nodes = nodes)).conversations.single().messages.map { it.text }

        assertEquals(listOf("How deep is the harbour?", "About twelve metres."), texts)
    }

    @Test
    fun `text parts are joined by a blank line, and a message of pictures alone is named as one`() {
        val pointer = """{"content_type": "image_asset_pointer", "asset_pointer": "file-service://x"}"""
        val nodes = listOf(
            node("u1", parent = null, children = listOf("a1"), message = parts("user", pointer, "\"What is this?\"", "\"  \"", "\"And this?\"")),
            node("a1", parent = "u1", children = listOf("u2"), message = message("assistant", "A heron.")),
            node("u2", parent = "a1", children = listOf("a2"), message = parts("user", pointer)),
            node("a2", parent = "u2", message = message("assistant", "A crane.")),
        )

        val texts = read(chat(current = "a2", nodes = nodes)).conversations.single().messages.map { it.text }

        assertEquals(listOf("What is this?\n\nAnd this?", "A heron.", "[picture]", "A crane."), texts)
    }

    @Test
    fun `a chat with no title and no times is named from its first message and dated from its messages, then from now`() {
        val dated = listOf(
            node("u", parent = null, children = listOf("a"), message = message("user", "How do tides work?", time = "500")),
            node("a", parent = "u", message = message("assistant", "The moon pulls.", time = "\"560\"")),
        )
        val undated = listOf(
            node("u", parent = null, children = listOf("a"), message = message("user", "Hi")),
            node("a", parent = "u", message = message("assistant", "Hello")),
        )

        val result = read(
            chat(id = "dated", title = "null", times = "null" to "null", current = "a", nodes = dated),
            chat(id = "undated", title = "\"  \"", times = "null" to "null", current = "a", nodes = undated),
        )

        val (first, second) = result.conversations
        assertEquals("How do tides work?", first.title)
        assertEquals(500_000L, first.createdAt)
        assertEquals(560_000L, first.updatedAt)
        assertEquals("Hi", second.title)
        assertEquals(NOW, second.createdAt)
        assertEquals(listOf(NOW, NOW), second.messages.map { it.createdAt })
    }

    @Test
    fun `entries that are not chats, and chats with nothing the user wrote, are counted and the rest still read`() {
        val silent = chat(id = "silent", current = "a", nodes = listOf(node("a", parent = null, message = message("assistant", "Anyone there?"))))

        val result = read(branched, "42", "{\"title\": \"No tree\"}", silent)

        assertEquals(1, result.conversations.size)
        assertEquals(3, result.unreadableCount)
    }

    @Test
    fun `a file that is not an export is refused`() {
        listOf("[]", "[1, 2, 3]").forEach { text ->
            assertEquals(ChatImportErrorKind.NOT_AN_EXPORT, assertFailsWith<ChatImportError>(text) { readText(text) }.kind)
        }
        // One that is no list at all fails as it is read, which the interactor gives the same meaning.
        listOf("{\"title\": \"Trip\"}", "not json at all", "", "[$branched, {\"mapping\": ").forEach { text ->
            assertFailsWith<SerializationException>(text) { readText(text) }
        }
    }

    @Test
    fun `the same chat is given the same identifiers each time, and one already held is counted and left out`() {
        val first = read(branched)
        val again = read(branched, branched)
        val id = first.conversations.single().id

        assertEquals(listOf(id), again.conversations.map { it.id })
        assertEquals(first.conversations.single().messages.map { it.id }, again.conversations.single().messages.map { it.id })
        assertEquals(1, again.alreadyHereCount)

        val held = read(branched, held = setOf(id))
        assertTrue(held.conversations.isEmpty())
        assertEquals(1, held.alreadyHereCount)
    }

    @Test
    fun `identifiers are worked out from the export's own, as the iPhone app works them out`() {
        val nodes = listOf(node("u1", parent = null, message = message("user", "Hi")))
        val named = read(chat(current = "u1", nodes = nodes)).conversations.single()
        val unnamed = read(
            """{"title": "Trip", "create_time": 1700000000.5, "current_node": "u1", "mapping": {${nodes.single()}}}""",
            """{"current_node": "u1", "mapping": {${nodes.single()}}}""",
        ).conversations

        assertEquals("e8e4ac9d-7bc4-5a56-ab8f-09beaac8fe40", named.id.raw)
        assertEquals("86424d0d-1d10-5afe-b9e3-33e4006aef24", named.messages.single().id.raw)
        // A chat the file gives no identifier is named by its time, written in full, and its title.
        assertEquals(listOf("7c34f8b1-ec0c-59a2-9eae-7e221dfc9a3d", "9bb716f5-9000-5f30-ae65-c999ed53a383"), unnamed.map { it.id.raw })
    }

    @Test
    fun `a tree that leads back to itself is read once round and no further`() {
        val nodes = listOf(
            node("u", parent = "a", children = listOf("a"), message = message("user", "Hello")),
            node("a", parent = "u", children = listOf("u"), message = message("assistant", "Hi")),
        )

        assertEquals(listOf("Hello", "Hi"), read(chat(current = "a", nodes = nodes)).conversations.single().messages.map { it.text })
    }

    @Test
    fun `no more than the most chats are taken from one file, and a long message is cut`() {
        val long = "a".repeat(ChatGptImport.MAXIMUM_MESSAGE_LENGTH + 10)
        val chats = (0..ChatGptImport.MAXIMUM_CONVERSATIONS).map { index ->
            chat(id = "c$index", current = "u", nodes = listOf(node("u", parent = null, message = message("user", if (index == 0) long else "Hi"))))
        }

        val result = read(*chats.toTypedArray())

        assertEquals(ChatGptImport.MAXIMUM_CONVERSATIONS, result.conversations.size)
        assertTrue(result.isCapped)
        assertEquals(ChatGptImport.MAXIMUM_MESSAGE_LENGTH, result.conversations.first().messages.first().text.length)
    }

    private companion object {
        const val NOW = 2_000_000_000_000L
    }
}
