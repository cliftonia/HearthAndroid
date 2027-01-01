package app.hearth.data

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import okhttp3.CookieJar
import org.junit.Test

/** Which addresses a key may be sent to, how a key keeps itself from being written out, and how a line of a stream is read. */
class CloudAddressPolicyTests {
    private fun verdicts(vararg addresses: String) = addresses.associateWith(CloudAddressPolicy::verdict)

    private fun assertAll(verdict: CloudAddressPolicy.Verdict, vararg addresses: String) =
        assertEquals(addresses.associateWith { verdict }, verdicts(*addresses))

    @Test
    fun `HTTPS is allowed to anywhere`() = assertAll(
        CloudAddressPolicy.Verdict.SECURE,
        "https://api.example.com/v1", "https://203.0.113.9/v1", "HTTPS://Example.com", "https://my-server.local:8080/v1",
    )

    @Test
    fun `plain HTTP is allowed, with a warning, to this device and the user's own network`() = assertAll(
        CloudAddressPolicy.Verdict.PLAIN_LOCAL,
        "http://localhost:11434/v1", "http://127.0.0.1:8080", "http://[::1]:8080/v1", "http://10.0.0.5/v1", "http://172.16.4.2/v1",
        "http://192.168.1.20:1234/v1", "http://169.254.10.1/v1", "http://100.64.0.1:8000/v1", "http://[fd7a:115c:a1e0::1]/v1",
        "http://[fe80::1]/v1", "http://my-mac.local:1234/v1", "http://server.tail1234.ts.net/v1", "http://my-server:8000/v1",
        "http://0x7f000001/v1", "http://127.1/v1", "http://[::ffff:192.168.1.20]/v1", "http://100.127.255.254/v1",
    )

    @Test
    fun `plain HTTP to anywhere else, and every other kind of address, is refused`() = assertAll(
        CloudAddressPolicy.Verdict.REFUSED,
        "http://api.example.com/v1", "http://8.8.8.8/v1", "http://172.32.0.1/v1", "http://100.128.0.1/v1", "http://[2606:4700::1111]/v1",
        "http://134744072/v1", "http://example.com.evil.net/v1", "http://notlocal.example/v1", "ftp://localhost/v1", "ws://localhost/v1",
        "https://user:secret@example.com/v1", "http://user@localhost/v1", "file:///etc/hosts", "", "not an address",
    )

    @Test
    fun `plain HTTP is refused to an address that is merely not out on the internet`() = assertAll(
        CloudAddressPolicy.Verdict.REFUSED,
        // 6to4 and Teredo tunnels, and the reserved, benchmarking and "this network" ranges.
        "http://[2002:c0a8:114::1]/v1", "http://[2001:0:4136:e378::1]/v1", "http://240.0.0.1/v1", "http://198.18.0.1/v1", "http://0.0.0.0/v1",
        "http://0.1.2.3/v1", "http://198.19.255.254/v1", "http://255.255.255.255/v1", "http://[::ffff:198.18.0.1]/v1", "http://[::]/v1",
    )

    @Test
    fun `an address out on the internet is refused however its number is written`() = assertAll(
        CloudAddressPolicy.Verdict.REFUSED,
        "http://0x08080808/v1", "http://0x8.0x8.0x8.0x8/v1", "http://010.010.010.010/v1", "http://8.8.2056/v1", "http://8.526344/v1",
        "http://[::ffff:8.8.8.8]/v1", "http://[::ffff:808:808]/v1", "http://[64:ff9b::808:808]/v1",
    )

    @Test
    fun `plain HTTP is refused to a name that only looks as if it were on the user's network`() = assertAll(
        CloudAddressPolicy.Verdict.REFUSED,
        "http://nas.lan/v1", "http://box.home.arpa/v1", "http://dev.localhost/v1", "http://db.internal/v1",
    )

    @Test
    fun `a number written in an old way is read as the address it stands for, and a name is not a number`() {
        assertEquals("127.0.0.1", CloudAddressPolicy.dottedAddress("0x7f000001"))
        assertEquals("127.0.0.1", CloudAddressPolicy.dottedAddress("127.1"))
        assertEquals("8.8.8.8", CloudAddressPolicy.dottedAddress("010.010.010.010"))
        assertEquals("8.8.8.8", CloudAddressPolicy.dottedAddress("134744072"))
        assertEquals("8.8.8.8", CloudAddressPolicy.dottedAddress("8.8.2056"))
        assertEquals("10.1.1.1", CloudAddressPolicy.dottedAddress("012.1.1.1"))
        assertNull(CloudAddressPolicy.dottedAddress("my-server"))
        assertNull(CloudAddressPolicy.dottedAddress("1.2.3.4.5"))
        assertNull(CloudAddressPolicy.dottedAddress("256.1.1.1"))
        assertNull(CloudAddressPolicy.dottedAddress("4294967296"))
        assertNull(CloudAddressPolicy.dottedAddress("1..2"))
    }

    @Test
    fun `a request goes to the address that was judged, not to another reading of the same number`() {
        val octal = ChatEndpoint("http://012.1.1.1:8080/v1").request("models", headers = emptyMap())
        val hexadecimal = ChatEndpoint("http://0x7f000001/v1").request("models", headers = emptyMap())
        val named = ChatEndpoint("http://my-server:8000/v1/").request("models", headers = emptyMap())

        assertEquals("http://10.1.1.1:8080/v1/models", octal.url.toString())
        assertEquals("http://127.0.0.1/v1/models", hexadecimal.url.toString())
        assertEquals("http://my-server:8000/v1/models", named.url.toString())
    }

    @Test
    fun `a key shows nothing of itself however it is written out`() {
        data class Holder(val key: ApiKey?, val name: String = "holder")
        val secret = "sk-made-up-for-tests-0000wxyz"
        val key = assertNotNull(ApiKey.of("  $secret\n"))
        val holder = Holder(key)

        val writings = listOf(
            key.toString(), "$key", holder.toString(), "$holder", listOf(key).toString(), mapOf("key" to key).toString(),
            ChatEndpoint("https://example.com/v1", key).toString(), IllegalStateException("Failed with $key").toString(),
        )

        assertTrue(writings.none { secret in it || "wxyz" in it })
        assertEquals(secret, key.revealed)
        assertEquals("wxyz", key.hint)
        assertEquals("Incorrect key … given", key.scrubbing("Incorrect key $secret given"))
        assertEquals(key, ApiKey.of(secret))
    }

    @Test
    fun `a short key shows none of its characters, and an empty or broken one is no key`() {
        assertEquals("", ApiKey.of("short-key")?.hint)
        // Four characters of fewer than twenty would be too large a part of the key to show.
        assertEquals("", ApiKey.of("sk-0123456789abcdef")?.hint)
        assertEquals("defg", ApiKey.of("sk-0123456789abcdefg")?.hint)
        // No header carries anything but printable ASCII, and no key has it.
        val broken = listOf(
            "sk-ключ-0000-made-up-wxyz", "sk-made-up\u00A00000wxyz", "sk-made-up-😀-0000wxyz", "   ", "", "two words", "line\nbreak", "tab\there",
        )
        assertEquals(broken.map { null }, broken.map(ApiKey::of))
    }

    @Test
    fun `a line of a stream is its data, the end, or nothing to read`() {
        assertEquals(ServerSentLine.Data("""{"a":1}"""), ServerSentLine.of("""data: {"a":1}"""))
        assertEquals(ServerSentLine.Data("""{"a":1}"""), ServerSentLine.of("""data:{"a":1}"""))
        assertEquals(ServerSentLine.Done, ServerSentLine.of("data: [DONE]"))
        val skipped = listOf(": keep-alive", "event: message_start", "data:", "retry: 1000", "")
        assertEquals(skipped.map { ServerSentLine.Skipped }, skipped.map(ServerSentLine::of))
    }

    @Test
    fun `the client that carries a key follows no redirect, and keeps neither a cache nor cookies`() {
        val client = CloudHttp.client

        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertNull(client.cache)
        assertSame(CookieJar.NO_COOKIES, client.cookieJar)
        // The shorter wait for a list of models keeps every one of those settings.
        val quick = CloudHttp.quick(client)
        assertFalse(quick.followRedirects || quick.followSslRedirects)
        assertNull(quick.cache)
        assertSame(CookieJar.NO_COOKIES, quick.cookieJar)
    }

    @Test
    fun `nothing is made to send to an address that is refused`() {
        val refused = listOf("http://api.example.com/v1", "https://user:secret@example.com/v1", "ftp://localhost/v1", "")

        refused.forEach { address ->
            assertFailsWith<CloudAddressError> { ChatEndpoint(address).request("models", headers = emptyMap()) }
        }
    }

    private fun <T : Any> assertNotNull(value: T?): T = kotlin.test.assertNotNull(value)
}
