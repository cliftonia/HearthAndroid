package app.hearth.domain

import app.hearth.data.CloudBalanceDto
import app.hearth.data.CloudUsageDto
import app.hearth.data.HttpError
import app.hearth.data.hearthJson
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** What the cloud service says of the plan, in the app's own terms, and how often it is asked. */
class CloudUsageTests {

    /** The store over a pretend service and a pretend keystore, with a clock the test moves and a count of askings. */
    private class Fixture(var key: String? = "key") {
        var clock = 1_000_000_000L
        var askedCount = 0
        var failure: CloudUsageFailureKind? = null
        var failsReading = false
        val usedKeys = mutableListOf<String>()
        val subject = CloudUsageStore(
            CloudUsageProvider(
                fetch = { key ->
                    askedCount += 1
                    usedKeys += key
                    failure?.let { throw CloudUsageError(it) }
                    CloudUsage(session = CloudUsage.Limit(usedPercent = 4))
                },
                readKey = {
                    if (failsReading) throw IOException("keystore unavailable")
                    key
                },
                writeKey = { key = it },
            ),
            now = { clock },
        )
    }

    private fun balance(json: String) = hearthJson.decodeFromString(CloudBalanceDto.serializer(), json)

    private fun week(json: String) = hearthJson.decodeFromString(CloudUsageDto.serializer(), json)

    // Mapping

    @Test
    fun `session and weekly limits are told as how much is used`() {
        val usage = CloudUsage.from(
            balance(
                """
                {"included": {"session": {"remaining_percent": 96, "resets_at": "2026-11-23T13:30:00Z"},
                              "weekly": {"remaining_percent": 30.4, "resets_at": "2026-11-24T08:00:00.000Z"}},
                 "purchased": {"balance_usd": 0}}
                """,
            ),
            week = null,
        )

        assertEquals(4, usage.session?.usedPercent)
        assertEquals(1_795_440_600_000L, usage.session?.resetsAt)
        assertEquals(70, usage.weekly?.usedPercent)
        assertEquals(1_795_507_200_000L, usage.weekly?.resetsAt)
        assertNull(usage.allowance)
        assertEquals(0.0, usage.purchasedUsd)
        assertNull(usage.week)
        assertEquals(70, usage.mostUsedPercent)
    }

    @Test
    fun `an allowance in money is told with how much of it is used`() {
        val usage = CloudUsage.from(
            balance(
                """
                {"included": {"balance_usd": 15, "allowance_usd": 20, "period": {"from": "2026-11-01T00:00:00Z", "until": "2026-12-01T00:00:00Z"}},
                 "purchased": {"balance_usd": 12.5}}
                """,
            ),
            week(
                """
                {"range": "7d", "buckets": [],
                 "totals": {"request_count": 40, "usage_usd": 1.25, "input_tokens": 1000, "cached_input_tokens": 10, "output_tokens": 500}}
                """,
            ),
        )

        assertEquals(25, usage.allowance?.usedPercent)
        assertNotNull(usage.allowance?.resetsAt)
        assertEquals(12.5, usage.purchasedUsd)
        assertEquals(CloudUsage.Week(requestCount = 40, tokenCount = 1500, costUsd = 1.25), usage.week)
        assertEquals(25, usage.mostUsedPercent)
    }

    @Test
    fun `an answer with nothing in it tells of no limit`() {
        val usage = CloudUsage.from(balance("{}"), week = null)

        assertEquals(CloudUsage(), usage)
        assertNull(usage.mostUsedPercent)
        assertEquals(CloudUsage(), CloudUsage.from(balance = null, week = week("{}")))
    }

    @Test
    fun `a moment the service wrote oddly is left out, not guessed`() {
        assertNull(CloudUsage.moment(null))
        assertNull(CloudUsage.moment("tomorrow"))
        assertEquals(1_795_440_600_000L, CloudUsage.moment("2026-11-23T13:30:00+00:00"))
    }

    @Test
    fun `a limit stays between nothing and all of it`() {
        assertEquals(100, CloudUsage.Limit(usedPercent = 140).usedPercent)
        assertEquals(0, CloudUsage.Limit(usedPercent = -3).usedPercent)
        assertEquals(0, CloudUsage.Allowance(remainingUsd = 5.0, totalUsd = 0.0).usedPercent)
        assertEquals(100, CloudUsage.Allowance(remainingUsd = -5.0, totalUsd = 20.0).usedPercent)
        assertEquals(0, CloudUsage.Allowance(remainingUsd = 25.0, totalUsd = 20.0).usedPercent)
        // The service says how much is left, and may say more than all of it or less than none.
        val usage = CloudUsage.from(balance("""{"included": {"session": {"remaining_percent": -20}, "weekly": {"remaining_percent": 130}}}"""), week = null)
        assertEquals(100, usage.session?.usedPercent)
        assertEquals(0, usage.weekly?.usedPercent)
    }

    @Test
    fun `the fullest limit is the one shown`() {
        val usage = CloudUsage(
            session = CloudUsage.Limit(usedPercent = 4),
            weekly = CloudUsage.Limit(usedPercent = 70),
            allowance = CloudUsage.Allowance(remainingUsd = 1.0, totalUsd = 20.0),
        )

        assertEquals(95, usage.mostUsedPercent)
        assertTrue(usage.mostUsedPercent!! >= CloudUsage.NEARLY_SPENT_PERCENT)
    }

    @Test
    fun `a refusal is told by what it means`() {
        val examples = listOf(
            401 to CloudUsageFailureKind.KEY_REFUSED,
            403 to CloudUsageFailureKind.KEY_REFUSED,
            429 to CloudUsageFailureKind.ASKED_TOO_OFTEN,
            503 to CloudUsageFailureKind.UNAVAILABLE,
        )

        examples.forEach { (code, expected) -> assertEquals(expected, cloudUsageFailure(HttpError.Status(code, "")), "HTTP $code") }
    }

    @Test
    fun `any other failure is the service being unavailable`() {
        assertEquals(CloudUsageFailureKind.UNAVAILABLE, cloudUsageFailure(IOException("no network")))
        assertEquals(CloudUsageFailureKind.UNAVAILABLE, cloudUsageFailure(IllegalStateException("not JSON")))
        assertEquals(CloudUsageFailureKind.KEY_REFUSED, cloudUsageFailure(CloudUsageError(CloudUsageFailureKind.KEY_REFUSED)))
    }

    // The store

    @Test
    fun `without a key nothing is asked`() = runTest {
        val fixture = Fixture(key = null)
        fixture.subject.load()

        fixture.subject.refresh()
        fixture.subject.refresh(byUser = true)

        assertFalse(fixture.subject.hasKey.value)
        assertEquals(CloudUsageFailureKind.NO_KEY, fixture.subject.failure.value)
        assertEquals(0, fixture.askedCount)
        assertFalse(fixture.subject.isLoading.value)
    }

    @Test
    fun `a key that is saved is known of once the store has looked`() = runTest {
        val fixture = Fixture()
        assertFalse(fixture.subject.hasKey.value)

        fixture.subject.load()

        assertTrue(fixture.subject.hasKey.value)
        assertEquals(0, fixture.askedCount)
    }

    @Test
    fun `a key that cannot be read counts as none`() = runTest {
        val fixture = Fixture()
        fixture.failsReading = true

        fixture.subject.load()
        fixture.subject.refresh()

        assertFalse(fixture.subject.hasKey.value)
        assertEquals(CloudUsageFailureKind.NO_KEY, fixture.subject.failure.value)
        assertEquals(0, fixture.askedCount)
    }

    @Test
    fun `the service is asked once and then left to rest`() = runTest {
        val fixture = Fixture()
        val subject = fixture.subject
        subject.load()

        subject.refresh()
        subject.refresh()
        assertEquals(4, subject.usage.value?.session?.usedPercent)
        assertEquals(fixture.clock, subject.checkedAt.value)
        assertEquals(1, fixture.askedCount)
        assertEquals(listOf("key"), fixture.usedKeys)

        // Even the user's own asking waits a little.
        fixture.clock += CloudUsageStore.SHORT_REST_MILLIS - 1
        subject.refresh(byUser = true)
        assertEquals(1, fixture.askedCount)

        fixture.clock += 2
        subject.refresh()
        assertEquals(1, fixture.askedCount)
        subject.refresh(byUser = true)
        assertEquals(2, fixture.askedCount)

        fixture.clock += CloudUsageStore.REST_MILLIS - 1
        subject.refresh()
        assertEquals(2, fixture.askedCount)
        fixture.clock += 2
        subject.refresh()
        assertEquals(3, fixture.askedCount)
        assertFalse(subject.isLoading.value)
    }

    @Test
    fun `a failure is kept beside what was last learned`() = runTest {
        val fixture = Fixture()
        val subject = fixture.subject
        subject.refresh()
        val checkedAt = subject.checkedAt.value

        fixture.failure = CloudUsageFailureKind.KEY_REFUSED
        fixture.clock += CloudUsageStore.REST_MILLIS + 1
        subject.refresh()

        assertEquals(CloudUsageFailureKind.KEY_REFUSED, subject.failure.value)
        assertNotNull(subject.usage.value)
        assertEquals(checkedAt, subject.checkedAt.value)
        assertFalse(subject.isLoading.value)

        // An answer after a failure clears it.
        fixture.failure = null
        fixture.clock += CloudUsageStore.REST_MILLIS + 1
        subject.refresh()
        assertNull(subject.failure.value)
    }

    @Test
    fun `a new key is trimmed and kept and may be asked with at once`() = runTest {
        val fixture = Fixture(key = "old")
        val subject = fixture.subject
        subject.refresh()

        subject.saveKey("  fresh\n")

        assertEquals("fresh", fixture.key)
        assertTrue(subject.hasKey.value)
        // What was learned with the old key is forgotten, and the new one need not wait its turn.
        assertNull(subject.usage.value)
        subject.refresh()
        assertEquals(2, fixture.askedCount)
        assertEquals(listOf("old", "fresh"), fixture.usedKeys)
    }

    @Test
    fun `an empty key is not kept`() = runTest {
        val fixture = Fixture(key = null)

        fixture.subject.saveKey("  \n")

        assertNull(fixture.key)
        assertFalse(fixture.subject.hasKey.value)
    }

    @Test
    fun `removing the key forgets what was learned with it`() = runTest {
        val fixture = Fixture()
        val subject = fixture.subject
        subject.refresh()

        subject.removeKey()

        assertNull(fixture.key)
        assertFalse(subject.hasKey.value)
        assertNull(subject.usage.value)
        assertNull(subject.checkedAt.value)
        assertNull(subject.failure.value)
    }
}
