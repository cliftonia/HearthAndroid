package app.hearth.domain

import app.hearth.data.CloudUsageService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * How the domain learns how much of the cloud plan is used, and where it keeps the key that lets it ask.
 *
 * The key is never kept in plain text: the live provider is given its reader and writer by the app, which seals it
 * with a key held by the phone's keystore.
 */
class CloudUsageProvider(
    /** Asks the service with the given key. */
    val fetch: suspend (String) -> CloudUsage,
    val readKey: suspend () -> String?,
    /** Keeps the key, or forgets it when given `null`. */
    val writeKey: suspend (String?) -> Unit,
) {
    companion object {
        /** The service itself, and the key where the app keeps it. The keystore is read and written off the main thread. */
        fun live(readKey: () -> String?, writeKey: (String?) -> Unit): CloudUsageProvider = live(CloudUsageService(), readKey, writeKey)

        internal fun live(service: CloudUsageService, readKey: () -> String?, writeKey: (String?) -> Unit) = CloudUsageProvider(
            fetch = { key ->
                try {
                    coroutineScope {
                        val balance = async { service.balance(key) }
                        // The week's totals are an extra: the limits are still shown when they cannot be had.
                        val week = async {
                            try {
                                service.weekUsage(key)
                            } catch (failure: CancellationException) {
                                throw failure
                            } catch (failure: Exception) {
                                null
                            }
                        }
                        CloudUsage.from(balance.await(), week.await())
                    }
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    throw CloudUsageError(cloudUsageFailure(failure))
                }
            },
            readKey = { withContext(Dispatchers.IO) { readKey() } },
            writeKey = { key -> withContext(Dispatchers.IO) { writeKey(key) } },
        )
    }
}
