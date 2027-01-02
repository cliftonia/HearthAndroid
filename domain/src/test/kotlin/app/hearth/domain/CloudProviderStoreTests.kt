package app.hearth.domain

import app.hearth.data.ApiKey
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * How the cloud providers' keys are kept and forgotten, how their models are listed, and how the list of models to
 * chat with takes them in.
 */
class CloudProviderStoreTests {
    /** A store over keys held in memory, and a provider that lists what the test says. */
    private class Fixture(custom: CustomProvider? = null) {
        /** What the provider answers when asked for its models: their names, or a failure. */
        var answer: Result<List<String>> = Result.success(listOf("model-1", "model-2"))
        val endpoints = mutableListOf<CloudEndpoint>()

        /** Set by a test that holds the provider back; the asking waits on it after it has read its answer. */
        var gate: CompletableDeferred<Unit>? = null
        val logged = mutableListOf<String>()
        var kept = custom
        val keys = CloudKeyVault.inMemory()
        val provider = CloudProviderDataProvider(
            keys = keys,
            loadCustom = { kept },
            saveCustom = { kept = it },
            transport = { kind ->
                ChatTransport(
                    fetchModels = { endpoint ->
                        endpoints += endpoint
                        val models = answer.getOrThrow().map { ChatModel(ModelAddress.of(kind, it).id) }
                        gate?.await()
                        models
                    },
                    streamChat = { _, _ -> emptyFlow() },
                    complete = { _, _ -> "" },
                )
            },
        )

        suspend fun store() = CloudProviderStore(provider, log = { logged += it }).also { it.load() }
    }

    private fun key(text: String) = checkNotNull(ApiKey.of(text))

    private fun kinds(code: CloudProviderError.Kind, block: suspend () -> Unit) = runTest {
        assertEquals(code, assertFailsWith<CloudProviderError> { block() }.kind)
    }

    // The keys

    @Test
    fun `keys held in memory are kept one to a provider, replaced and forgotten`() = runTest {
        val subject = CloudKeyVault.inMemory()

        subject.write(CloudProviderKind.OPENAI, key(SECRET))
        subject.write(CloudProviderKind.ANTHROPIC, key(OTHER))
        subject.write(CloudProviderKind.OPENAI, key(OTHER + "2"))

        assertEquals(OTHER + "2", subject.read(CloudProviderKind.OPENAI)?.revealed)
        assertEquals(OTHER, subject.read(CloudProviderKind.ANTHROPIC)?.revealed)
        assertNull(subject.read(CloudProviderKind.GEMINI))
        subject.remove(CloudProviderKind.OPENAI)
        subject.remove(CloudProviderKind.GEMINI)
        assertNull(subject.read(CloudProviderKind.OPENAI))
        subject.removeAll()
        assertTrue(CloudProviderKind.entries.all { subject.read(it) == null })
    }

    @Test
    fun `saving a key keeps it in the vault alone, and the store shows only its last characters`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()
        assertFalse(subject.isSetUp(CloudProviderKind.OPENAI))
        assertNull(subject.status(CloudProviderKind.OPENAI).keyHint)

        subject.saveKey("  $SECRET\n", CloudProviderKind.OPENAI)

        assertEquals(SECRET, fixture.keys.read(CloudProviderKind.OPENAI)?.revealed)
        assertEquals("wxyz", subject.status(CloudProviderKind.OPENAI).keyHint)
        assertTrue(subject.isSetUp(CloudProviderKind.OPENAI))
        assertFalse(subject.isSetUp(CloudProviderKind.ANTHROPIC))
        assertFalse(SECRET in subject.statuses.value.toString() + fixture.keys.toString() + fixture.provider.toString() + fixture.logged)
    }

    @Test
    fun `a key that is empty or has a space in it is refused, and the saved one stays`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()
        subject.saveKey(SECRET, CloudProviderKind.OPENAI)

        val empty = assertFailsWith<CloudProviderError> { subject.saveKey("   ", CloudProviderKind.OPENAI) }
        val spaced = assertFailsWith<CloudProviderError> { subject.saveKey("two words", CloudProviderKind.OPENAI) }

        assertEquals(listOf(CloudProviderError.Kind.INVALID_KEY, CloudProviderError.Kind.INVALID_KEY), listOf(empty.kind, spaced.kind))
        assertFalse("two words" in spaced.toString())
        assertEquals(SECRET, fixture.keys.read(CloudProviderKind.OPENAI)?.revealed)
    }

    @Test
    fun `a store made later finds the keys already saved`() = runTest {
        val fixture = Fixture(CustomProvider("Mine", "https://example.com/v1"))
        fixture.keys.write(CloudProviderKind.GEMINI, key(SECRET))

        val subject = fixture.store()

        assertEquals("wxyz", subject.status(CloudProviderKind.GEMINI).keyHint)
        assertTrue(subject.isSetUp(CloudProviderKind.CUSTOM))
        assertNull(subject.status(CloudProviderKind.CUSTOM).keyHint)
        assertEquals("Mine", subject.custom.value?.name)
    }

    // The models

    @Test
    fun `the models are asked for with the saved key, and kept`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()
        subject.saveKey(SECRET, CloudProviderKind.OPENROUTER)

        subject.refresh()

        assertEquals(listOf(CloudProviderKind.OPENROUTER.fixedUrl), fixture.endpoints.map { it.baseUrl })
        assertEquals(SECRET, fixture.endpoints.first().key?.revealed)
        assertEquals(listOf("openrouter::model-1", "openrouter::model-2"), subject.models.map { it.id.raw })
        assertTrue(subject.status(CloudProviderKind.OPENROUTER).hasAnswered)
        assertNull(subject.status(CloudProviderKind.OPENROUTER).failure)
        assertFalse(subject.status(CloudProviderKind.OPENROUTER).isLoading)
    }

    @Test
    fun `a failure is kept for its provider, beside the models it listed before, and the others still list theirs`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()
        subject.saveKey(SECRET, CloudProviderKind.OPENAI)
        subject.refresh()
        subject.saveKey(OTHER, CloudProviderKind.ANTHROPIC)
        subject.refresh(CloudProviderKind.ANTHROPIC)

        fixture.answer = Result.failure(ChatError.Cloud(CloudFailureKind.KEY_REJECTED))
        subject.refresh(CloudProviderKind.OPENAI)

        assertEquals(ChatError.Cloud(CloudFailureKind.KEY_REJECTED), subject.status(CloudProviderKind.OPENAI).failure)
        assertEquals(2, subject.status(CloudProviderKind.OPENAI).models.size)
        assertNull(subject.status(CloudProviderKind.ANTHROPIC).failure)
        assertEquals(4, subject.models.size)
        assertEquals(listOf("Asking a cloud provider for its models failed: openai"), fixture.logged)
    }

    @Test
    fun `a failure of no known kind is the provider not reached, and what it said is not written down`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()
        subject.saveKey(SECRET, CloudProviderKind.OPENAI)

        fixture.answer = Result.failure(IllegalStateException("Bad key $SECRET"))
        subject.refresh()

        assertEquals(ChatError.Cloud(CloudFailureKind.UNREACHABLE), subject.status(CloudProviderKind.OPENAI).failure)
        assertFalse(SECRET in fixture.logged.joinToString() + subject.statuses.value)
    }

    @Test
    fun `only providers that have not answered are asked when the chat asks`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()
        subject.saveKey(SECRET, CloudProviderKind.OPENAI)
        subject.refresh(onlyMissing = true)
        subject.saveKey(OTHER, CloudProviderKind.GEMINI)

        subject.refresh(onlyMissing = true)
        assertEquals(listOf(CloudProviderKind.OPENAI.fixedUrl, CloudProviderKind.GEMINI.fixedUrl), fixture.endpoints.map { it.baseUrl })

        subject.refresh()
        assertEquals(4, fixture.endpoints.size)
    }

    @Test
    fun `removing a key forgets it, the models with it, and an answer still on its way`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()
        subject.saveKey(SECRET, CloudProviderKind.OPENAI)
        subject.refresh()
        val gate = CompletableDeferred<Unit>()
        fixture.gate = gate
        val asking = launch { subject.refresh(CloudProviderKind.OPENAI) }
        runCurrent()
        assertTrue(subject.status(CloudProviderKind.OPENAI).isLoading)

        subject.removeKey(CloudProviderKind.OPENAI)
        gate.complete(Unit)
        asking.join()

        assertNull(fixture.keys.read(CloudProviderKind.OPENAI))
        assertEquals(CloudProviderStatus(), subject.status(CloudProviderKind.OPENAI))
        assertTrue(subject.models.isEmpty())
        assertFalse(subject.isSetUp(CloudProviderKind.OPENAI))
    }

    // The custom provider

    @Test
    fun `the custom provider needs a name`() = kinds(CloudProviderError.Kind.MISSING_NAME) { Fixture().store().saveCustom("  ", "https://example.com/v1") }

    @Test
    fun `the custom provider needs an address`() = kinds(CloudProviderError.Kind.INVALID_ADDRESS) { Fixture().store().saveCustom("Mine", "  ") }

    @Test
    fun `the custom provider needs an address a key may be sent to`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()

        val refused = listOf("http://api.example.com/v1", "http://8.8.8.8/v1", "ftp://localhost/v1", "https://user:secret@example.com/v1").map { address ->
            assertFailsWith<CloudProviderError> { subject.saveCustom("Mine", address) }.kind
        }
        assertEquals(refused.map { CloudProviderError.Kind.ADDRESS_REFUSED }, refused)
        assertNull(subject.custom.value)
        assertNull(fixture.kept)

        subject.saveCustom(" Mine ", " http://192.168.1.20:1234/v1 ")

        assertEquals(CustomProvider("Mine", "http://192.168.1.20:1234/v1"), subject.custom.value)
        assertEquals(subject.custom.value, fixture.kept)
        assertTrue(subject.isSetUp(CloudProviderKind.CUSTOM))
        assertTrue(CloudProviderStore.isPlain("http://192.168.1.20:1234/v1"))
        assertFalse(CloudProviderStore.isPlain("https://example.com/v1") || CloudProviderStore.isPlain("example.com/v1"))
        assertFalse(CloudProviderStore.isPlain("http://api.example.com/v1") || CloudProviderStore.isPlain(""))
    }

    @Test
    fun `a key saved for one address is never kept for another`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()
        subject.saveCustom("Mine", "https://example.com/v1")
        subject.saveKey(SECRET, CloudProviderKind.CUSTOM)

        subject.saveCustom("Renamed", "https://example.com/v2")
        assertEquals(SECRET, fixture.keys.read(CloudProviderKind.CUSTOM)?.revealed)
        assertEquals("wxyz", subject.status(CloudProviderKind.CUSTOM).keyHint)

        subject.saveCustom("Renamed", "https://elsewhere.example/v1")
        assertNull(fixture.keys.read(CloudProviderKind.CUSTOM))
        assertNull(subject.status(CloudProviderKind.CUSTOM).keyHint)
    }

    @Test
    fun `a key is dropped when the scheme or the port changes, though the host stays`() = runTest {
        for (moved in listOf("http://my-server.local/v1", "https://my-server.local:8443/v1")) {
            val fixture = Fixture()
            val subject = fixture.store()
            subject.saveCustom("Mine", "https://my-server.local/v1", key = SECRET)

            subject.saveCustom("Mine", moved)

            assertNull(fixture.keys.read(CloudProviderKind.CUSTOM), moved)
            assertNull(subject.status(CloudProviderKind.CUSTOM).keyHint, moved)
        }
    }

    @Test
    fun `removing the custom provider forgets its name, its address and its key`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()
        subject.saveCustom("Mine", "https://example.com/v1")
        subject.saveKey(SECRET, CloudProviderKind.CUSTOM)

        subject.removeCustom()

        assertNull(subject.custom.value)
        assertNull(fixture.kept)
        assertNull(fixture.keys.read(CloudProviderKind.CUSTOM))
        assertFalse(subject.isSetUp(CloudProviderKind.CUSTOM))
    }

    // Erasing, and the list of models

    @Test
    fun `erasing everything forgets every key and the custom provider`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()
        subject.saveCustom("Mine", "https://example.com/v1")
        CloudProviderKind.entries.forEach { subject.saveKey(SECRET + it.raw, it) }
        subject.refresh()
        assertTrue(subject.models.isNotEmpty())

        subject.reset()

        assertTrue(CloudProviderKind.entries.all { fixture.keys.read(it) == null })
        assertNull(fixture.kept)
        assertNull(subject.custom.value)
        assertTrue(subject.models.isEmpty())
        assertTrue(CloudProviderKind.entries.none(subject::isSetUp))
        assertTrue(CloudProviderKind.entries.all { subject.status(it) == CloudProviderStatus() })
    }

    @Test
    fun `erasing everything through the eraser forgets the cloud providers with the rest`() = runTest {
        val fixture = Fixture()
        val cloud = fixture.store()
        cloud.saveCustom("Mine", "https://example.com/v1", key = SECRET)
        cloud.saveKey(OTHER, CloudProviderKind.ANTHROPIC)
        val directory = Files.createTempDirectory("erase-cloud").toFile()
        val stores = EraseInteractor.Stores(
            ConversationStore(ConversationDataProvider.live(directory)),
            ProjectStore(ProjectDataProvider.live(directory)),
            MemoryStore(ListDataProvider.memories(directory)),
            ProfileStore(ProfilePhotoProvider.live(directory)),
            SettingsStore(ServerSettings(), SettingsDataProvider.live(directory)),
            TaskStore(TaskDataProvider.live(directory)),
            promptStore(ListDataProvider.prompts(directory)),
            personaStore(ListDataProvider.personas(directory)),
        )

        EraseInteractor(stores, cloudProviders = cloud).eraseAll()

        assertTrue(CloudProviderKind.entries.all { fixture.keys.read(it) == null })
        assertNull(fixture.kept)
        assertTrue(CloudProviderKind.entries.none(cloud::isSetUp))
        directory.deleteRecursively()
    }

    @Test
    fun `the cloud providers' models are listed after the server's, and without a server they are the list`() = runTest {
        val fixture = Fixture()
        val cloud = fixture.store()
        cloud.saveKey(SECRET, CloudProviderKind.ANTHROPIC)
        val subject = ModelStore(cloud) { listOf(ChatModel(ModelId("gemma4:latest"))) }

        subject.refresh(ServerSettings(ollamaAddress = "https://ollama.example"))
        assertEquals(listOf("gemma4:latest", "anthropic::model-1", "anthropic::model-2"), subject.models.value.map { it.id.raw })
        assertEquals(1, subject.serverModels.value.size)
        assertEquals(ServerReachability.REACHABLE, subject.reachability.value)
        assertEquals("anthropic::model-2", subject.model(ModelId("anthropic::model-2"))?.id?.raw)

        assertFailsWith<ChatError.ServerNotConfigured> { subject.refresh(ServerSettings(ollamaAddress = "")) }
        assertEquals(listOf("anthropic::model-1", "anthropic::model-2"), subject.models.value.map { it.id.raw })
        assertEquals(1, fixture.endpoints.size)

        cloud.removeKey(CloudProviderKind.ANTHROPIC)
        assertTrue(subject.models.value.isEmpty())
        assertNull(subject.model(ModelId("anthropic::model-2")))
    }

    @Test
    fun `a server that cannot be reached still leaves the cloud providers asked, and its failure is passed on`() = runTest {
        val fixture = Fixture()
        val cloud = fixture.store()
        cloud.saveKey(SECRET, CloudProviderKind.OPENAI)
        val subject = ModelStore(cloud) { throw java.io.IOException("down") }

        assertFailsWith<ChatError.Unreachable> { subject.refresh(ServerSettings(ollamaAddress = "https://ollama.example")) }

        assertEquals(listOf("openai::model-1", "openai::model-2"), subject.models.value.map { it.id.raw })
        assertTrue(subject.serverModels.value.isEmpty())
        assertEquals(ServerReachability.UNREACHABLE, subject.reachability.value)
    }

    @Test
    fun `the custom provider's name and address are kept in a file, and no key is ever written beside them`() = runTest {
        val directory = Files.createTempDirectory("cloud-provider").toFile()
        val sealed = mutableMapOf<String, String>()
        val write: (String, String?) -> Unit = { name, key -> if (key == null) sealed.remove(name) else sealed[name] = key }
        fun provider() = CloudProviderDataProvider.live(directory, CloudConsent.inMemory(), readKey = { sealed[it] }, writeKey = write)
        val subject = CloudProviderStore(provider()).also { it.load() }

        subject.saveCustom("Mine", "http://192.168.1.20:1234/v1", key = SECRET)
        subject.saveKey(OTHER, CloudProviderKind.OPENAI)

        val written = directory.walkTopDown().filter { it.isFile }.joinToString("\n") { it.readText() }
        assertTrue("192.168.1.20" in written && "Mine" in written)
        assertFalse(SECRET in written || OTHER in written || "wxyz" in written)
        assertEquals(mapOf("custom" to SECRET, "openai" to OTHER), sealed.toMap())
        val later = CloudProviderStore(provider()).also { it.load() }
        assertEquals(CustomProvider("Mine", "http://192.168.1.20:1234/v1"), later.custom.value)
        assertEquals("wxyz", later.status(CloudProviderKind.CUSTOM).keyHint)

        later.reset()
        assertTrue(sealed.isEmpty())
        assertTrue(directory.walkTopDown().none { it.isFile })
        directory.deleteRecursively()
    }

    private companion object {
        /** Made-up keys, long enough to stand for real ones. */
        const val SECRET = "sk-made-up-for-tests-0000wxyz"
        const val OTHER = "sk-made-up-for-tests-1111abcd"
    }
}
