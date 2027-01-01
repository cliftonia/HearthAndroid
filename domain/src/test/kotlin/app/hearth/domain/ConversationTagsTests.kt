package app.hearth.domain

import app.hearth.data.ConversationBodyDto
import app.hearth.data.SyncUnknownFieldsDto
import app.hearth.data.SyncWire
import app.hearth.data.hearthJson
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Test

/**
 * The tags a chat carries: how the store adds and removes them, how they are kept on disk and through sync, and how
 * a search finds a chat by one.
 */
class ConversationTagsTests {
    private val garden = Conversation(title = "Garden", tags = listOf("Plants"), createdAt = day(1), updatedAt = day(1))
    private val boat = Conversation(title = "Boat", createdAt = day(2), updatedAt = day(2))
    private val secret = Conversation(title = "Secret", isPrivate = true, createdAt = day(3), updatedAt = day(3))

    /** What the store wrote to disk, and what it told sync. */
    private val saved = mutableListOf<Conversation>()
    private val told = mutableListOf<SyncLocalChange>()

    /** A moment long before [MOMENT], later for a higher number. */
    private fun day(number: Long) = number * 86_400_000

    /** A chat last active at [MOMENT], so that nothing but the words decides the order a search lists it in. */
    private fun chat(title: String, text: String = "", tags: List<String> = emptyList()) = Conversation(
        title = title,
        messages = if (text.isEmpty()) emptyList() else listOf(Message(role = MessageRole.USER, text = text)),
        tags = tags,
        createdAt = MOMENT,
        updatedAt = MOMENT,
    )

    /** A store whose disk already holds the three chats, loaded. */
    private suspend fun makeTestSubject(): ConversationStore {
        val provider = ConversationDataProvider(loadAll = { listOf(garden, boat, secret) }, save = { saved += it }, delete = {}, deleteAll = {})
        val subject = ConversationStore(provider) { MOMENT }
        subject.onLocalChange = { told += it }
        subject.load()
        return subject
    }

    private fun counted(vararg tags: Pair<String, Int>) = tags.map { (name, count) -> TagCount(name, count) }

    // The store

    @Test
    fun `a tag is added to a chat and taken from it, and the tags in use are counted`() = runTest {
        val subject = makeTestSubject()

        subject.addTags("  #Work ", boat.id)
        subject.addTags("boats, work", boat.id)

        assertEquals(listOf("Work", "boats"), subject.conversation(boat.id)?.tags)
        assertEquals(counted("boats" to 1, "Plants" to 1, "Work" to 1), subject.tags)

        subject.removeTag("WORK", boat.id)

        assertEquals(listOf("boats"), subject.conversation(boat.id)?.tags)
        assertEquals(listOf("boats", "Plants"), subject.tags.map { it.name })
        assertEquals(listOf(listOf("Work"), listOf("Work", "boats"), listOf("boats")), saved.map { it.tags })
    }

    @Test
    fun `a tag another chat carries is added as that chat spells it`() = runTest {
        val subject = makeTestSubject()

        subject.addTags("PLANTS", boat.id)

        assertEquals(listOf("Plants"), subject.conversation(boat.id)?.tags)
        assertEquals(counted("Plants" to 2), subject.tags)
    }

    @Test
    fun `a chat takes no more than eight tags, and a private chat none`() = runTest {
        val subject = makeTestSubject()

        subject.addTags("a,b,c,d,e,f,g,h,i", boat.id)
        subject.addTags("j", boat.id)
        subject.addTags("hidden", secret.id)
        subject.addTags("lost", ConversationId.new())

        assertEquals(listOf("a", "b", "c", "d", "e", "f", "g", "h"), subject.conversation(boat.id)?.tags)
        assertEquals(emptyList(), subject.conversation(secret.id)?.tags)
        // Typing that adds nothing writes nothing.
        assertEquals(1, saved.size)
    }

    @Test
    fun `tagging counts as a change for sync, as a rename does, and leaves the chat's place in the list alone`() = runTest {
        val subject = makeTestSubject()
        val before = assertNotNull(subject.conversation(garden.id))

        subject.addTags("herbs", garden.id)

        val after = assertNotNull(subject.conversation(garden.id))
        assertEquals(MOMENT, after.modifiedAt)
        assertTrue(after.modifiedAt > before.modifiedAt)
        assertEquals(before.updatedAt, after.updatedAt)
        assertEquals(listOf("Secret", "Boat", "Garden"), subject.conversations.value.map { it.title })
        assertEquals(listOf<SyncLocalChange>(SyncLocalChange.Changed(SyncItemKey.conversation(garden.id))), told)

        subject.removeTag("herbs", garden.id)
        subject.removeTag("herbs", garden.id)

        assertEquals(2, told.size)
        assertTrue(assertNotNull(subject.conversation(garden.id)).modifiedAt > after.modifiedAt)
    }

    @Test
    fun `a copy of the chat made before it was tagged does not undo the tags, nor does setting a version aside`() = runTest {
        val subject = makeTestSubject()
        subject.addTags("work", boat.id)
        val asked = Message(role = MessageRole.USER, text = "Paint the hull?")
        val branch = MessageBranch(parentId = null, messages = listOf(Message(role = MessageRole.USER, text = "Varnish the deck?")))

        // The open chat's own copy knows nothing of the tag; it saves a reply, and then an edit that sets a version aside.
        subject.save(boat.copy(messages = listOf(asked)))
        subject.save(boat.copy(messages = listOf(asked), branches = listOf(branch)))
        subject.rename(boat.id, "Renamed")
        subject.setPinned(true, boat.id)

        val kept = assertNotNull(subject.conversation(boat.id))
        assertEquals(listOf("work"), kept.tags)
        assertEquals(listOf(branch), kept.branches)
        assertEquals(listOf("work"), saved.last().tags)
    }

    @Test
    fun `the tags in use are counted once for the chats as they stand, and again only when a chat changes`() = runTest {
        val subject = makeTestSubject()

        val first = subject.tags
        assertEquals(counted("Plants" to 1), first)
        assertSame(first, subject.tags)

        subject.addTags("work", boat.id)
        val second = subject.tags
        assertNotSame(first, second)
        assertEquals(listOf("Plants", "work"), second.map { it.name })
        assertSame(second, subject.tags)

        subject.deleteRemote(garden.id)
        assertEquals(counted("work" to 1), subject.tags)
    }

    // On disk and on the wire

    @Test
    fun `tags are kept on disk in their order, and left out of a chat that has none`() {
        val tagged = Conversation(title = "Garden", tags = listOf("Plants", "to do"))

        val written = hearthJson.encodeToString(Conversation.serializer(), tagged)
        val plain = hearthJson.encodeToString(Conversation.serializer(), Conversation(title = "Boat"))

        assertEquals(tagged, hearthJson.decodeFromString(Conversation.serializer(), written))
        assertFalse(plain.contains("tags"))
        assertTrue(hearthJson.decodeFromString(Conversation.serializer(), plain).tags.isEmpty())
    }

    @Test
    fun `tags read from a file are made to the rule, and a chat is not lost for tags that are not tags`() {
        fun read(tags: String) = hearthJson.decodeFromString(Conversation.serializer(), """{"title":"Garden","tags":$tags}""")

        assertEquals(listOf("Plants", "a", "b"), read("""[" #Plants ","plants","",7,null,"a,b"]""").tags)
        assertEquals(TagRule.MAXIMUM_COUNT, read("""["1","2","3","4","5","6","7","8","9"]""").tags.size)
        assertEquals("Garden", read("null").title)
        assertTrue(read("null").tags.isEmpty())
        assertTrue(read(""""plants"""").tags.isEmpty())
        assertTrue(read("""{"a":["b"]}""").tags.isEmpty())
    }

    @Test
    fun `tags go to the wire and back, and are left out of the body of a chat that has none`() {
        val tagged = Conversation(title = "Garden", tags = listOf("Plants", "to do"), createdAt = MOMENT, updatedAt = MOMENT)

        val body = conversationJson(tagged)
        val back = conversationFrom(SyncWire.fromJson(ConversationBodyDto.serializer(), body), tagged.id, tagged.modifiedAt)

        assertEquals(JsonArray(listOf(JsonPrimitive("Plants"), JsonPrimitive("to do"))), body["tags"])
        assertEquals(tagged, back)
        assertFalse("tags" in conversationJson(Conversation(title = "Boat")))
        assertTrue("tags" in SyncWire.conversationFields)
    }

    @Test
    fun `tags from another device are made to the rule as they are read`() {
        val body = conversationJson(Conversation(title = "Garden", createdAt = MOMENT, updatedAt = MOMENT))
        val tags = JsonArray(listOf(" #Plants ", "plants", "", "a,b").map(::JsonPrimitive))

        val read = conversationFrom(SyncWire.fromJson(ConversationBodyDto.serializer(), JsonObject(body + ("tags" to tags))), garden.id, MOMENT)

        assertEquals(listOf("Plants", "a", "b"), read.tags)
    }

    @Test
    fun `a build that does not know tags carries them back to the hub, and one that does reads them out of what was kept`() {
        val tagged = conversationJson(Conversation(title = "Garden", tags = listOf("Plants"), createdAt = MOMENT, updatedAt = MOMENT))
        val untagged = conversationJson(Conversation(title = "Garden renamed", createdAt = MOMENT, updatedAt = MOMENT))
        val knownBefore = SyncWire.conversationFields - "tags"

        // The older build keeps the field it does not know, and puts it back into the body it writes.
        val kept = SyncUnknownFieldsDto.from(tagged, knownBefore)
        val sent = kept.mergedInto(untagged)

        assertEquals(mapOf("tags" to JsonArray(listOf(JsonPrimitive("Plants")))), kept.body)
        assertEquals(JsonArray(listOf(JsonPrimitive("Plants"))), sent["tags"])
        assertEquals(JsonPrimitive("Garden renamed"), sent["title"])
        assertEquals(listOf("Plants"), SyncWire.fromJson(ConversationBodyDto.serializer(), sent).tags)
        assertTrue(SyncUnknownFieldsDto.from(tagged, SyncWire.conversationFields).isEmpty)
    }

    // Searching

    @Test
    fun `a chat is found by the beginning of one of its tags, below a title that matches and above a message`() {
        val titled = chat("Recipes for winter")
        val tagged = chat("Sunday", "Soup?", tags = listOf("quick", "Recipes"))
        val said = chat("Monday", "Any recipes for leeks?")
        val index = ChatSearchIndex(listOf(said, tagged, titled, boat))

        val found = index.results("rec")

        assertEquals(listOf(titled.id, tagged.id, said.id), found.map { it.conversationId })
        assertEquals(listOf(null, "Recipes", null), found.map { it.tag })
        assertNull(found[1].match)
        assertEquals(listOf(null, "Recipes", null), index.results("RECIPES").map { it.tag })
    }

    @Test
    fun `a tag is found by its first letter too, and by a symbol it begins with, where no word is found`() {
        val tagged = chat("Sunday", "Soup?", tags = listOf("quick", "@home"))
        val index = ChatSearchIndex(listOf(tagged, boat))

        assertEquals(listOf(ChatSearchResult(tagged.id, null, "quick")), index.results("q"))
        assertEquals(listOf<String?>("@home"), index.results("@h").map { it.tag })
        assertTrue(index.results("uick").isEmpty())
    }

    @Test
    fun `a chat found by a tag and in a message is given with both, so that the message can be shown and jumped to`() {
        val both = chat("Sunday", "Three recipes for soup.", tags = listOf("Recipes"))
        val index = ChatSearchIndex(listOf(both, boat))

        val ranked = index.results("recipes").first()
        assertEquals("Recipes", ranked.tag)
        assertEquals(both.messages[0].id, ranked.match?.messageId)

        // Part of a word finds nothing by words, and the chat is then found as typed: its message first.
        val symbols = chat("Monday", "Is @home the right tag?", tags = listOf("@home"))
        val typed = ChatSearchIndex(listOf(symbols)).results("@ho").first()
        assertEquals("@home", typed.tag)
        assertEquals(symbols.messages[0].id, typed.match?.messageId)
    }

    @Test
    fun `a search told a tag finds only that tag's chats, in whatever case the tag is given, among all that were read`() {
        val tagged = chat("Sunday", "Leek soup.", tags = listOf("Recipes"))
        val plain = chat("Monday", "Leek pie.")
        val index = ChatSearchIndex(listOf(tagged, plain))

        assertEquals(2, index.results("leek").size)
        assertEquals(listOf(tagged.id), index.results("leek", ChatSearchScope.of(null, "RECIPES")).map { it.conversationId })
        assertEquals(listOf(tagged.id), index.results("ee", ChatSearchScope.of(null, "recipes")).map { it.conversationId })
        assertTrue(index.results("leek", ChatSearchScope.of(null, "other")).isEmpty())
        assertEquals(ChatSearchScope.of(null, "RECIPES"), ChatSearchScope.of(null, "recipes"))
    }

    private companion object {
        const val MOMENT = 1_800_000_000_000
    }
}
