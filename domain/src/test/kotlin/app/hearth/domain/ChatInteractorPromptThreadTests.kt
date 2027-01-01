package app.hearth.domain

import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Where a turn's prompt is built: long files are cut and matched there, so never on the thread the reply is collected on. */
class ChatInteractorPromptThreadTests {
    @Test
    fun `the prompt is built on the background it was given, not on the caller's thread`() = runTest {
        val long = AttachedDocument(name = "log.txt", text = "The garden log has nothing to say today.\n".repeat(2000) + "Slugs ate the lettuce.\n")
        val executor = Executors.newSingleThreadExecutor { work -> Thread(work, BACKGROUND) }
        val clockThreads = mutableListOf<String>()
        val requests = mutableListOf<ChatRequest>()
        val subject = ChatInteractor(
            chat = ChatDataProvider(
                fetchModels = { emptyList() },
                streamChat = { _, request ->
                    requests += request
                    flowOf(ChatDelta.Text("Slugs."))
                },
                complete = { _, _ -> "" },
            ),
            search = SearchDataProvider(fetchPage = { "" }, search = { _, _ -> emptyList() }),
            // The prompt is stamped with the time as it is built, so the clock tells where that was.
            now = {
                clockThreads += Thread.currentThread().name
                0
            },
            background = executor.asCoroutineDispatcher(),
            files = ProjectFilesProvider(texts = { listOf(long) }),
        )
        val caller = Thread.currentThread().name

        try {
            subject.run(
                ChatInteractor.Turn(
                    history = listOf(Message(role = MessageRole.USER, text = "What ate the lettuce?")),
                    model = ChatModel(ModelId("m")),
                    settings = ServerSettings(ollamaAddress = "chat.example"),
                    searchMode = SearchMode.OFF,
                    project = Project(name = "Garden", documents = listOf(ProjectDocument.describing(long))),
                ),
            ).toList()
        } finally {
            executor.shutdown()
        }

        assertNotEquals(BACKGROUND, caller)
        assertEquals(BACKGROUND, clockThreads.first())
        // The long file was cut and matched by its words, and the request still went out from the caller's side.
        assertTrue("Slugs ate the lettuce." in requests.single().messages.first().text)
    }

    private companion object {
        const val BACKGROUND = "prompt-background"
    }
}
