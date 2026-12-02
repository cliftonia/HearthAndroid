package app.hearth.chat

import android.icu.text.DateFormat
import android.icu.util.TimeZone
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.hearth.domain.CloudUsageFailureKind
import app.hearth.settings.usesTwentyFourHourClock
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Currency
import java.util.Date
import java.util.Locale

private const val HOUR_MILLIS = 3_600_000L
private const val DAY_MILLIS = 24 * HOUR_MILLIS
private const val WEEK_MILLIS = 7 * DAY_MILLIS
private const val FULL_PERCENT = 100.0
private const val THOUSAND = 1_000.0

/** When a limit is made whole, for the sheet to put into words: "Resets at 13:30", "Resets Tue 08:00", "Resets 1 Dec". */
sealed interface UsageResetKind {
    /** Within a day: told by its time alone. */
    data class At(val time: String) : UsageResetKind

    /** Further off: told by its weekday and time within a week, and by its day and month beyond that. */
    data class On(val day: String) : UsageResetKind
}

/** The line under the sheet's heading, for the sheet to put into words. */
sealed interface UsageStatusKind {
    data object Checking : UsageStatusKind

    data class Failed(val failure: CloudUsageFailureKind) : UsageStatusKind

    /** The service last answered at this time of day. */
    data class Updated(val time: String) : UsageStatusKind

    data object NotChecked : UsageStatusKind
}

/**
 * How the usage sheet writes what the cloud service told it: moments, shares, money and counts. Pure, so that it can
 * be tested without a screen. The app makes one from the phone's settings; [fixed] needs nothing of the phone.
 *
 * @param time A moment's time of day: `13:30`, `1:30 PM`.
 * @param weekdayTime A moment's weekday and time: `Tue 08:00`.
 * @param day A moment's day and month, without the year: `1 Dec`.
 */
class UsageWording(
    val time: (Long) -> String,
    val weekdayTime: (Long) -> String,
    val day: (Long) -> String,
    private val locale: Locale,
) {
    /**
     * When a limit is made whole: the time alone when that is within a day, the weekday and time within a week, and the
     * date beyond that. `null` when the service gave no time, or one already past.
     */
    fun reset(resetsAt: Long?, now: Long): UsageResetKind? {
        if (resetsAt == null || resetsAt <= now) return null
        val interval = resetsAt - now
        return when {
            interval < DAY_MILLIS -> UsageResetKind.At(time(resetsAt))
            interval < WEEK_MILLIS -> UsageResetKind.On(weekdayTime(resetsAt))
            else -> UsageResetKind.On(day(resetsAt))
        }
    }

    /** A share from 0 to 100 as a percentage, as the user's region writes one: `70%`. */
    fun percent(percent: Int): String = NumberFormat.getPercentInstance(locale).apply { maximumFractionDigits = 0 }.format(percent / FULL_PERCENT)

    /** An amount in dollars, as the user's region writes one. */
    fun money(dollars: Double): String =
        NumberFormat.getCurrencyInstance(locale).apply { currency = Currency.getInstance("USD") }.format(dollars)

    /** A count, shortened once it is in the thousands: `412`, `1.9M`. */
    fun count(number: Long): String {
        val digits = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }
        var value = number.toDouble()
        var suffix = ""
        for (next in listOf("K", "M", "B", "T")) {
            if (value < THOUSAND) break
            value /= THOUSAND
            suffix = next
        }
        return digits.format(value) + suffix
    }

    /** The line under the heading: that the service is being asked, why it could not be, or when it last answered. */
    fun status(isLoading: Boolean, failure: CloudUsageFailureKind?, checkedAt: Long?): UsageStatusKind = when {
        isLoading -> UsageStatusKind.Checking
        failure != null -> UsageStatusKind.Failed(failure)
        checkedAt != null -> UsageStatusKind.Updated(time(checkedAt))
        else -> UsageStatusKind.NotChecked
    }

    companion object {
        /**
         * Fixed patterns, for where the phone cannot be asked: `13:30` on a 24-hour clock, `1:30 PM` on a 12-hour one,
         * `Tue 08:00` and `1 Dec`, in [locale]'s words and [zone]'s time.
         */
        fun fixed(locale: Locale, zone: ZoneId, uses24Hour: Boolean): UsageWording {
            val clock = if (uses24Hour) "HH:mm" else "h:mm a"
            fun pattern(text: String): (Long) -> String {
                val formatter = DateTimeFormatter.ofPattern(text, locale).withZone(zone)
                return { formatter.format(Instant.ofEpochMilli(it)) }
            }
            return UsageWording(time = pattern(clock), weekdayTime = pattern("EEE $clock"), day = pattern("d MMM"), locale = locale)
        }
    }
}

/**
 * How the usage sheet writes moments, following the phone: its 12- or 24-hour clock, read again each time the app
 * comes back, and its language's own pattern for a time, a weekday and a day of the month.
 */
@Composable
internal fun rememberUsageWording(): UsageWording {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    var uses24Hour by remember(context) { mutableStateOf(usesTwentyFourHourClock(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { uses24Hour = usesTwentyFourHourClock(context) }
    return remember(locale, uses24Hour) { usageWording(locale, uses24Hour) }
}

/**
 * A wording from the language's own patterns, by skeleton. Should the phone fail to make one, the fixed patterns stand
 * in, so writing a moment never fails.
 */
private fun usageWording(locale: Locale, uses24Hour: Boolean): UsageWording {
    val fallback = UsageWording.fixed(locale, ZoneId.systemDefault(), uses24Hour)
    fun format(skeleton: String, fallback: (Long) -> String): (Long) -> String {
        val format = runCatching { DateFormat.getInstanceForSkeleton(skeleton, locale).apply { timeZone = TimeZone.getDefault() } }.getOrNull()
        return { moment -> format?.let { runCatching { it.format(Date(moment)) }.getOrNull() } ?: fallback(moment) }
    }
    val clock = if (uses24Hour) "Hm" else "hm"
    return UsageWording(
        time = format(clock, fallback.time),
        weekdayTime = format("E$clock", fallback.weekdayTime),
        day = format("MMMd", fallback.day),
        locale = locale,
    )
}
