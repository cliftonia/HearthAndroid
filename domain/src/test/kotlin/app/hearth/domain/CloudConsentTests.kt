package app.hearth.domain

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Nothing goes to anyone but the user's own server until they have agreed to it. */
class CloudConsentTests {
    private val onServer = ChatModel(ModelId("gemma4:latest"))
    private val throughServer = ChatModel(ModelId("qwen3:cloud"), isCloud = true)
    private val gemini = ChatModel(ModelAddress.of(CloudProviderKind.GEMINI, "model-1").id)
    private val geminiItself = CloudRecipientKind.Provider(CloudProviderKind.GEMINI)
    private val customItself = CloudRecipientKind.Provider(CloudProviderKind.CUSTOM)

    private fun store(consent: CloudConsent): CloudProviderStore {
        var custom: CustomProvider? = null
        return CloudProviderStore(
            CloudProviderDataProvider(CloudKeyVault.inMemory(), { custom }, { custom = it }, { ChatTransport.unavailable }, consent),
        )
    }

    @Test
    fun `a model is read by its provider, by the server's cloud, or by nobody else`() {
        assertNull(CloudRecipientKind.of(onServer))
        assertEquals(CloudRecipientKind.ServerCloud, CloudRecipientKind.of(throughServer))
        assertEquals(geminiItself, CloudRecipientKind.of(gemini))
    }

    @Test
    fun `a request goes nowhere before its recipient is agreed to`() = runTest {
        val consent = CloudConsent.inMemory(setOf(CloudRecipientKind.Provider(CloudProviderKind.OPENAI)))
        val router = ChatRouter(
            server = ChatTransport.unavailable,
            cloud = { ChatTransport.unavailable },
            endpoint = { CloudEndpoint("https://provider.example") },
            isAllowed = consent::isGiven,
        )

        assertFailsWith<ChatError.ConsentNeeded> { router.route(gemini, SERVER) }
        assertFailsWith<ChatError.ConsentNeeded> { router.route(throughServer, SERVER) }
        assertEquals(SERVER, router.route(onServer, SERVER).endpoint.baseUrl)

        consent.give(geminiItself)
        consent.give(CloudRecipientKind.ServerCloud)
        assertEquals("https://provider.example", router.route(gemini, SERVER).endpoint.baseUrl)
        assertEquals(SERVER, router.route(throughServer, SERVER).endpoint.baseUrl)
    }

    @Test
    fun `removing a key, moving the custom provider and erasing everything each ask again`() = runTest {
        val consent = CloudConsent.inMemory()
        val store = store(consent)

        store.removeKey(CloudProviderKind.GEMINI)
        assertEquals(geminiItself, store.consentNeeded(gemini))
        store.allow(geminiItself)
        assertNull(store.consentNeeded(gemini))

        store.saveCustom("Mine", "https://one.example/v1")
        store.allow(customItself)
        store.saveCustom("Renamed", "https://one.example/v1")
        assertTrue(consent.isGiven(customItself))
        store.saveCustom("Renamed", "https://two.example/v1")
        assertFalse(consent.isGiven(customItself))

        store.reset()
        assertEquals(geminiItself, store.consentNeeded(gemini))
        assertEquals(CloudRecipientKind.ServerCloud, store.consentNeeded(throughServer))
    }

    private companion object {
        const val SERVER = "https://ollama.example"
    }
}
