package app.hearth.domain

/**
 * At most [limit] characters of the text, as `take` counts them, but never ending halfway through a character: where
 * the cut would fall between the two halves of a surrogate pair (an emoji, or any character beyond the basic plane),
 * it falls before the pair instead, so the result may be one shorter than [limit].
 *
 * Every limit on text the user or a model wrote is applied with this. Limits count characters as each platform sees
 * them: here UTF-16 units, on iOS whole characters, so the two may cut the same text at different places.
 */
fun String.clipped(limit: Int): String {
    if (length <= limit) return this
    if (limit <= 0) return ""
    val end = if (this[limit - 1].isHighSurrogate() && this[limit].isLowSurrogate()) limit - 1 else limit
    return substring(0, end)
}

/**
 * At most the first [limit] whole characters (code points) of the text, so that one that takes two UTF-16 units
 * counts once and is never cut in half: what iOS's `unicodeScalars.prefix` gives.
 */
fun String.firstCodePoints(limit: Int): String {
    // A text has at most as many characters as UTF-16 units, so one no longer than the limit is passed without being counted.
    if (length <= limit || codePointCount(0, length) <= limit) return this
    return substring(0, offsetByCodePoints(0, limit))
}
