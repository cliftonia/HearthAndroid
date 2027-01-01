package app.hearth.domain

import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Reading the saved chats, projects and memories as the app starts, each store on its own. */
class SavedDataLoaderTests {
    private val chat = Conversation(title = "Tides", messages = listOf(Message(role = MessageRole.USER, text = "When?")))
    private val project = Project(name = "Garden")
    private val memory = Memory(MemoryId("m1"), "Likes tea", isFromUser = true, createdAt = 1, updatedAt = 1)

    private class Fixture(readChats: () -> List<Conversation>, readProjects: () -> List<Project>, readMemories: () -> List<Memory>) {
        val conversations = ConversationStore(ConversationDataProvider(loadAll = { readChats() }, save = {}, delete = {}))
        val projects = ProjectStore(ProjectDataProvider(loadAll = { readProjects() }, save = {}, delete = {}))
        val memories = MemoryStore(MemoryDataProvider(load = { readMemories() }, save = {}))
        val logged = mutableListOf<String>()
        val tasks = TaskStore(TaskDataProvider(loadAll = { emptyList() }, save = {}, delete = {}))
        val read = mutableListOf<String>()
        val prompts = promptStore(PromptDataProvider(load = { emptyList<SavedPrompt>().also { read += "prompts" } }, save = {}))
        val subject = SavedDataLoader(conversations, projects, memories, tasks, local = mapOf("saved prompts" to { prompts.load() }), log = { logged += it })
    }

    @Test
    fun `the small lists are read before the chats, which can be many`() = runTest {
        val fixture = Fixture({ listOf(chat) }, { listOf(project) }, { listOf(memory) })
        val readAtChats = mutableListOf<String>()
        val subject = SavedDataLoader(
            ConversationStore(ConversationDataProvider(loadAll = { emptyList<Conversation>().also { readAtChats += fixture.read } }, save = {}, delete = {})),
            fixture.projects,
            MemoryStore(MemoryDataProvider(load = { emptyList<Memory>().also { fixture.read += "memories" } }, save = {})),
            fixture.tasks,
            local = mapOf("saved prompts" to { fixture.prompts.load() }),
        )

        assertTrue(subject.load())

        assertEquals(listOf("prompts", "memories"), readAtChats)
    }

    @Test
    fun `every store is read, and the loader says so`() = runTest {
        val fixture = Fixture({ listOf(chat) }, { listOf(project) }, { listOf(memory) })

        assertTrue(fixture.subject.load())

        assertEquals(listOf(chat.id), fixture.conversations.conversations.value.map { it.id })
        assertEquals(listOf(project.id), fixture.projects.projects.value.map { it.id })
        assertEquals(listOf("Likes tea"), fixture.memories.memories.value.map { it.text })
        assertTrue(fixture.logged.isEmpty())
    }

    @Test
    fun `a store that cannot be read does not keep the others empty, and the loader says not everything was read`() = runTest {
        val fixture = Fixture({ throw IOException("unreadable") }, { listOf(project) }, { listOf(memory) })

        assertFalse(fixture.subject.load())

        assertTrue(fixture.conversations.conversations.value.isEmpty())
        assertEquals(listOf(project.id), fixture.projects.projects.value.map { it.id })
        assertEquals(listOf("Likes tea"), fixture.memories.memories.value.map { it.text })
        assertEquals(listOf("Loading the saved chats failed: IOException"), fixture.logged)
    }

    @Test
    fun `the last store failing is reported as well as the first`() = runTest {
        val fixture = Fixture({ listOf(chat) }, { listOf(project) }, { throw IOException("unreadable") })

        assertFalse(fixture.subject.load())

        assertEquals(listOf(chat.id), fixture.conversations.conversations.value.map { it.id })
        assertEquals(listOf("Loading the saved memories failed: IOException"), fixture.logged)
    }
}
