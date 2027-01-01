package app.hearth.settings

import app.hearth.domain.ChatError
import app.hearth.domain.CloudFailureKind
import app.hearth.domain.CloudProviderError
import app.hearth.domain.CloudProviderKind
import app.hearth.shared.CloudProvidersFixture
import app.hearth.shared.CloudProvidersFixture.Companion.OTHER
import app.hearth.shared.CloudProvidersFixture.Companion.SECRET
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What the cloud providers' pages do when something typed is refused or a key cannot be read, what becomes of a key
 * half typed, and what the pages say of where a chat's words go.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsCloudSafetyTests {
    @Test
    fun `a custom provider typed with a key that is refused is not saved at all`() = runTest {
        val cloud = CloudProvidersFixture()
        val subject = SettingsEraseTests.Fixture(this, cloud.store).subject
        subject.cloudProviderAction(CloudProviderKind.CUSTOM)
        subject.customProviderNameAction("Mine")
        subject.customProviderAddressAction("https://example.com/v1")

        subject.cloudProviderKeyDraftAction("two words")
        subject.saveCloudProviderAction()
        advanceUntilIdle()

        assertEquals(CloudProviderCheck.Refused(CloudProviderError.Kind.INVALID_KEY), subject.cloudProviderForm.check.value)
        assertNull(cloud.store.custom.value)
        assertNull(cloud.kept)
        assertTrue(cloud.keys.isEmpty() && cloud.asked.isEmpty())

        subject.cloudProviderKeyDraftAction(SECRET)
        subject.saveCloudProviderAction()
        advanceUntilIdle()

        assertEquals("Mine", cloud.store.custom.value?.name)
        assertEquals(SECRET, cloud.keys[CloudProviderKind.CUSTOM])
    }

    @Test
    fun `a key that cannot be read is said to be so, not that there is none`() = runTest {
        val cloud = CloudProvidersFixture()
        cloud.store.saveKey(SECRET, CloudProviderKind.GEMINI)
        fun row(kind: CloudProviderKind) = cloudProviderRowStatus(cloud.store.status(kind), cloud.store.isSetUp(kind), isCustom = false)

        cloud.isLocked = true
        cloud.store.rereadKeys()

        assertEquals(CloudProviderRowStatus.KeyUnreadable, row(CloudProviderKind.GEMINI))
        assertEquals(CloudProviderRowStatus.KeyUnreadable, row(CloudProviderKind.OPENAI))
        val failure = cloud.store.status(CloudProviderKind.GEMINI).failure
        assertEquals(ChatError.Cloud(CloudFailureKind.KEY_UNREADABLE), failure)
        assertEquals(ErrorViewConfiguration(ErrorKind.CLOUD_KEY_UNREADABLE), ErrorViewConfiguration.from(checkNotNull(failure)))

        cloud.isLocked = false
        cloud.store.rereadKeys()

        assertEquals(CloudProviderRowStatus.KeySaved("wxyz"), row(CloudProviderKind.GEMINI))
        assertEquals(CloudProviderRowStatus.NoKey, row(CloudProviderKind.OPENAI))
    }

    @Test
    fun `a key half typed does not outlive its page, however the page is left`() = runTest {
        val cloud = CloudProvidersFixture()
        val subject = SettingsEraseTests.Fixture(this, cloud.store).subject
        val form = subject.cloudProviderForm
        fun type() {
            subject.cloudProvidersAction()
            subject.cloudProviderAction(CloudProviderKind.ANTHROPIC)
            subject.replaceCloudProviderKeyAction()
            subject.cloudProviderKeyDraftAction("sk-half-typed")
        }

        // Back to the list of providers.
        type()
        subject.backAction()
        assertEquals(SettingsPageKind.CLOUD_PROVIDERS, subject.page.value)
        assertTrue(form.keyDraft.value.isEmpty() && !form.isReplacing.value)

        // Out of the settings altogether.
        type()
        subject.doneAction()
        assertEquals(SettingsPageKind.MAIN, subject.page.value)
        assertEquals("", form.keyDraft.value)

        // And into another provider's page, which never shows what was typed for the first.
        type()
        subject.cloudProviderAction(CloudProviderKind.OPENAI)
        assertEquals("", form.keyDraft.value)
        advanceUntilIdle()
        assertTrue(cloud.keys.isEmpty())
    }

    @Test
    fun `what a test finds is not said on a page opened since, and a second save is not begun beside the first`() = runTest {
        val cloud = CloudProvidersFixture()
        val gate = CompletableDeferred<Unit>()
        var savedCount = 0
        val slow = app.hearth.domain.CloudProviderDataProvider(
            keys = cloud.provider.keys,
            loadCustom = { null },
            saveCustom = {},
            transport = { kind ->
                app.hearth.domain.ChatTransport(
                    fetchModels = {
                        savedCount += 1
                        gate.await()
                        cloud.provider.transport(kind).fetchModels(it)
                    },
                    streamChat = { _, _ -> error("never asked") },
                    complete = { _, _ -> "" },
                )
            },
        )
        val store = app.hearth.domain.CloudProviderStore(slow)
        val subject = SettingsEraseTests.Fixture(this, store).subject
        subject.cloudProviderAction(CloudProviderKind.OPENAI)
        subject.cloudProviderKeyDraftAction(SECRET)
        subject.saveCloudProviderAction()
        runCurrent()
        assertEquals(CloudProviderCheck.Checking, subject.cloudProviderForm.check.value)

        // Tapped again while the first is under way: nothing more is asked.
        subject.testCloudProviderAction()
        runCurrent()
        assertEquals(1, savedCount)

        subject.backAction()
        subject.cloudProviderAction(CloudProviderKind.GEMINI)
        // The asking left behind on the closed page does not hold up the page now open.
        subject.cloudProviderKeyDraftAction(OTHER)
        subject.saveCloudProviderAction()
        runCurrent()
        assertEquals("", subject.cloudProviderForm.keyDraft.value)
        assertEquals(2, savedCount)
        subject.backAction()
        subject.cloudProviderAction(CloudProviderKind.GEMINI)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(CloudProviderCheck.Idle, subject.cloudProviderForm.check.value)
        assertNotNull(store.status(CloudProviderKind.GEMINI).keyHint)
        assertEquals(2, store.status(CloudProviderKind.OPENAI).models.size)
    }

    @Test
    fun `the page says all that a chat with a cloud model sends, where the side requests go, and where keys are kept`() {
        val strings = File("src/main/res/values/strings.xml").readText()
        val footer = strings.substringAfter("<string name=\"cloud_providers_footer\">").substringBefore("</string>")
        val sent = listOf(
            "messages", "instructions", "profile", "memories", "persona", "attached files and pictures", "project files", "search results",
            "research notes",
        )

        assertTrue(sent.all { it in footer })
        assertTrue("go to your own chat server when one is set" in footer)
        assertTrue("sent only to their own provider, and never synced" in footer)
        assertFalse("Keychain" in footer)
        // The warning for an address that is not encrypted, and the words for one that is refused, are there to be shown.
        assertTrue("This address is not encrypted. Your key and messages are sent as plain text" in strings)
        assertTrue("The address must use HTTPS, unless it is on your own network." in strings)
    }
}
