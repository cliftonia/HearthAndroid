package app.hearth.domain

import app.hearth.data.ConversationBodyDto
import app.hearth.data.SyncWire
import app.hearth.data.hearthJson
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test

/** When the older turns of a long chat are summarised, where the cut falls, and how the summary is kept. */
class ChatCompactorTests {

    /** A chat of questions and replies in turn, each counted as a thousand tokens by [size]. */
    private fun chat(count: Int): List<Message> =
        (0 until count).map { Message(role = if (it % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT, text = "$it", createdAt = WHEN) }

    /** Every message a thousand tokens, but for those whose text names a size of its own. */
    private fun size(message: Message): Int = if (message.text.startsWith("size:")) message.text.drop(5).toIntOrNull() ?: 0 else 1000

    private fun plan(history: List<Message>, limit: Int? = null): CompactionPlan? = ChatCompactor.plan(history, limit, ::size)

    @Test
    fun `a chat under the threshold is left as it is`() {
        assertNull(plan(chat(24)))
    }

    @Test
    fun `a long chat keeps its newest eight thousand tokens and summarises the rest`() {
        val history = chat(30)

        val plan = assertNotNull(plan(history))

        assertEquals(history.take(22), plan.summarised)
        assertEquals(history[22].id, plan.firstKeptId)
        assertNull(plan.previousSummary)
    }

    @Test
    fun `the kept turns begin with a message of the user's, never with a reply`() {
        // The budget ends on the reply at 23, so the cut moves on to the question after it.
        val history = chat(31)

        val plan = assertNotNull(plan(history))

        assertEquals(history[24].id, plan.firstKeptId)
        assertEquals(MessageRole.USER, history[24].role)
    }

    @Test
    fun `the user's last message is kept even when it alone is larger than the kept turns may be`() {
        val history = chat(24) + listOf(Message(role = MessageRole.USER, text = "size:9000"), Message(role = MessageRole.ASSISTANT, text = "size:100"))

        val plan = assertNotNull(plan(history))

        assertEquals(history[24].id, plan.firstKeptId)
        assertEquals(24, plan.summarised.size)
    }

    @Test
    fun `a chat many times over the limit is summarised a piece at a time, each piece within half the limit`() {
        // Two hundred thousand tokens for a model that takes thirty-two thousand, as an imported chat can be.
        val history = chat(200).toMutableList()

        val first = assertNotNull(plan(history, limit = 32_000))
        history[16] = history[16].summarising("So far.")
        val second = assertNotNull(plan(history, limit = 32_000))

        assertEquals(16_000, ChatCompactor.maximumSummarisedTokens(32_000))
        assertEquals(24_000, ChatCompactor.maximumSummarisedTokens(null))
        assertEquals(history.take(16), first.summarised)
        assertEquals(history[16].id, first.firstKeptId)
        assertEquals(MessageRole.USER, history[16].role)
        assertNull(first.previousSummary)
        // The summary so far is carried in the next request, so it counts towards what that request may hold.
        assertEquals(history.subList(16, 30), second.summarised)
        assertEquals("So far.", second.previousSummary)
        assertEquals(history[30].id, second.firstKeptId)
    }

    @Test
    fun `a summary written by another model is due as the chat's model says, and one request is half the smaller of the two`() {
        val history = chat(30)
        fun end(limit: Int?, writerLimit: Int?) = ChatCompactor.plan(history, limit, ::size, writerLimit)?.summarised?.size

        // The chat's model takes plenty, so the chat is due at twenty-four thousand whoever writes the summary.
        assertEquals(22, end(limit = 200_000, writerLimit = null))
        assertEquals(22, end(limit = 200_000, writerLimit = 200_000))
        // A writer that reads eight thousand is sent four thousand of it, and one that reads sixteen thousand eight.
        assertEquals(4, end(limit = 200_000, writerLimit = 8000))
        assertEquals(8, end(limit = 200_000, writerLimit = 16_000))
        // The writer taking more than the chat's model changes nothing: the smaller of the two still holds.
        assertEquals(end(limit = 16_000, writerLimit = null), end(limit = 16_000, writerLimit = 200_000))
        // A chat short enough for its own model is not summarised because the writer is small.
        assertNull(ChatCompactor.plan(chat(20), 200_000, ::size, writerLimit = 8000))
    }

    @Test
    fun `a model known to take little is summarised for sooner, and keeps fewer turns`() {
        val history = chat(8)

        assertNull(plan(history))
        // The newest two thousand tokens are kept, and of the six thousand before them one request carries four.
        assertEquals(history[4].id, plan(history, limit = 8000)?.firstKeptId)
        assertEquals(4, plan(history.take(7), limit = 8000)?.summarised?.size)
        assertEquals(6000, ChatCompactor.threshold(8000))
        assertEquals(24_000, ChatCompactor.threshold(200_000))
        assertEquals(ChatCompactor.MAXIMUM_TOKENS, ChatCompactor.threshold(null))
        assertEquals(8000, ChatCompactor.MAXIMUM_TAIL_TOKENS)
    }

    @Test
    fun `only what follows the standing summary is weighed, and the new summary takes its place`() {
        val plain = chat(40)
        val late = plain.toMutableList().also { it[30] = it[30].summarising("Earlier.") }
        assertNull(plan(late))

        val history = plain.toMutableList().also { it[10] = it[10].summarising("Earlier.") }
        val plan = assertNotNull(plan(history))

        assertEquals(history.subList(10, 32), plan.summarised)
        assertEquals("Earlier.", plan.previousSummary)
        assertEquals(history[32].id, plan.firstKeptId)
    }

    @Test
    fun `a chat already cut down to its recent turns has nothing older left to summarise`() {
        val history = listOf(Message(role = MessageRole.USER, text = "size:30000"), Message(role = MessageRole.ASSISTANT, text = "size:100"))

        assertNull(plan(history))
    }

    @Test
    fun `what is sent begins at the last message that carries a summary`() {
        val history = chat(6).toMutableList().also {
            it[2] = it[2].summarising("First.")
            it[4] = it[4].summarising("Second.")
        }

        assertEquals(SentHistory("Second.", history.drop(4)), ChatCompactor.sent(history))
        assertEquals(history[4].id, ChatCompactor.checkpointId(history))
        assertEquals(SentHistory(null, chat(2).let { it }).summary, ChatCompactor.sent(chat(2)).summary)
        assertNull(ChatCompactor.checkpointId(chat(6)))
    }

    // Keeping the summary

    @Test
    fun `the summary goes to the wire and back, and is left out of a message that has none`() {
        val messages = listOf(
            Message(role = MessageRole.USER, text = "One", createdAt = WHEN),
            Message(role = MessageRole.USER, text = "Two", createdAt = WHEN).summarising("Earlier."),
        )
        val conversation = Conversation(title = "Long", messages = messages, createdAt = WHEN, updatedAt = WHEN)

        val written = SyncWire.toJson(ConversationBodyDto.serializer(), conversationBody(conversation))
        val back = conversationFrom(SyncWire.fromJson(ConversationBodyDto.serializer(), written), conversation.id, WHEN)
        val fields = written.getValue("messages").jsonArray.map { it.jsonObject }

        assertEquals(listOf(null, "Earlier."), back.messages.map { it.contextSummary })
        assertEquals(listOf(null, JsonPrimitive("Earlier.")), fields.map { it["contextSummary"] })
    }

    @Test
    fun `a saved chat keeps its summary, and one saved before summaries existed still loads`() {
        val plain = Conversation(title = "Old", messages = listOf(Message(role = MessageRole.USER, text = "One")))
        val summarised = plain.replacing(plain.messages[0].summarising("Earlier."))

        val old = hearthJson.encodeToString(Conversation.serializer(), plain)

        assertFalse("contextSummary" in old)
        assertEquals(plain, hearthJson.decodeFromString(Conversation.serializer(), old))
        assertEquals(summarised, hearthJson.decodeFromString(Conversation.serializer(), hearthJson.encodeToString(Conversation.serializer(), summarised)))
    }

    private companion object {
        /** 2026-11-16T09:30:12.345Z */
        const val WHEN = 1_794_821_412_345L
    }
}
