package app.hearth.domain

import app.hearth.data.ApiKey
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What keeps a cloud provider's key from being used where it was not saved for: at another address, or while the
 * keystore will not give it up.
 */
class CloudKeySafetyTests {
    /** Keys held in memory behind a lock a test can close, as a keystore that will not open is. */
    private class Fixture {
        val keys = mutableMapOf<CloudProviderKind, String>()
        var isLocked = false
        var custom: CustomProvider? = null
        val logged = mutableListOf<String>()

        private fun check() {
            if (isLocked) throw IOException("The keystore would not open $SECRET")
        }

        val provider = CloudProviderDataProvider(
            keys = CloudKeyVault(
                readText = { kind ->
                    check()
                    keys[kind]
                },
                writeText = { kind, key ->
                    check()
                    if (key == null) keys.remove(kind) else keys[kind] = key
                },
            ),
            loadCustom = { custom },
            saveCustom = { custom = it },
            transport = { ChatTransport.unavailable },
        )

        suspend fun store() = CloudProviderStore(provider, log = { logged += it }).also { it.load() }
    }

    @Test
    fun `a key found when the custom provider is first set up is not kept for its address`() = runTest {
        val fixture = Fixture()
        // Left behind with no address beside it, so nothing says where it was meant for.
        fixture.keys[CloudProviderKind.CUSTOM] = SECRET
        val subject = fixture.store()

        subject.saveCustom("Mine", "https://elsewhere.example/v1")

        assertNull(fixture.keys[CloudProviderKind.CUSTOM])
        assertNull(subject.status(CloudProviderKind.CUSTOM).keyHint)
        assertFalse(fixture.provider.endpoint(CloudProviderKind.CUSTOM).hasKey)
    }

    @Test
    fun `the custom provider is saved with its key or not at all`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()

        val refused = assertFailsWith<CloudProviderError> { subject.saveCustom("Mine", "https://example.com/v1", key = "two words") }
        assertEquals(CloudProviderError.Kind.INVALID_KEY, refused.kind)
        assertNull(subject.custom.value)
        assertNull(fixture.custom)

        subject.saveCustom("Mine", "https://example.com/v1", key = " $SECRET ")
        assertEquals("Mine", subject.custom.value?.name)
        assertEquals(SECRET, fixture.keys[CloudProviderKind.CUSTOM])
        assertEquals("wxyz", subject.status(CloudProviderKind.CUSTOM).keyHint)
    }

    @Test
    fun `a custom provider whose key cannot be kept is not saved either`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()
        fixture.isLocked = true

        assertFailsWith<IOException> { subject.saveCustom("Mine", "https://example.com/v1", key = SECRET) }

        assertNull(subject.custom.value)
        assertNull(fixture.custom)
        assertTrue(fixture.keys.isEmpty())
    }

    @Test
    fun `a key typed for an address that could not be kept does not stay beside the old address`() = runTest {
        val fixture = Fixture()
        var failsSaving = false
        val provider = CloudProviderDataProvider(
            fixture.provider.keys,
            loadCustom = { fixture.custom },
            saveCustom = { if (failsSaving) throw IOException("disk full") else fixture.custom = it },
            transport = { ChatTransport.unavailable },
        )
        val subject = CloudProviderStore(provider).also { it.load() }
        subject.saveCustom("Mine", "https://example.com/v1")
        failsSaving = true

        assertFailsWith<IOException> { subject.saveCustom("Mine", "https://elsewhere.example/v1", key = SECRET) }

        assertEquals("https://example.com/v1", subject.custom.value?.address)
        assertNull(fixture.keys[CloudProviderKind.CUSTOM])
        assertNull(subject.status(CloudProviderKind.CUSTOM).keyHint)
        assertFalse(provider.endpoint(CloudProviderKind.CUSTOM).hasKey)
    }

    @Test
    fun `when the address cannot be kept the key that stood beside the old one is put back`() = runTest {
        val other = "sk-made-up-for-tests-1111abcd"
        for (address in listOf("https://example.com/v2", "https://elsewhere.example/v1")) {
            val fixture = Fixture()
            var failsSaving = false
            val provider = CloudProviderDataProvider(
                fixture.provider.keys,
                loadCustom = { fixture.custom },
                saveCustom = { if (failsSaving) throw IOException("disk full") else fixture.custom = it },
                transport = { ChatTransport.unavailable },
            )
            val subject = CloudProviderStore(provider).also { it.load() }
            subject.saveCustom("Mine", "https://example.com/v1", key = SECRET)
            failsSaving = true

            assertFailsWith<IOException> { subject.saveCustom("Renamed", address, key = other) }
            assertFailsWith<IOException> { subject.saveCustom("Renamed", address) }

            assertEquals(CustomProvider("Mine", "https://example.com/v1"), subject.custom.value)
            assertEquals(SECRET, fixture.keys[CloudProviderKind.CUSTOM], address)
            assertEquals("wxyz", subject.status(CloudProviderKind.CUSTOM).keyHint)
        }
    }

    @Test
    fun `a key saved while the keys are being read again is the one that stands`() = runTest {
        val fixture = Fixture()
        val gate = CompletableDeferred<Unit>()
        var holds = false
        val provider = CloudProviderDataProvider(
            keys = CloudKeyVault(
                readText = { kind ->
                    val read = fixture.keys[kind]
                    if (holds && kind == CloudProviderKind.OPENAI) gate.await()
                    read
                },
                writeText = { kind, key -> if (key == null) fixture.keys.remove(kind) else fixture.keys[kind] = key },
            ),
            loadCustom = { null },
            saveCustom = {},
            transport = { ChatTransport.unavailable },
        )
        val subject = CloudProviderStore(provider).also { it.load() }
        holds = true
        val reading = launch { subject.rereadKeys() }
        runCurrent()

        subject.saveKey(SECRET, CloudProviderKind.OPENAI)
        gate.complete(Unit)
        reading.join()

        assertEquals("wxyz", subject.status(CloudProviderKind.OPENAI).keyHint)
    }

    @Test
    fun `a key the keystore will not give up is an error, not no key, and is read once it can be`() = runTest {
        val fixture = Fixture()
        fixture.keys[CloudProviderKind.ANTHROPIC] = SECRET
        fixture.keys[CloudProviderKind.CUSTOM] = SECRET
        fixture.custom = CustomProvider("Mine", "https://example.com/v1")
        fixture.isLocked = true

        val subject = fixture.store()

        assertEquals(ChatError.Cloud(CloudFailureKind.KEY_UNREADABLE), subject.status(CloudProviderKind.ANTHROPIC).failure)
        assertNull(subject.status(CloudProviderKind.ANTHROPIC).keyHint)
        // The custom provider is never asked without the key that is saved for it.
        val custom = assertFailsWith<ChatError.Cloud> { fixture.provider.endpoint(CloudProviderKind.CUSTOM) }
        val fixed = assertFailsWith<ChatError.Cloud> { fixture.provider.endpoint(CloudProviderKind.ANTHROPIC) }
        assertEquals(listOf(CloudFailureKind.KEY_UNREADABLE, CloudFailureKind.KEY_UNREADABLE), listOf(custom.kind, fixed.kind))
        // What the keystore said is not written down, and neither is the key.
        assertEquals(CloudProviderKind.entries.map { "Reading a cloud provider's key failed: ${it.raw}" }, fixture.logged)

        fixture.isLocked = false
        assertTrue(subject.rereadKeys())

        assertEquals("wxyz", subject.status(CloudProviderKind.ANTHROPIC).keyHint)
        assertNull(subject.status(CloudProviderKind.ANTHROPIC).failure)
        assertEquals(SECRET, fixture.provider.endpoint(CloudProviderKind.CUSTOM).key?.revealed)
        assertFalse(subject.rereadKeys())
    }

    @Test
    fun `erasing with a keystore that will not open forgets what it can, fails, and does not say the keys are gone`() = runTest {
        val fixture = Fixture()
        val subject = fixture.store()
        subject.saveCustom("Mine", "https://example.com/v1", key = SECRET)
        subject.saveKey(SECRET, CloudProviderKind.OPENAI)
        fixture.isLocked = true

        assertFailsWith<IOException> { subject.reset() }

        assertNull(subject.custom.value)
        assertNull(fixture.custom)
        assertEquals(ChatError.Cloud(CloudFailureKind.KEY_UNREADABLE), subject.status(CloudProviderKind.OPENAI).failure)
        fixture.isLocked = false
        subject.reset()
        assertTrue(fixture.keys.isEmpty())
        assertTrue(CloudProviderKind.entries.none(subject::isSetUp))
    }

    @Test
    fun `nothing is asked of a provider whose key cannot be read`() = runTest {
        val fixture = Fixture()
        fixture.keys[CloudProviderKind.OPENAI] = SECRET
        val asked = mutableListOf<CloudEndpoint>()
        val transport = ChatTransport(fetchModels = { asked += it; emptyList() }, streamChat = { _, _ -> error("never asked") }, complete = { _, _ -> "" })
        val provider = CloudProviderDataProvider(fixture.provider.keys, loadCustom = { null }, saveCustom = {}, transport = { transport })
        val subject = CloudProviderStore(provider).also { it.load() }
        fixture.isLocked = true

        subject.refresh()

        assertTrue(asked.isEmpty())
        assertEquals(ChatError.Cloud(CloudFailureKind.KEY_UNREADABLE), subject.status(CloudProviderKind.OPENAI).failure)
    }

    @Test
    fun `a saved key that is no key at all counts as none`() = runTest {
        val fixture = Fixture()
        fixture.keys[CloudProviderKind.OPENAI] = "two words"

        val subject = fixture.store()

        assertFalse(subject.isSetUp(CloudProviderKind.OPENAI))
        assertEquals(CloudFailureKind.NOT_SET_UP, assertFailsWith<ChatError.Cloud> { fixture.provider.endpoint(CloudProviderKind.OPENAI) }.kind)
        assertNull(ApiKey.of("two words"))
    }

    private companion object {
        /** A made-up key, long enough to stand for a real one. */
        const val SECRET = "sk-made-up-for-tests-0000wxyz"
    }
}
