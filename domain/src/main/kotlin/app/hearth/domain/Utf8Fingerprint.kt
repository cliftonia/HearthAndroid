package app.hearth.domain

/**
 * FNV-1a over a text's UTF-8, worked a character at a time, so that a text of millions of characters is not written
 * out a second time as bytes only to be counted through. It comes to what the bytes of `toByteArray(UTF_8)` come to:
 * half of a surrogate pair on its own is the question mark it is written out as.
 */
internal object Utf8Fingerprint {
    private val offset = 0xcbf29ce484222325uL.toLong()
    private const val PRIME = 0x100000001b3L
    private const val TWO_BYTES_FROM = 0x80
    private const val THREE_BYTES_FROM = 0x800
    private const val FOUR_BYTES_FROM = 0x10000
    private const val SIX_BITS = 0x3F
    private const val CONTINUATION = 0x80

    fun of(text: String): Long {
        var hash = offset
        var place = 0
        while (place < text.length) {
            val read = text.codePointAt(place)
            place += Character.charCount(read)
            val point = if (read in Char.MIN_SURROGATE.code..Char.MAX_SURROGATE.code) '?'.code else read
            hash = when {
                point < TWO_BYTES_FROM -> mixed(hash, point)
                point < THREE_BYTES_FROM -> mixed(mixed(hash, 0xC0 or (point shr 6)), continuation(point, 0))
                point < FOUR_BYTES_FROM -> mixed(mixed(mixed(hash, 0xE0 or (point shr 12)), continuation(point, 6)), continuation(point, 0))
                else -> {
                    val lead = mixed(mixed(hash, 0xF0 or (point shr 18)), continuation(point, 12))
                    mixed(mixed(lead, continuation(point, 6)), continuation(point, 0))
                }
            }
        }
        return hash
    }

    private fun continuation(point: Int, shift: Int): Int = CONTINUATION or ((point shr shift) and SIX_BITS)

    private fun mixed(hash: Long, byte: Int): Long = (hash xor byte.toLong()) * PRIME
}
