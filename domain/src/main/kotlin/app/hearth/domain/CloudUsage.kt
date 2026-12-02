package app.hearth.domain

import app.hearth.data.CloudBalanceDto
import app.hearth.data.CloudLimitDto
import app.hearth.data.CloudUsageDto
import app.hearth.data.CloudUsageTotalsDto
import app.hearth.data.HttpError
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlin.math.roundToInt

/** How much of the cloud plan has been used, as the service that hosts cloud models last told it. */
data class CloudUsage(
    val session: Limit? = null,
    val weekly: Limit? = null,
    val allowance: Allowance? = null,
    /** Credit bought on top of the plan, in dollars. */
    val purchasedUsd: Double? = null,
    val week: Week? = null,
) {
    /**
     * A limit that is made whole again at a set time.
     *
     * @param usedPercent How much of it is used. Whatever is given, what is kept is from 0 to 100.
     * @param resetsAt When it is made whole, in milliseconds since 1970.
     */
    class Limit(usedPercent: Int, val resetsAt: Long? = null) {
        /** How much of it is used, from 0 to 100. */
        val usedPercent: Int = usedPercent.coerceIn(0, 100)

        override fun equals(other: Any?): Boolean = other is Limit && other.usedPercent == usedPercent && other.resetsAt == resetsAt

        override fun hashCode(): Int = 31 * usedPercent + (resetsAt?.hashCode() ?: 0)

        override fun toString(): String = "Limit(usedPercent=$usedPercent, resetsAt=$resetsAt)"
    }

    /** An allowance in money that the plan includes for each period. */
    data class Allowance(val remainingUsd: Double, val totalUsd: Double, val resetsAt: Long? = null) {
        /** How much of it is used, from 0 to 100. */
        val usedPercent: Int
            get() = if (totalUsd > 0) (100 * (totalUsd - remainingUsd) / totalUsd).roundToInt().coerceIn(0, 100) else 0
    }

    /** What was asked of the service over the last seven days. */
    data class Week(val requestCount: Int, val tokenCount: Long, val costUsd: Double? = null)

    /**
     * The fullest of the plan's limits, from 0 to 100: the one that will stop the chat first. `null` when the service
     * told of no limit.
     */
    val mostUsedPercent: Int?
        get() = listOfNotNull(session?.usedPercent, weekly?.usedPercent, allowance?.usedPercent).maxOrNull()

    companion object {
        /** From how full a limit is shown as nearly spent. */
        const val NEARLY_SPENT_PERCENT = 90

        /** What the service's two answers say, in the app's own terms. Either may be missing, and so may any part. */
        fun from(balance: CloudBalanceDto?, week: CloudUsageDto?): CloudUsage {
            val included = balance?.included
            val total = included?.allowanceUsd
            val remaining = included?.balanceUsd
            return CloudUsage(
                session = limit(included?.session),
                weekly = limit(included?.weekly),
                allowance = if (total != null && remaining != null) Allowance(remaining, total, moment(included.period?.until)) else null,
                purchasedUsd = balance?.purchased?.balanceUsd,
                week = week(week?.totals),
            )
        }

        /** A moment as the service writes it, with or without fractions of a second, in milliseconds since 1970. */
        fun moment(text: String?): Long? = try {
            text?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() }
        } catch (failure: DateTimeParseException) {
            null
        }

        /** The service says how much is left; the app shows how much is used. */
        private fun limit(dto: CloudLimitDto?): Limit? {
            val remaining = dto?.remainingPercent ?: return null
            return Limit((100 - remaining).roundToInt(), moment(dto.resetsAt))
        }

        private fun week(dto: CloudUsageTotalsDto?): Week? = dto?.let {
            Week(requestCount = it.requestCount ?: 0, tokenCount = (it.inputTokens ?: 0) + (it.outputTokens ?: 0), costUsd = it.usageUsd)
        }
    }
}

/** Why the cloud plan's usage could not be shown. */
enum class CloudUsageFailureKind {
    /** No key has been saved on this device. */
    NO_KEY,

    /** The service would not accept the key. */
    KEY_REFUSED,

    /** The service was asked too often and wants a pause. */
    ASKED_TOO_OFTEN,

    /** The service could not be reached, or did not answer as expected. */
    UNAVAILABLE,
}

/** A failed asking whose meaning is already known. */
class CloudUsageError(val kind: CloudUsageFailureKind) : Exception(kind.name)

private const val STATUS_UNAUTHORISED = 401
private const val STATUS_FORBIDDEN = 403
private const val STATUS_TOO_MANY = 429

/** What a failed request means to the user. */
internal fun cloudUsageFailure(error: Throwable): CloudUsageFailureKind = when (error) {
    is CloudUsageError -> error.kind
    is HttpError.Status -> when (error.code) {
        STATUS_UNAUTHORISED, STATUS_FORBIDDEN -> CloudUsageFailureKind.KEY_REFUSED
        STATUS_TOO_MANY -> CloudUsageFailureKind.ASKED_TOO_OFTEN
        else -> CloudUsageFailureKind.UNAVAILABLE
    }
    else -> CloudUsageFailureKind.UNAVAILABLE
}
