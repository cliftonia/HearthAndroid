package app.hearth.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The answer to `GET /api/balance` on the cloud service: what is left of the plan's allowance and of any credit
 * bought. Every part is optional, as plans differ in what they have.
 */
@Serializable
data class CloudBalanceDto(val included: CloudIncludedDto? = null, val purchased: CloudPurchasedDto? = null)

/** What the plan itself includes: an allowance in money for the period, or a session and a weekly limit. */
@Serializable
data class CloudIncludedDto(
    @SerialName("balance_usd") val balanceUsd: Double? = null,
    @SerialName("allowance_usd") val allowanceUsd: Double? = null,
    val period: CloudPeriodDto? = null,
    val session: CloudLimitDto? = null,
    val weekly: CloudLimitDto? = null,
)

/** A limit that resets on a clock of its own: how much of it is left, and when it is next made whole. */
@Serializable
data class CloudLimitDto(
    @SerialName("remaining_percent") val remainingPercent: Double? = null,
    @SerialName("resets_at") val resetsAt: String? = null,
)

@Serializable
data class CloudPeriodDto(val from: String? = null, val until: String? = null)

/** Credit bought on top of the plan. */
@Serializable
data class CloudPurchasedDto(@SerialName("balance_usd") val balanceUsd: Double? = null)

/** The answer to `GET /api/usage`: what was asked of the cloud service over a span of time. Only the totals are read. */
@Serializable
data class CloudUsageDto(val totals: CloudUsageTotalsDto? = null)

@Serializable
data class CloudUsageTotalsDto(
    @SerialName("request_count") val requestCount: Int? = null,
    @SerialName("usage_usd") val usageUsd: Double? = null,
    @SerialName("input_tokens") val inputTokens: Long? = null,
    @SerialName("output_tokens") val outputTokens: Long? = null,
)
