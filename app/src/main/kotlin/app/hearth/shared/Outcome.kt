package app.hearth.shared

/**
 * How something asked for from a page stands: at rest, being done, or how the last one ended. One type for every
 * such thing, so that each is said beneath its row in the same way.
 */
sealed interface Outcome<out S, out F> {
    data object Idle : Outcome<Nothing, Nothing>

    /** It is being done, which is when its row is not to be used. */
    data object Checking : Outcome<Nothing, Nothing>

    data class Succeeded<S>(val value: S) : Outcome<S, Nothing>

    data class Failed<F>(val reason: F) : Outcome<Nothing, F>
}
