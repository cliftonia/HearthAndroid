package app.hearth.data

/**
 * A key that lets the app ask a service on the user's behalf.
 *
 * It is a type of its own so that it cannot be written out by accident: put into a string, a log or a data class's
 * own description it shows nothing of itself. The key is read only through [revealed], where a request is made.
 */
class ApiKey private constructor(
    /** The key itself. Read only where it is put into the one header that carries it. */
    val revealed: String,
) {
    /**
     * The last characters of the key, to tell one saved key from another; empty for a key so short that they would
     * be too large a part of it to show.
     */
    val hint: String get() = if (revealed.length >= MINIMUM_HINTED_LENGTH) revealed.takeLast(HINT_LENGTH) else ""

    /** The text with every copy of the key taken out, as a service's complaint may repeat the key it was given. */
    fun scrubbing(text: String): String = text.replace(revealed, "…")

    override fun toString(): String = "ApiKey(hidden)"

    override fun equals(other: Any?): Boolean = other is ApiKey && other.revealed == revealed

    override fun hashCode(): Int = revealed.hashCode()

    companion object {
        private const val MINIMUM_HINTED_LENGTH = 20
        private const val HINT_LENGTH = 4

        /**
         * The key in what was typed or pasted, without the space around it; `null` when nothing is left, or when it
         * holds anything but printable ASCII, which no header may carry and no key has.
         */
        fun of(text: String): ApiKey? {
            val trimmed = text.trim()
            if (trimmed.isEmpty() || trimmed.any { it.code !in 0x21..0x7E }) return null
            return ApiKey(trimmed)
        }
    }
}
