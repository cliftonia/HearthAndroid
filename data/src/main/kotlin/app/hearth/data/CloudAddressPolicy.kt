package app.hearth.data

import java.io.IOException
import java.net.InetAddress
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** An address nothing may be sent to: plain HTTP out on the internet, or no web address at all. */
class CloudAddressError : IOException("The address is refused")

/**
 * Decides which addresses the app may talk to: the user's own servers, and where a cloud provider's key is sent.
 *
 * HTTPS goes anywhere. Plain HTTP goes only to this device and the user's own network, where nothing else carries
 * the request: loopback, private, link-local and carrier-shared addresses, a machine's one-word name, and names
 * ending in `.local` or `.ts.net`. An address is taken for one of those only when it lies in a range named here:
 * one that is merely not out on the internet, such as a reserved or a tunnelled one, is refused.
 */
object CloudAddressPolicy {
    /** What is made of an address. */
    enum class Verdict { SECURE, PLAIN_LOCAL, REFUSED }

    private val localSuffixes = listOf(".local", ".ts.net")

    /** The ranges of this device and the user's own network: loopback, private, link-local, carrier-shared and unique local. */
    private val localRanges = listOf(
        "127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "::1/128", "fe80::/10", "fc00::/7",
    ).map { range -> InetAddress.getByName(range.substringBefore('/')).address to range.substringAfter('/').toInt() }

    /** How many bytes an IPv6 address has before the IPv4 address it carries, and how many of those are zero. */
    private const val MAPPED_PREFIX_SIZE = 12
    private const val MAPPED_ZERO_SIZE = 10

    /** The verdict on an address still held as text. One that is no web address, or names a user, is refused. */
    fun verdict(address: String): Verdict {
        val url = address.trim().toHttpUrlOrNull() ?: return Verdict.REFUSED
        return verdict(url)
    }

    internal fun verdict(url: HttpUrl): Verdict {
        if (url.host.isEmpty() || url.username.isNotEmpty() || url.password.isNotEmpty()) return Verdict.REFUSED
        if (url.isHttps) return Verdict.SECURE
        return if (isLocal(url.host.lowercase())) Verdict.PLAIN_LOCAL else Verdict.REFUSED
    }

    /** Whether a host is on this device or the user's own network, by its form alone. */
    internal fun isLocal(host: String): Boolean {
        val bare = host.trim('[', ']')
        if (bare.contains(':')) {
            // An IPv6 address, judged by its bytes, so that an IPv4 address carried inside one is judged as itself.
            val bytes = runCatching { InetAddress.getByName(bare).address }.getOrNull() ?: return false
            return isInLocalRange(carriedAddress(bytes) ?: bytes)
        }
        // Whatever a system may read as a number is judged as the address it stands for, in every way one can be
        // written: `0x08080808`, `010.0.0.1` and `134744072` are addresses out on the internet, not names.
        numericAddress(bare)?.let { return isInLocalRange(it) }
        // A name of one word, such as a machine's own, is found only by the local network.
        val isOneWord = !bare.contains('.') && bare.any { it.isLetter() }
        return isOneWord || localSuffixes.any { bare.endsWith(it) }
    }

    /** Whether an address, as its bytes, lies in one of the ranges of this device and the user's own network. */
    private fun isInLocalRange(bytes: ByteArray): Boolean = localRanges.any { (start, bitCount) ->
        start.size == bytes.size && (0 until bitCount).all { bit ->
            val mask = 0x80 shr (bit % 8)
            (bytes[bit / 8].toInt() and mask) == (start[bit / 8].toInt() and mask)
        }
    }

    /** The IPv4 address an IPv6 address carries in the mapped form, `::ffff:a.b.c.d`; `null` for any other address. */
    private fun carriedAddress(bytes: ByteArray): ByteArray? {
        val isMapped = bytes.size == MAPPED_PREFIX_SIZE + 4 &&
            bytes.take(MAPPED_ZERO_SIZE).all { it.toInt() == 0 } &&
            bytes.slice(MAPPED_ZERO_SIZE until MAPPED_PREFIX_SIZE).all { it.toInt() and 0xFF == 0xFF }
        return if (isMapped) bytes.copyOfRange(MAPPED_PREFIX_SIZE, bytes.size) else null
    }

    /**
     * The four bytes a host stands for when it is an IPv4 address written as a number in any of the old ways:
     * one to four parts, each decimal, octal with a leading `0` or hexadecimal with `0x`, the last part filling the
     * bytes that are left. `null` for a name.
     */
    internal fun numericAddress(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size !in 1..4) return null
        val numbers = parts.map { number(it) ?: return null }
        val leading = numbers.dropLast(1)
        val room = 4 - leading.size
        if (leading.any { it > 0xFF } || numbers.last() >= (1L shl (8 * room))) return null
        val value = leading.foldIndexed(numbers.last()) { index, sum, part -> sum or (part shl (8 * (3 - index))) }
        return ByteArray(4) { index -> (value shr (8 * (3 - index)) and 0xFF).toByte() }
    }

    /** The same address as it is ordinarily written, such as `127.0.0.1`; `null` for a name. */
    internal fun dottedAddress(host: String): String? = numericAddress(host)?.joinToString(".") { (it.toInt() and 0xFF).toString() }

    private fun number(part: String): Long? {
        val lower = part.lowercase()
        val (digits, radix) = when {
            lower.startsWith("0x") -> lower.drop(2) to 16
            lower.length > 1 && lower.startsWith("0") -> lower.drop(1) to 8
            else -> lower to 10
        }
        // Longer than any four bytes could be written, in any base.
        if (digits.isEmpty() || digits.length > 12) return null
        return digits.toLongOrNull(radix)?.takeIf { it >= 0 }
    }
}
