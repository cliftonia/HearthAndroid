package app.hearth.settings

import app.hearth.domain.CloudUsage
import app.hearth.domain.CloudUsageFailureKind
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The key for asking about the cloud plan, on the servers page: keeping it, forgetting it, and what is said beneath it. */
@OptIn(ExperimentalCoroutinesApi::class)
class CloudKeySettingsTests {

    private fun status(fixture: SettingsEraseTests.Fixture): CloudKeyStatusKind {
        val store = fixture.cloudUsageStore
        return cloudKeyStatus(fixture.subject.hasCloudKeySaveFailed.value, store.hasKey.value, store.isLoading.value, store.failure.value, store.usage.value)
    }

    @Test
    fun `a key is trimmed, kept, tried at once, and never stays in the form`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        val subject = fixture.subject
        subject.serversAction()
        assertEquals(CloudKeyStatusKind.Idle, status(fixture))

        subject.cloudKeyDraftAction("  throwaway-value \n")
        subject.saveCloudKeyAction()
        advanceUntilIdle()

        assertEquals("throwaway-value", fixture.cloudKey)
        assertEquals("", subject.cloudKeyDraft.value)
        assertTrue(fixture.cloudUsageStore.hasKey.value)
        assertEquals(1, fixture.cloudAskedCount)
        assertEquals(CloudKeyStatusKind.Works, status(fixture))

        // Opening the page again reads nothing of the key into it.
        subject.backAction()
        subject.serversAction()
        assertEquals("", subject.cloudKeyDraft.value)
    }

    @Test
    fun `a key the service refuses is kept, and said to be refused`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        fixture.cloudFailure = CloudUsageFailureKind.KEY_REFUSED

        fixture.subject.cloudKeyDraftAction("wrong-value")
        fixture.subject.saveCloudKeyAction()
        advanceUntilIdle()

        assertEquals("wrong-value", fixture.cloudKey)
        assertEquals(CloudKeyStatusKind.Failed(CloudUsageFailureKind.KEY_REFUSED), status(fixture))
    }

    @Test
    fun `an empty key is not kept and nothing is asked`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)

        fixture.subject.cloudKeyDraftAction("   ")
        fixture.subject.saveCloudKeyAction()
        advanceUntilIdle()

        assertNull(fixture.cloudKey)
        assertEquals(0, fixture.cloudAskedCount)
        assertEquals(CloudKeyStatusKind.Idle, status(fixture))
    }

    @Test
    fun `a key that cannot be kept says so, stays in the form, and is not tried`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        fixture.failsCloudKey = true

        fixture.subject.cloudKeyDraftAction("throwaway-value")
        fixture.subject.saveCloudKeyAction()
        advanceUntilIdle()

        assertNull(fixture.cloudKey)
        assertEquals("throwaway-value", fixture.subject.cloudKeyDraft.value)
        assertEquals(0, fixture.cloudAskedCount)
        assertEquals(CloudKeyStatusKind.SaveFailed, status(fixture))
    }

    @Test
    fun `removing the key forgets it and what was learned with it`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        fixture.subject.cloudKeyDraftAction("throwaway-value")
        fixture.subject.saveCloudKeyAction()
        advanceUntilIdle()

        fixture.subject.removeCloudKeyAction()
        advanceUntilIdle()

        assertNull(fixture.cloudKey)
        assertFalse(fixture.cloudUsageStore.hasKey.value)
        assertNull(fixture.cloudUsageStore.usage.value)
        assertEquals(CloudKeyStatusKind.Idle, status(fixture))
    }

    @Test
    fun `what is said beneath the key follows how the asking went`() {
        val usage = CloudUsage(session = CloudUsage.Limit(usedPercent = 4))

        assertEquals(CloudKeyStatusKind.SaveFailed, cloudKeyStatus(hasSaveFailed = true, hasKey = true, isLoading = true, failure = null, usage = usage))
        assertEquals(
            CloudKeyStatusKind.Idle,
            cloudKeyStatus(hasSaveFailed = false, hasKey = false, isLoading = false, failure = CloudUsageFailureKind.NO_KEY, usage = null),
        )
        assertEquals(
            CloudKeyStatusKind.Checking,
            cloudKeyStatus(hasSaveFailed = false, hasKey = true, isLoading = true, failure = CloudUsageFailureKind.UNAVAILABLE, usage = usage),
        )
        assertEquals(
            CloudKeyStatusKind.Failed(CloudUsageFailureKind.ASKED_TOO_OFTEN),
            cloudKeyStatus(hasSaveFailed = false, hasKey = true, isLoading = false, failure = CloudUsageFailureKind.ASKED_TOO_OFTEN, usage = usage),
        )
        assertEquals(CloudKeyStatusKind.Works, cloudKeyStatus(hasSaveFailed = false, hasKey = true, isLoading = false, failure = null, usage = usage))
        assertEquals(CloudKeyStatusKind.Idle, cloudKeyStatus(hasSaveFailed = false, hasKey = true, isLoading = false, failure = null, usage = null))
    }
}
