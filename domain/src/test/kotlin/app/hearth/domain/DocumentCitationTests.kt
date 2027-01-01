package app.hearth.domain

import app.hearth.data.MessageDto
import app.hearth.data.SyncWire
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test

/** The passages a reply cited: which they are, how they are kept with the reply, and how they travel and are shared. */
class DocumentCitationTests {
    private val file = "0e0e0e0e-0000-4000-8000-00000000000a"
    private val passages = (1..4).map { DocumentPassage(file, "book.pdf", it * 10, it.takeIf { it < 3 }, "Passage   number\n$it of the book.") }
    private val cited = DocumentSource(2, file, "book.pdf", 12, 40, "It began so.")
    private val unpaged = DocumentSource(3, file, "notes<b>.txt", null, 3, "Notes began so.")

    @Test
    fun `every number cited outside code becomes a source, in order, once each`() {
        val reply = "First [6], then [5, 8] and [6] again.\n```\ncode [7]\n```\nNothing stands behind [9] or [4]."
        val sources = DocumentCitations.sources(reply, passages, firstNumber = 5)
        assertEquals(listOf(5, 6, 8), sources.map { it.number })
        assertEquals(listOf(10, 20, 40), sources.map { it.ordinal })
        assertEquals(listOf(1, 2, null), sources.map { it.page })
        assertEquals("Passage number 1 of the book.", sources.first().excerpt)
        assertTrue(DocumentCitations.sources("[1]", emptyList(), 1).isEmpty())
    }

    @Test
    fun `a range of numbers cites each of them`() {
        assertEquals(setOf(1, 2, 3, 7), ResearchCitationTransformer().citedNumbers("See [1-3] and [7]. Not `[9]`."))
    }

    // Kept and synced

    private val reply = Message(
        role = MessageRole.ASSISTANT,
        text = "Second [2].",
        documentSources = listOf(cited),
        otherVersions = listOf(ReplyVersion("First [3].", documentSources = listOf(unpaged)), ReplyVersion("None.")),
        versionIndex = 2,
    )

    @Test
    fun `cited passages go to the wire and back, apart from the web sources, with each attempt's own`() {
        val body = messageBody(reply)
        val json = SyncWire.toJson(MessageDto.serializer(), body)
        val written = json.getValue("documentSources").jsonArray.single().jsonObject
        assertEquals(setOf("number", "documentId", "name", "page", "ordinal", "excerpt"), written.keys)
        assertFalse("page" in json.getValue("otherVersions").jsonArray[0].jsonObject.getValue("documentSources").jsonArray.single().jsonObject)
        assertFalse("documentSources" in json.getValue("otherVersions").jsonArray[1].jsonObject)
        assertFalse("sources" in written)

        val read = messageFrom(SyncWire.fromJson(MessageDto.serializer(), json))
        assertEquals(reply.documentSources, read.documentSources)
        assertEquals(reply.otherVersions, read.otherVersions)
        assertTrue("documentSources" in SyncWire.messageFields)
    }

    @Test
    fun `a message that cited nothing says nothing of it, on the wire or on the device`() {
        val plain = Message(role = MessageRole.ASSISTANT, text = "Plain.")
        assertFalse("documentSources" in SyncWire.toJson(MessageDto.serializer(), messageBody(plain)))
        assertFalse("documentSources" in app.hearth.data.hearthJson.encodeToString(Message.serializer(), plain))
        val kept = app.hearth.data.hearthJson.encodeToString(Message.serializer(), reply)
        assertEquals(reply, app.hearth.data.hearthJson.decodeFromString(Message.serializer(), kept))
    }

    @Test
    fun `an entry without a number, a place or a file's identifier is dropped as it is read`() {
        val json = SyncWire.toJson(MessageDto.serializer(), messageBody(reply.copy(otherVersions = emptyList(), versionIndex = 0)))
        val whole = json.getValue("documentSources").jsonArray.single().jsonObject
        val entries = listOf(
            whole,
            JsonObject(whole - "number"),
            JsonObject(whole - "ordinal"),
            JsonObject(whole - "documentId"),
            JsonObject(whole + ("documentId" to JsonPrimitive("not-an-identifier"))),
            JsonObject(whole - "name" - "excerpt" - "page" + ("documentId" to JsonPrimitive(file.uppercase()))
                + ("later" to JsonPrimitive(1))),
        )
        val changed = JsonObject(json + ("documentSources" to JsonArray(entries)))

        val read = messageFrom(SyncWire.fromJson(MessageDto.serializer(), changed)).documentSources

        assertEquals(listOf(cited, DocumentSource(2, file, "", null, 40, "")), read)
    }

    @Test
    fun `each attempt at a reply carries its own cited passages as the user moves between them`() {
        val first = reply.showingVersion(0)
        assertEquals(listOf(unpaged), first.documentSources)
        assertEquals(listOf(emptyList(), listOf(cited)), first.otherVersions.map { it.documentSources })
        assertEquals(reply, first.showingVersion(2))

        val again = reply.startingNewVersion(now = 5)
        assertTrue(again.documentSources.isEmpty())
        assertEquals(listOf(listOf(unpaged), emptyList(), listOf(cited)), again.otherVersions.map { it.documentSources })
        assertEquals(reply.copy(id = again.id, createdAt = 5), again.droppingShownVersion()?.copy(modelId = null))
    }

    // Shared

    private val web = listOf(SearchSource("Slugs & snails", "https://example.com/slugs", ""))
    private val both = reply.copy(sources = web, documentSources = listOf(cited, unpaged))
    private val chat = Conversation(title = "Garden", messages = listOf(both, Message(role = MessageRole.ASSISTANT, text = "Web only.", sources = web)))

    @Test
    fun `Markdown lists the cited passages under their numbers, and the web sources beside them without`() {
        val markdown = ConversationExporter("You", "Hearth", "Untitled").markdown(chat)
        val listed = "- [Slugs & snails](https://example.com/slugs)\n\nFrom your files:\n- [2] book.pdf, p. 12\n- [3] notes<b>.txt, passage 3\n"
        assertTrue("Second [2].\n\n$listed" in markdown, markdown)
        assertTrue("Web only.\n\n1. [Slugs & snails](https://example.com/slugs)\n" in markdown)
    }

    @Test
    fun `a web page lists them the same way, every word escaped`() {
        val wording = ConversationHtmlExporter.Wording("You", "Hearth", "Untitled", "Sources", "Picture", "Left out", date = { "today" }, footer = { it })
        val html = ConversationHtmlExporter(wording).html(chat, now = 0)
        val link = "<a href=\"https://example.com/slugs\" rel=\"noopener noreferrer\">Slugs &amp; snails</a>"
        assertTrue("<h3 class=\"sources\">Sources</h3>\n<ul class=\"sources\">\n<li>$link</li>\n</ul>" in html)
        val files = "<li>[2] book.pdf, p. 12</li>\n<li>[3] notes&lt;b&gt;.txt, passage 3</li>"
        assertTrue("<h3 class=\"sources\">From your files</h3>\n<ul class=\"sources\">\n$files\n</ul>" in html, html)
        assertTrue("<ol class=\"sources\">\n<li><a href=\"https://example.com/slugs\"" in html)
        assertTrue("ul.sources" in html)
    }
}
