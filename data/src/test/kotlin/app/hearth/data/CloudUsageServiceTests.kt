package app.hearth.data

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test

/** The questions put to the cloud service about the plan: where they go, what they carry, and how the answers are read. */
class CloudUsageServiceTests {
    private val requests = mutableListOf<Request>()

    /** A service whose server always gives this answer, without a network, and a record of what it was asked. */
    private fun service(body: String, code: Int = 200) = CloudUsageService(
        OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build(),
    )

    @Test
    fun `the balance is asked of the cloud service itself, with the key as a bearer token`() = runBlocking {
        val answer = """{"included": {"session": {"remaining_percent": 96}}, "purchased": {"balance_usd": 2.5}, "plan": "pro"}"""
        val balance = service(answer).balance("sample-key")

        val request = requests.single()
        assertEquals("GET", request.method)
        assertEquals("https://ollama.com/api/balance", request.url.toString())
        assertEquals("Bearer sample-key", request.header("Authorization"))
        assertEquals(96.0, balance.included?.session?.remainingPercent)
        assertNull(balance.included?.weekly)
        assertEquals(2.5, balance.purchased?.balanceUsd)
    }

    @Test
    fun `the usage asked for is the last seven days`() = runBlocking {
        val usage = service("""{"range": "7d", "totals": {"request_count": 412, "input_tokens": 1800000, "output_tokens": 60000}}""").weekUsage("sample-key")

        val request = requests.single()
        assertEquals("https://ollama.com/api/usage?range=7d", request.url.toString())
        assertEquals("Bearer sample-key", request.header("Authorization"))
        assertEquals(412, usage.totals?.requestCount)
        assertEquals(1_800_000L, usage.totals?.inputTokens)
        assertNull(usage.totals?.usageUsd)
    }

    @Test
    fun `every part of an answer may be missing`() = runBlocking {
        assertEquals(CloudBalanceDto(), service("{}").balance("sample-key"))
        assertEquals(CloudUsageDto(), service("{}").weekUsage("sample-key"))
    }

    @Test
    fun `a refusal reaches the caller with its status`() = runBlocking {
        val failure = assertFailsWith<HttpError.Status> { service("""{"error": "unauthorized"}""", code = 401).balance("sample-key") }

        assertEquals(401, failure.code)
    }
}
