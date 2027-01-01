package app.hearth.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Where a chat is asked for, and the key that lets the app ask: a cloud provider's address with the user's key. */
data class ChatEndpoint(
    /** The address the service's paths are under, such as `https://api.openai.com/v1`. */
    val baseUrl: String,
    /** The key sent with every request; `null` for a service that asks for none. */
    val key: ApiKey? = null,
)

/**
 * The request for a path under the endpoint's address: a GET, or a POST when there is a [body]. The key is not put
 * in here: each service adds it as the one header it belongs in.
 *
 * Throws [CloudAddressError], and makes nothing to send, for an address [CloudAddressPolicy] refuses.
 */
internal fun ChatEndpoint.request(
    path: String,
    query: List<Pair<String, String>> = emptyList(),
    headers: Map<String, String>,
    body: String? = null,
): Request {
    val base = baseUrl.trim().toHttpUrlOrNull() ?: throw CloudAddressError()
    if (CloudAddressPolicy.verdict(base) == CloudAddressPolicy.Verdict.REFUSED) throw CloudAddressError()
    val url = connected(base).newBuilder().addPathSegments(path)
    query.forEach { (name, value) -> url.addQueryParameter(name, value) }
    val request = Request.Builder().url(url.build())
    headers.forEach { (name, value) -> request.header(name, value) }
    if (body != null) request.post(body.toRequestBody(HearthHttp.jsonMediaType))
    return request.build()
}

/**
 * The address the request is really made to. A host written as a number in an old way (`0x7f000001`, `127.1`) is
 * put as the address it was judged to be, so that it cannot be read one way when checked and another when connected to.
 */
private fun connected(base: HttpUrl): HttpUrl {
    val dotted = CloudAddressPolicy.dottedAddress(base.host) ?: return base
    return if (dotted == base.host) base else base.newBuilder().host(dotted).build()
}
