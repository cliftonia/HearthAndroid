package app.hearth.chat

import app.hearth.domain.ChatModel
import app.hearth.domain.CloudUsage
import app.hearth.domain.CloudUsageFailureKind
import app.hearth.domain.ModelId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** How the usage sheet words a reset, and when the chat's bar shows the ring. */
@OptIn(ExperimentalCoroutinesApi::class)
class CloudUsageTests {
    private val wording = UsageWording.fixed(Locale.UK, ZoneOffset.UTC, uses24Hour = true)

    private val cloudModel = ChatModel(ModelId("sample:cloud"), isCloud = true)

    // The wording

    @Test
    fun `a reset within a day is told by its time alone`() {
        assertEquals(UsageResetKind.At("13:30"), wording.reset(NOW + 13 * HOUR + 30 * MINUTE, NOW))
        assertEquals(UsageResetKind.At("23:59"), wording.reset(NOW + 24 * HOUR - MINUTE, NOW))
    }

    @Test
    fun `a reset within a week is told by its day and time`() {
        assertEquals(UsageResetKind.On("Tue 08:00"), wording.reset(NOW + 32 * HOUR, NOW))
        assertEquals(UsageResetKind.On("Tue 00:00"), wording.reset(NOW + 24 * HOUR, NOW))
    }

    @Test
    fun `a reset further off is told by its date`() {
        assertEquals(UsageResetKind.On("1 Dec"), wording.reset(NOW + 8 * 24 * HOUR, NOW))
        assertEquals(UsageResetKind.On("30 Nov"), wording.reset(NOW + 7 * 24 * HOUR, NOW))
    }

    @Test
    fun `a reset that is unknown or past is not told at all`() {
        assertNull(wording.reset(null, NOW))
        assertNull(wording.reset(NOW - MINUTE, NOW))
        assertNull(wording.reset(NOW, NOW))
    }

    @Test
    fun `a twelve-hour clock is written as one`() {
        val twelveHour = UsageWording.fixed(Locale.US, ZoneOffset.UTC, uses24Hour = false)

        assertEquals(UsageResetKind.At("1:30 PM"), twelveHour.reset(NOW + 13 * HOUR + 30 * MINUTE, NOW))
    }

    @Test
    fun `how much is used is told as a percentage`() {
        assertEquals("70%", wording.percent(70))
        assertEquals("0%", wording.percent(0))
        assertEquals("100%", wording.percent(100))
    }

    @Test
    fun `money is told in dollars and a large count is shortened`() {
        val american = UsageWording.fixed(Locale.US, ZoneOffset.UTC, uses24Hour = true)

        assertEquals("$0.00", american.money(0.0))
        assertEquals("$12.50", american.money(12.5))
        assertEquals("412", american.count(412))
        assertEquals("1.9M", american.count(1_860_000))
        assertEquals("1.5K", american.count(1_500))
        assertEquals("0", american.count(0))
    }

    @Test
    fun `the status says why the service could not be asked`() {
        assertEquals(UsageStatusKind.Checking, wording.status(isLoading = true, failure = CloudUsageFailureKind.KEY_REFUSED, checkedAt = null))
        assertEquals(
            UsageStatusKind.Failed(CloudUsageFailureKind.KEY_REFUSED),
            wording.status(isLoading = false, failure = CloudUsageFailureKind.KEY_REFUSED, checkedAt = NOW),
        )
        assertEquals(UsageStatusKind.Updated("00:00"), wording.status(isLoading = false, failure = null, checkedAt = NOW))
        assertEquals(UsageStatusKind.NotChecked, wording.status(isLoading = false, failure = null, checkedAt = null))
    }

    // The ring

    @Test
    fun `the ring shows only for a cloud model with a key saved`() = runTest {
        val examples = listOf(
            Triple(true, "key", true),
            Triple(true, null, false),
            Triple(false, "key", false),
        )

        examples.forEach { (isCloud, key, isShown) ->
            val fixture = ChatPresenterFixture(this, model = ChatModel(ModelId("sample"), isCloud = isCloud), cloudKey = key)
            fixture.load()

            assertEquals(isShown, fixture.subject.showsCloudUsage, "cloud $isCloud, key $key")
            assertEquals(isShown, showsCloudUsage(fixture.subject.viewModel.value.selectedModel, fixture.cloudUsageStore.hasKey.value))
        }
        assertFalse(showsCloudUsage(selectedModel = null, hasKey = true))
    }

    @Test
    fun `nothing is asked of the service while the ring is not shown`() = runTest {
        val fixture = ChatPresenterFixture(this, cloudKey = "key")
        fixture.load()

        fixture.subject.refreshUsageAction()
        fixture.subject.refreshUsageAction(byUser = true)

        assertEquals(0, fixture.cloudAskedCount)
    }

    @Test
    fun `opening the sheet asks the service how much is used`() = runTest {
        val fixture = ChatPresenterFixture(this, model = cloudModel, cloudKey = "key", cloudUsage = CloudUsage(weekly = CloudUsage.Limit(usedPercent = 70)))
        fixture.load()

        fixture.subject.usageAction()
        advanceUntilIdle()

        assertTrue(fixture.subject.viewModel.value.isUsagePresented)
        assertEquals(70, fixture.cloudUsageStore.usage.value?.mostUsedPercent)
        assertEquals(1, fixture.cloudAskedCount)

        fixture.subject.dismissUsageAction()
        assertFalse(fixture.subject.viewModel.value.isUsagePresented)
    }

    @Test
    fun `the ring follows the model chosen`() = runTest {
        val fixture = ChatPresenterFixture(this, model = cloudModel, cloudKey = "key")
        fixture.load()
        assertTrue(fixture.subject.showsCloudUsage)

        fixture.subject.state.update { it.copy(selectedModel = ChatModel(ModelId("local"))) }

        assertFalse(fixture.subject.showsCloudUsage)
    }

    private companion object {
        /** Monday 23 November 2026, 00:00 UTC. */
        const val NOW = 1_795_392_000_000L
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}
