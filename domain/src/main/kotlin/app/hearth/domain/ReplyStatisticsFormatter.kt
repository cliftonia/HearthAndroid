package app.hearth.domain

import java.text.NumberFormat
import java.util.Locale

/**
 * Works out what is worth showing of a reply's figures, and writes the numbers the way the user's region does. The
 * words around the numbers belong to the screen.
 */
class ReplyStatisticsFormatter(private val locale: Locale = Locale.getDefault()) {
    /** The figures of one reply as they are shown. Each is `null` when it is not known or says nothing. */
    data class Parts(
        /** Tokens written each second, as a number in words: whole from ten up, to one decimal place below. */
        val tokensPerSecond: String? = null,
        /** How many tokens the model wrote. */
        val outputTokens: Int? = null,
        /** How many tokens the model was given to read. */
        val promptTokens: Int? = null,
        /** How many seconds the first word took, to one decimal place below ten. */
        val firstWordSeconds: String? = null,
    ) {
        /** Whether there is nothing to show. */
        val isEmpty: Boolean get() = tokensPerSecond == null && outputTokens == null && promptTokens == null && firstWordSeconds == null
    }

    /** What to show of the given figures. Without any figure from the server nothing is shown, the app's own measure of the first word included. */
    fun parts(statistics: ReplyStatistics?): Parts {
        if (statistics == null || statistics.isEmpty) return Parts()
        return Parts(
            tokensPerSecond = tokensPerSecond(statistics)?.let(::number),
            outputTokens = statistics.outputTokens?.takeIf { it > 0 },
            promptTokens = statistics.promptTokens?.takeIf { it > 0 },
            firstWordSeconds = statistics.firstWordSeconds?.takeIf { it >= 0 }?.let(::number),
        )
    }

    /** A whole number written the way the user's region writes it, as "1,204". */
    fun count(value: Int): String = NumberFormat.getIntegerInstance(locale).format(value.toLong())

    /**
     * A number written whole from ten up and to one decimal place below. A value that rounds up to ten is written
     * whole as well, so that "10.0" is never shown.
     */
    private fun number(value: Double): String {
        val tenths = Math.round(value * 10) / 10.0
        val places = if (tenths >= WHOLE_NUMBER_FLOOR) 0 else 1
        return NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = places
            maximumFractionDigits = places
        }.format(value)
    }

    companion object {
        /** The value from which a number is written whole. */
        private const val WHOLE_NUMBER_FLOOR = 10.0

        /**
         * How many tokens the model wrote each second; `null` when either figure is missing, or when the time is not
         * more than nothing, which no speed can be worked out from.
         */
        fun tokensPerSecond(statistics: ReplyStatistics): Double? {
            val tokens = statistics.outputTokens?.takeIf { it > 0 } ?: return null
            val seconds = statistics.generationSeconds?.takeIf { it > 0 } ?: return null
            return tokens / seconds
        }
    }
}
