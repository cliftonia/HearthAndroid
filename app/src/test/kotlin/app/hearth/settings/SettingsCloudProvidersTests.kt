package app.hearth.settings

import app.hearth.domain.ChatError
import app.hearth.domain.ChatModel
import app.hearth.domain.CloudFailureKind
import app.hearth.domain.CloudProviderError
import app.hearth.domain.CloudProviderKind
import app.hearth.domain.CustomProvider
import app.hearth.domain.ModelId
import app.hearth.shared.CloudProvidersFixture
import app.hearth.shared.CloudProvidersFixture.Companion.OTHER
import app.hearth.shared.CloudProvidersFixture.Companion.SECRET
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The cloud providers' pages in the settings: saving, replacing and removing a key, testing it, and the custom
 * provider's name and address.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsCloudProvidersTests {
    /** The settings over cloud providers whose keys are held in memory and whose answers the test sets. */
    private class Opened(val cloud: CloudProvidersFixture, val fixture: SettingsEraseTests.Fixture) {
        val subject get() = fixture.subject
        val form get() = fixture.subject.cloudProviderForm

        fun row(kind: CloudProviderKind): CloudProviderRowStatus =
            cloudProviderRowStatus(cloud.store.status(kind), cloud.store.isSetUp(kind), isCustom = kind == CloudProviderKind.CUSTOM)
    }

    private fun TestScope.opened(): Opened {
        val cloud = CloudProvidersFixture()
        return Opened(cloud, SettingsEraseTests.Fixture(this, cloud.store))
    }

    /** Types a key on a provider's page and saves it. */
    private fun TestScope.save(settings: Opened, key: String) {
        settings.subject.cloudProviderKeyDraftAction(key)
        settings.subject.saveCloudProviderAction()
        advanceUntilIdle()
    }

    @Test
    fun `testing the chat server counts the models it lists itself, not the cloud providers'`() = runTest {
        val settings = opened()
        settings.cloud.store.saveKey(SECRET, CloudProviderKind.OPENAI)
        settings.fixture.models = listOf(ChatModel(ModelId("llama3:latest")))
        settings.subject.updateAction { it.copy(ollamaAddress = "https://chat.example") }

        settings.subject.testConnectionAction()
        advanceUntilIdle()

        assertEquals(3, settings.fixture.modelStore.models.value.size)
        assertEquals(ConnectionTest.Succeeded(1), settings.subject.connectionTest.value)
    }

    @Test
    fun `saving a key keeps it, empties the field, lists the provider's models and shows only the key's last characters`() = runTest {
        val settings = opened()
        settings.subject.cloudProvidersAction()
        settings.subject.cloudProviderAction(CloudProviderKind.OPENAI)
        assertEquals(SettingsPageKind.CLOUD_PROVIDER, settings.subject.page.value)
        assertEquals(CloudProviderRowStatus.NoKey, settings.row(CloudProviderKind.OPENAI))

        save(settings, " $SECRET ")

        assertEquals(mapOf(CloudProviderKind.OPENAI to SECRET), settings.cloud.keys.toMap())
        assertEquals("", settings.form.keyDraft.value)
        assertEquals(CloudProviderRowStatus.KeySaved("wxyz"), settings.row(CloudProviderKind.OPENAI))
        assertEquals(CloudProviderCheck.Works(modelCount = 2), settings.form.check.value)
        assertEquals(2, settings.cloud.store.models.size)
        assertEquals(listOf("openai::model-1", "openai::model-2"), settings.subject.models.value.map { it.id.raw })
        // Nothing the page holds says anything of the key but its last characters.
        val shown = listOf(settings.form.check.value, settings.form.keyDraft.value, settings.cloud.store.statuses.value, settings.row(CloudProviderKind.OPENAI))
        assertFalse(SECRET in shown.joinToString())
    }

    @Test
    fun `replacing a key keeps the new one in place of the old, and Cancel puts the field away empty`() = runTest {
        val settings = opened()
        settings.subject.cloudProviderAction(CloudProviderKind.OPENAI)
        save(settings, SECRET)

        settings.subject.replaceCloudProviderKeyAction()
        settings.subject.cloudProviderKeyDraftAction("half-typed")
        settings.subject.replaceCloudProviderKeyAction(isReplacing = false)
        assertEquals("", settings.form.keyDraft.value)
        assertEquals(SECRET, settings.cloud.keys[CloudProviderKind.OPENAI])

        settings.subject.replaceCloudProviderKeyAction()
        save(settings, OTHER)

        assertEquals(OTHER, settings.cloud.keys[CloudProviderKind.OPENAI])
        assertEquals(CloudProviderRowStatus.KeySaved("abcd"), settings.row(CloudProviderKind.OPENAI))
        assertFalse(settings.form.isReplacing.value)
        assertEquals("", settings.form.keyDraft.value)
    }

    @Test
    fun `removing a key forgets it and the provider's models`() = runTest {
        val settings = opened()
        settings.subject.cloudProviderAction(CloudProviderKind.OPENAI)
        save(settings, SECRET)

        settings.subject.removeCloudProviderKeyAction()
        advanceUntilIdle()

        assertTrue(settings.cloud.keys.isEmpty())
        assertEquals(CloudProviderRowStatus.NoKey, settings.row(CloudProviderKind.OPENAI))
        assertTrue(settings.cloud.store.models.isEmpty() && settings.subject.models.value.isEmpty())
        assertEquals(CloudProviderCheck.Idle, settings.form.check.value)
    }

    @Test
    fun `a key with a space in it is not saved, and the page says why`() = runTest {
        val settings = opened()
        settings.subject.cloudProviderAction(CloudProviderKind.OPENAI)

        save(settings, "two words")

        assertTrue(settings.cloud.keys.isEmpty())
        assertEquals(CloudProviderCheck.Refused(CloudProviderError.Kind.INVALID_KEY), settings.form.check.value)
        assertTrue(settings.cloud.asked.isEmpty())
        // An empty field saves nothing and says nothing.
        settings.subject.cloudProviderAction(CloudProviderKind.OPENAI)
        save(settings, "")
        assertEquals(CloudProviderCheck.Idle, settings.form.check.value)
    }

    @Test
    fun `a key the keystore will not take is not kept, stays in the field, and is not tried`() = runTest {
        val settings = opened()
        settings.subject.cloudProviderAction(CloudProviderKind.OPENAI)
        settings.cloud.isLocked = true

        save(settings, SECRET)

        assertTrue(settings.cloud.keys.isEmpty())
        assertEquals(CloudProviderCheck.NotKept, settings.form.check.value)
        assertEquals(SECRET, settings.form.keyDraft.value)
        assertTrue(settings.cloud.asked.isEmpty())
    }

    @Test
    fun `a test that fails says why beneath the provider, and its row says so too`() = runTest {
        val settings = opened()
        settings.subject.cloudProviderAction(CloudProviderKind.OPENAI)
        save(settings, SECRET)

        settings.cloud.failure = ChatError.Cloud(CloudFailureKind.KEY_REJECTED)
        settings.subject.testCloudProviderAction()
        advanceUntilIdle()
        assertEquals(CloudProviderCheck.Failed(ErrorViewConfiguration(ErrorKind.CLOUD_KEY_REJECTED)), settings.form.check.value)
        assertEquals(CloudProviderRowStatus.KeyRejected, settings.row(CloudProviderKind.OPENAI))

        settings.cloud.failure = ChatError.Cloud(CloudFailureKind.UNREACHABLE)
        settings.subject.testCloudProviderAction()
        advanceUntilIdle()
        assertEquals(CloudProviderRowStatus.Unreachable, settings.row(CloudProviderKind.OPENAI))
        assertEquals(CloudProviderCheck.Failed(ErrorViewConfiguration(ErrorKind.CLOUD_UNREACHABLE)), settings.form.check.value)

        // Opening the list of providers asks each that is set up afresh.
        settings.cloud.failure = null
        settings.subject.backAction()
        assertEquals(SettingsPageKind.CLOUD_PROVIDERS, settings.subject.page.value)
        settings.subject.backAction()
        settings.subject.cloudProvidersAction()
        advanceUntilIdle()
        assertNull(settings.cloud.store.status(CloudProviderKind.OPENAI).failure)
        assertEquals(CloudProviderRowStatus.KeySaved("wxyz"), settings.row(CloudProviderKind.OPENAI))
    }

    @Test
    fun `a provider that is not set up cannot be tested, and nothing is asked of it`() = runTest {
        val settings = opened()
        settings.subject.cloudProviderAction(CloudProviderKind.GEMINI)

        settings.subject.testCloudProviderAction()
        advanceUntilIdle()

        assertEquals(CloudProviderCheck.Idle, settings.form.check.value)
        assertTrue(settings.cloud.asked.isEmpty())
    }

    @Test
    fun `each failure of a provider has words of its own, and a retry only where one might help`() {
        val expected = mapOf(
            CloudFailureKind.NOT_SET_UP to (ErrorKind.CLOUD_NOT_SET_UP to false),
            CloudFailureKind.KEY_REJECTED to (ErrorKind.CLOUD_KEY_REJECTED to false),
            CloudFailureKind.LIMIT_REACHED to (ErrorKind.CLOUD_LIMIT_REACHED to true),
            CloudFailureKind.OUT_OF_CREDIT to (ErrorKind.CLOUD_OUT_OF_CREDIT to true),
            CloudFailureKind.MODEL_NOT_FOUND to (ErrorKind.CLOUD_MODEL_NOT_FOUND to false),
            CloudFailureKind.PROVIDER_TROUBLE to (ErrorKind.CLOUD_PROVIDER_TROUBLE to true),
            CloudFailureKind.ADDRESS_REFUSED to (ErrorKind.CLOUD_ADDRESS_REFUSED to false),
            CloudFailureKind.UNREACHABLE to (ErrorKind.CLOUD_UNREACHABLE to true),
            CloudFailureKind.KEY_UNREADABLE to (ErrorKind.CLOUD_KEY_UNREADABLE to true),
        )

        assertEquals(CloudFailureKind.entries.toSet(), expected.keys)
        for ((failure, shown) in expected) {
            val configuration = ErrorViewConfiguration.from(ChatError.Cloud(failure))
            assertEquals(shown, configuration.kind to configuration.canRetry, failure.name)
            assertEquals("", configuration.detail)
        }
    }

    @Test
    fun `the custom provider is saved with its name and address, with a key only if one was typed`() = runTest {
        val settings = opened()
        settings.subject.cloudProviderAction(CloudProviderKind.CUSTOM)
        assertEquals(CloudProviderRowStatus.NotSetUp, settings.row(CloudProviderKind.CUSTOM))
        settings.subject.customProviderNameAction("Mine")
        settings.subject.customProviderAddressAction("http://api.example.com/v1")

        save(settings, "")
        assertEquals(CloudProviderCheck.Refused(CloudProviderError.Kind.ADDRESS_REFUSED), settings.form.check.value)
        assertNull(settings.cloud.store.custom.value)

        settings.subject.customProviderAddressAction("http://192.168.1.20:1234/v1")
        save(settings, "")
        assertEquals(CustomProvider("Mine", "http://192.168.1.20:1234/v1"), settings.cloud.store.custom.value)
        assertEquals(settings.cloud.store.custom.value, settings.cloud.kept)
        assertEquals(CloudProviderRowStatus.Keyless, settings.row(CloudProviderKind.CUSTOM))
        assertTrue(settings.cloud.keys.isEmpty())
        assertEquals(CloudProviderCheck.Works(modelCount = 2), settings.form.check.value)

        save(settings, SECRET)
        assertEquals(CloudProviderRowStatus.KeySaved("wxyz"), settings.row(CloudProviderKind.CUSTOM))

        // Opening the page again shows the name and the address, and nothing of the key.
        settings.subject.backAction()
        settings.subject.cloudProviderAction(CloudProviderKind.CUSTOM)
        assertEquals("Mine", settings.form.customName.value)
        assertEquals("http://192.168.1.20:1234/v1", settings.form.customAddress.value)
        assertEquals("", settings.form.keyDraft.value)

        settings.subject.removeCustomProviderAction()
        advanceUntilIdle()
        assertNull(settings.cloud.store.custom.value)
        assertNull(settings.cloud.kept)
        assertEquals("", settings.form.customAddress.value)
        assertTrue(settings.cloud.keys.isEmpty())
    }

    @Test
    fun `the custom provider with no name, or no address, is not saved, and the page says which`() = runTest {
        val settings = opened()
        settings.subject.cloudProviderAction(CloudProviderKind.CUSTOM)

        settings.subject.customProviderAddressAction("https://example.com/v1")
        save(settings, "")
        assertEquals(CloudProviderCheck.Refused(CloudProviderError.Kind.MISSING_NAME), settings.form.check.value)

        settings.subject.customProviderNameAction("Mine")
        settings.subject.customProviderAddressAction("not an address")
        save(settings, "")
        assertTrue(settings.form.check.value is CloudProviderCheck.Refused)
        assertNull(settings.cloud.kept)
    }

    @Test
    fun `erasing everything forgets the cloud providers' keys and the custom provider`() = runTest {
        val settings = opened()
        settings.subject.cloudProviderAction(CloudProviderKind.OPENAI)
        save(settings, SECRET)
        settings.subject.backAction()
        settings.subject.cloudProviderAction(CloudProviderKind.CUSTOM)
        settings.subject.customProviderNameAction("Mine")
        settings.subject.customProviderAddressAction("https://example.com/v1")
        save(settings, OTHER)
        assertEquals(2, settings.cloud.keys.size)
        settings.subject.doneAction()

        settings.subject.eraseAction()
        advanceUntilIdle()

        assertTrue(settings.cloud.keys.isEmpty())
        assertNull(settings.cloud.kept)
        assertNull(settings.cloud.store.custom.value)
        assertTrue(settings.cloud.store.models.isEmpty())
        assertTrue(CloudProviderKind.entries.none(settings.cloud.store::isSetUp))
        assertEquals("told to start afresh", settings.fixture.events.last())
    }

    @Test
    fun `erasing says it failed when a key would not go, and does not start afresh`() = runTest {
        val settings = opened()
        settings.subject.cloudProviderAction(CloudProviderKind.OPENAI)
        save(settings, SECRET)
        settings.subject.doneAction()
        settings.cloud.isLocked = true

        settings.subject.eraseAction()
        advanceUntilIdle()

        assertEquals(ProfileErrorKind.ERASE_FAILED, settings.subject.profileError.value)
        assertFalse("told to start afresh" in settings.fixture.events)
    }
}
