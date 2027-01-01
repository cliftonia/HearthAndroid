package app.hearth.domain

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** Searching across the saved chats: which chats are found, in what order, and with which message. */
class ChatSearchTests {
    private val moment = 1_800_000_000_000

    /**
     * A chat with the given title and messages, the user's and the app's by turns, all last active at one moment
     * so that nothing but the words decides the order.
     */
    private fun chat(title: String, texts: List<String> = emptyList(), project: ProjectId? = null): Conversation {
        val messages = texts.mapIndexed { place, text -> Message(role = if (place % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT, text = text) }
        return Conversation(title = title, messages = messages, projectId = project, createdAt = moment, updatedAt = moment)
    }

    private fun said(title: String, text: String, updatedAt: Long, role: MessageRole = MessageRole.USER) =
        Conversation(title = title, messages = listOf(Message(role = role, text = text)), createdAt = moment, updatedAt = updatedAt)

    /** The titles of the chats a search finds, best first. */
    private fun titles(query: String, chats: List<Conversation>, project: ProjectId? = null): List<String> =
        ChatSearchIndex(chats).results(query, ChatSearchScope(project)).map { result -> chats.first { it.id == result.conversationId }.title }

    private fun List<ChatSearchResult>.ids() = map { it.conversationId }

    /** The parts of a line that stand out. */
    private fun emphasised(snippet: ChatSearchSnippet?): List<String> = checkNotNull(snippet).emphasis.map { snippet.text.substring(it) }

    // The order

    @Test
    fun `a chat with the word in its title comes before one with it in a message, and shows no line`() {
        val titled = chat("Garden plans", listOf("Where shall we begin?", "With the soil."))
        val said = chat("Saturday", listOf("Is it wet out?", "The garden is very wet, and the garden path is under water."))
        val index = ChatSearchIndex(listOf(said, titled, chat("Boat", listOf("Paint the hull."))))

        val found = index.results("garden")

        assertEquals(listOf(titled.id, said.id), found.ids())
        assertNull(found.first().match)
        assertEquals(said.messages[1].id, found.last().match?.messageId)
        assertEquals(MessageRole.ASSISTANT, found.last().match?.role)
    }

    @Test
    fun `a chat with more of the words comes before one that says a single word often`() {
        val chats = listOf(
            chat("One", listOf("Tomato, tomato, tomato: nothing but tomato.")),
            chat("Both", listOf("A tomato soup for a cold day.")),
            chat("Neither", listOf("Bread and butter.")),
        )

        assertEquals(listOf("Both", "One"), titles("tomato soup", chats))
    }

    @Test
    fun `a rare word counts for more than a common one`() {
        val chats = (1..6).map { chat("Day $it", listOf("The weather was fine.")) } + chat("Fruit", listOf("The quince was fine."))

        assertEquals("Fruit", titles("weather quince", chats).first())
    }

    @Test
    fun `the commonest words are not searched for unless nothing else was typed`() {
        val chats = listOf(chat("Notes", listOf("Where is the key?")), chat("Plot", listOf("Dig over the garden.")))

        assertEquals(listOf("Plot"), titles("the garden", chats))
        assertEquals(listOf("Notes", "Plot"), titles("the", chats).sorted())
    }

    @Test
    fun `a single letter typed after other words changes nothing, and by itself must be the whole word`() {
        val chats = listOf(chat("Notes", listOf("Where is the key?")), chat("Plot", listOf("Dig over the garden.")), chat("Sums", listOf("x is 4")))

        assertEquals(listOf("the"), ChatSearchWords.terms("the g", 8))
        assertEquals(listOf("Notes", "Plot"), titles("the g", chats).sorted())
        assertEquals(listOf("it"), ChatSearchWords.terms("it's", 8))
        assertEquals(listOf("garden"), ChatSearchWords.terms("garden s", 8))
        assertEquals(listOf("Sums"), titles("x", chats))
        assertEquals(listOf("Sums"), titles("x 4", chats))
    }

    @Test
    fun `a word is found while it is still being typed`() {
        assertEquals(listOf("Supper"), titles("tom", listOf(chat("Supper", listOf("Roast the tomatoes.")), chat("Boat", listOf("Paint the hull.")))))
    }

    @Test
    fun `no more than eight words are searched for`() {
        val chats = listOf(chat("Eighth", listOf("An iota of sense.")), chat("Ninth", listOf("The kappa in the river.")))

        assertEquals(listOf("Eighth"), titles("alpha beta gamma delta epsilon zeta eta iota kappa", chats))
        assertEquals(listOf("Ninth"), titles("alpha beta gamma delta epsilon zeta eta kappa", chats))
    }

    @Test
    fun `chats that tie are listed most lately active first, and then by identifier`() {
        val older = said("Older", "Prune the roses.", moment)
        val newer = said("Newer", "Prune the roses.", moment + 60_000)
        val first = said("First", "Prune the roses.", moment).copy(id = ConversationId("0A000000-0000-0000-0000-000000000000"))
        val second = said("Second", "Prune the roses.", moment).copy(id = ConversationId("0b000000-0000-0000-0000-000000000000"))

        assertEquals(listOf("Newer", "Older"), titles("roses", listOf(older, newer)))
        // Capitals or not, an identifier is compared as the iPhone app writes it.
        assertEquals(listOf("First", "Second"), titles("roses", listOf(second, first)))
        assertEquals(listOf("First", "Second"), titles("rose", listOf(second, first)))
        assertEquals(listOf("First", "Second"), titles("oses", listOf(second, first)))
    }

    // What is compared

    @Test
    fun `case and accents make no difference`() {
        val chats = listOf(chat("Breakfast", listOf("Un CAFÉ crème, s'il vous plaît.")), chat("Boat", listOf("Paint the hull.")))

        val found = ChatSearchIndex(chats).results("cafe CREME")

        assertEquals(listOf(chats[0].id), found.ids())
        assertEquals(listOf("CAFÉ", "crème"), emphasised(found.first().match?.snippet))
        assertEquals(listOf("Cafe society"), titles("Café", listOf(chat("Cafe society"))))
    }

    @Test
    fun `text is compared as the iPhone app compares it`() {
        val folded = mapOf(
            "Straße" to "strasse", "İstanbul" to "istanbul", "ΟΔΟΣ" to "οδοσ", "ὈΔΥΣΣΕΎΣ" to "οδυσσευσ", "e\u0301" to "e", "ẞ" to "ss",
            "Ａｂ１" to "ab1", "ﬁ" to "fi", "й" to "и", "ı" to "ı", "ᾳ" to "α", "≠" to "=",
            // A letter of another writing keeps what belongs to it: the marks that voice a kana, a hamza's seat.
            "が" to "が", "ク\u3099" to "グ", "أ" to "أ", "ｶﾀｶﾅ" to "カタカナ", "ｶﾞ" to "カﾞ", "か\u0301" to "か", "한" to "한", "東京" to "東京", "∄" to "∄",
        )

        folded.forEach { (text, expected) -> assertEquals(expected, ChatSearchWords.folded(text), text) }
    }

    @Test
    fun `writing other than Latin is searched too`() {
        val chats = listOf(
            chat("Письмо", listOf("Привет, мир! Как дела?")),
            chat("旅行", listOf("明日は東京へ行きます。")),
            chat("Αθήνα", listOf("Πάμε στην Ακρόπολη αύριο.")),
            chat("Boat", listOf("Paint the hull.")),
        )

        assertEquals(listOf("Письмо"), titles("привет", chats))
        assertEquals(listOf("Αθήνα"), titles("ακροπολη", chats))
        val tokyo = ChatSearchIndex(chats).results("東京")
        assertEquals(listOf(chats[1].id), tokyo.ids())
        assertEquals(listOf("東", "京"), emphasised(tokyo.first().match?.snippet))
    }

    @Test
    fun `a character that takes two UTF-16 units is one character, a word of its own where it is Chinese`() {
        // U+20BB7 is a Chinese character beyond the basic plane; U+1D4B3 a letter of mathematics there.
        assertEquals(listOf("\uD842\uDFB7", "野", "家"), ChatSearchWords.words("\uD842\uDFB7野家"))
        assertEquals(listOf("\uD835\uDCB3y"), ChatSearchWords.words("\uD835\uDCB3y"))
        assertEquals(listOf("\uD842\uDFB7野"), ChatSearchWords.unspacedRuns("a \uD842\uDFB7野 b 家"))
        assertTrue(ChatSearchWords.isWhole("\uD842\uDFB7"))
        assertEquals(listOf("Rice"), titles("\uD842\uDFB7野", listOf(chat("Rice", listOf("\uD842\uDFB7野家で。")), chat("Field", listOf("野の\uD842\uDFB7。")))))
    }

    // What is searched

    @Test
    fun `a search with no words in it finds nothing`() {
        val index = ChatSearchIndex(listOf(chat("Garden", listOf("Tomatoes."))))

        assertTrue(index.results("").isEmpty())
        assertTrue(index.results("  \n ").isEmpty())
        assertTrue(index.results("?!…").isEmpty())
    }

    @Test
    fun `only the thread on screen is searched, not versions set aside, other attempts, reasoning or files`() {
        val aside = MessageBranch(parentId = null, messages = listOf(Message(role = MessageRole.USER, text = "A zebra crossing.")))
        val reply = Message(
            role = MessageRole.ASSISTANT,
            text = "Here you are.",
            thinking = "They asked about a zebra.",
            documents = listOf(AttachedDocument(name = "zebra.txt", text = "zebra zebra")),
            otherVersions = listOf(ReplyVersion(text = "The zebra is striped.")),
        )
        val question = Message(role = MessageRole.USER, text = "Which animal?")
        val hidden = Conversation(title = "Animals", messages = listOf(question, reply), branches = listOf(aside))
        val shown = chat("Stripes", listOf("Tell me about the zebra."))

        assertEquals(listOf("Stripes"), titles("zebra", listOf(hidden, shown)))
    }

    @Test
    fun `only the beginning of a very long message is searched, and never half a character of it`() {
        val long = "lorem ipsum dolor ".repeat(2000) + "xylophone"
        val early = "A xylophone. " + "lorem ipsum dolor ".repeat(6000)
        assertTrue(long.length > ChatSearchIndex.MESSAGE_LIMIT)

        assertEquals(listOf("Early"), titles("xylophone", listOf(chat("Late", listOf(long)), chat("Early", listOf(early)))))
        val pairs = "\uD83C\uDF45".repeat(ChatSearchIndex.MESSAGE_LIMIT + 1)
        assertEquals(ChatSearchIndex.MESSAGE_LIMIT * 2, ChatSearchIndex.searched(pairs).length)
        assertEquals(pairs.take(30_000), ChatSearchIndex.searched(pairs.take(30_000)))
    }

    @Test
    fun `a search within a project finds only that project's chats`() {
        val garden = ProjectId.new()
        val chats = listOf(chat("Tomato beds", project = garden), chat("Tomato red paint", project = ProjectId.new()), chat("Tomato soup"))

        assertEquals(listOf("Tomato beds"), titles("tomato", chats, garden))
        assertEquals(3, titles("tomato", chats).size)
    }

    @Test
    fun `of two messages that match alike the earlier is the one shown`() {
        val twice = chat("Twice", listOf("Feed the cat.", "Done.", "Feed the cat."))
        val index = ChatSearchIndex(listOf(twice, chat("Boat", listOf("Paint the hull."))))

        val match = checkNotNull(index.results("cat").first().match)

        assertEquals(twice.messages[0].id, match.messageId)
        assertEquals(MessageRole.USER, match.role)
    }

    @Test
    fun `no more chats are given than asked for, and a hundred unless asked`() {
        val index = ChatSearchIndex((1..120).map { chat("Tide table $it", listOf("High water.")) })

        assertEquals(5, index.results("tide", limit = 5).size)
        assertEquals(ChatSearchIndex.RESULT_LIMIT, index.results("tide").size)
        assertEquals(ChatSearchIndex.RESULT_LIMIT, index.results("igh wat").size)
    }

    @Test
    fun `Chinese and Japanese typed together must be in the chat together`() {
        val trip = chat("旅行", listOf("明日は東京へ行きます。"))
        val temple = chat("京都", listOf("京都の東にある寺。"))
        val index = ChatSearchIndex(listOf(temple, trip))

        assertEquals(listOf(trip.id), index.results("東京").ids())
        assertEquals(listOf(temple.id), index.results("京都").ids())
        // One character by itself is still a word, and both chats hold this one.
        assertEquals(2, index.results("東").size)
        // Half-width kana are the same words as whole-width, and a voicing mark is no word of its own.
        assertEquals(listOf("カ", "タ", "カ", "ナ"), ChatSearchWords.words("ｶﾀｶﾅ"))
        assertTrue(ChatSearchWords.words("\u309B\u3099").isEmpty())
        // The half-width mark stays after its kana and is a word of its own.
        assertEquals(listOf("カ", "\uFF9E"), ChatSearchWords.words("ｶﾞ"))
    }

    @Test
    fun `where the best message lacks the characters typed together, the first that holds them is shown`() {
        val both = chat("Notes", listOf("東は京の反対、東と京、東。京。", "東京へ"))
        val index = ChatSearchIndex(listOf(both, chat("Boat", listOf("Paint the hull."))))

        val match = checkNotNull(index.results("東京").first().match)

        assertTrue("東京" in match.snippet.text)
    }

    @Test
    fun `message text beyond the room allowed is not read, the most lately active chats first, and titles always are`() {
        val filler = "lorem ipsum dolor ".repeat(10)
        val newer = said("Newer", filler + "quince", moment + 60_000)
        val older = said("Older orchard", "A quince tree.", moment)
        val small = ChatSearchIndex(listOf(older, newer), textBudget = 100)
        val whole = ChatSearchIndex(listOf(older, newer))

        assertEquals(listOf(newer.id), small.results("quince").ids())
        assertEquals(listOf(older.id), small.results("orchard").ids())
        assertEquals(setOf(newer.id, older.id), whole.results("quince").ids().toSet())
    }

    // What was typed as it stands

    @Test
    fun `when no word is found, chats that hold what was typed as it stands are given, most lately active first`() {
        val supper = said("Supper", "Roast the **tomatoes** 🍅 slowly.", moment)
        val code = said("C++ notes", "Use a vector.", moment + 60_000, MessageRole.ASSISTANT)
        val thai = said("Thai", "ขอสวัสดีครับ", moment + 120_000)
        val stew = said("Tomato stew", "With beans.", moment + 180_000)
        val index = ChatSearchIndex(listOf(supper, code, thai, stew))

        // Part of a word: the title that holds it has no line, the message that holds it has, with the part marked.
        val part = index.results(" MATO ")
        assertEquals(listOf(stew.id, supper.id), part.ids())
        assertNull(part.first().match)
        val found = checkNotNull(part.last().match)
        assertEquals(supper.messages[0].id, found.messageId)
        assertEquals("Roast the tomatoes 🍅 slowly.", found.snippet.text)
        assertEquals(listOf("mato"), emphasised(found.snippet))

        assertEquals(listOf(supper.id), index.results("🍅").ids())
        assertEquals(listOf("🍅"), emphasised(index.results("🍅").first().match?.snippet))
        assertEquals(listOf(code.id), index.results("++").ids())
        assertEquals(listOf(thai.id), index.results("สวัสดี").ids())
        assertTrue(index.results("zebra").isEmpty())
    }

    @Test
    fun `what was typed as it stands is found across line breaks and runs of spaces, and marked in the line shown`() {
        val garden = chat("Spring   garden\nplans", listOf("Now  plant\n\n   the\ttomatoes\u00A0out."))
        val index = ChatSearchIndex(listOf(garden, chat("Boat", listOf("Paint the hull."))))

        // Parts of words, which no word begins with, a single space apart or more.
        val found = index.results("lant \n the  t").single()
        assertEquals(garden.id, found.conversationId)
        assertEquals("Now plant the tomatoes out.", found.match?.snippet?.text)
        assertEquals(listOf("lant the t"), emphasised(found.match?.snippet))
        assertEquals(listOf("omatoes o"), emphasised(index.results("omatoes\no").single().match?.snippet))
        // A title is compared the same way, and shows no line.
        assertNull(index.results("pring\tg").single().match)
        // Letters that stand apart in the chat are not found written together.
        assertTrue(index.results("lantthe").isEmpty())
    }

    @Test(timeout = 5_000)
    fun `what was typed as it stands is looked for in the part of a message that is read, however long the message`() {
        val limit = ChatSearchIndex.MESSAGE_LIMIT
        val late = chat("Late", listOf("x".repeat(limit) + " quince"))
        val early = chat("Early", listOf("the quince tree " + "[x](".repeat(200_000)))
        val hostile = listOf("\n ", "![", "[](", "[", "_").map { chat("Hostile", listOf(it.repeat(200_000))) }
        val index = ChatSearchIndex(listOf(late, early) + hostile)

        val found = index.results("uinc").single()

        assertEquals(early.id, found.conversationId)
        assertEquals(listOf("uinc"), emphasised(found.match?.snippet))
        // The chats made to be slow are gone through, and shown, as quickly as any other.
        assertEquals(4, index.results("[").count { it.match != null })
        assertEquals(1, index.results("_").size)
    }

    @Test
    fun `reading the chats stops when it is told to`() {
        val chats = List(3) { chat("Chat $it", listOf("Plant the tomatoes.")) }
        var asked = 0

        val failure = runCatching { ChatSearchIndex(chats, isCancelled = { ++asked > 2 }) }.exceptionOrNull()

        assertTrue(failure is kotlin.coroutines.cancellation.CancellationException)
        assertEquals(3, asked)
    }

    @Test
    fun `what was typed as it stands is looked for only in the thread on screen, and in the project asked for`() {
        val garden = ProjectId.new()
        val aside = MessageBranch(parentId = null, messages = listOf(Message(role = MessageRole.USER, text = "Automatic.")))
        val hidden = Conversation(title = "Hidden", messages = listOf(Message(role = MessageRole.USER, text = "Hello.")), branches = listOf(aside))
        val chats = listOf(hidden, chat("Supper", listOf("Tomatoes."), project = garden), chat("Lunch", listOf("Tomatoes.")))
        val index = ChatSearchIndex(chats)

        assertEquals(listOf(chats[1].id), index.results("omat", ChatSearchScope(garden)).ids())
        assertEquals(2, index.results("omat").size)
    }

    @Test
    fun `going through the chats for what was typed as it stands stops when it is told to`() {
        val chats = (1..5).map { chat("Chat $it", listOf("Tomatoes.")) }
        var asked = 0

        val found = ChatSearchIndex(chats).results("omat") { asked++ >= 2 }

        assertEquals(2, found.size)
    }
}
