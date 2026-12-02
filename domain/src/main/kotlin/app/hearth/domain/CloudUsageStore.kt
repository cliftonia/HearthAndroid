package app.hearth.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How much of the cloud plan is used, shared by the chat's bar, the usage sheet and the settings.
 *
 * Like every store, it is changed from the main thread only. It does not know whether a key is saved until [load]
 * has looked, which the app does as it starts.
 *
 * @param now The time in milliseconds; a test may hand in a clock of its own.
 * @param log Told of failures to read the key, in words that never hold the key.
 */
class CloudUsageStore(
    private val provider: CloudUsageProvider,
    private val now: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) {
    private val usageState = MutableStateFlow<CloudUsage?>(null)
    private val hasKeyState = MutableStateFlow(false)
    private val loadingState = MutableStateFlow(false)
    private val failureState = MutableStateFlow<CloudUsageFailureKind?>(null)
    private val checkedAtState = MutableStateFlow<Long?>(null)
    private var askedAt: Long? = null

    val usage: StateFlow<CloudUsage?> = usageState.asStateFlow()

    /** Whether a key is saved on this device. The key itself is never held here. */
    val hasKey: StateFlow<Boolean> = hasKeyState.asStateFlow()
    val isLoading: StateFlow<Boolean> = loadingState.asStateFlow()

    /** Why the last asking failed, if it did. */
    val failure: StateFlow<CloudUsageFailureKind?> = failureState.asStateFlow()

    /** When the service last answered, in milliseconds since 1970. */
    val checkedAt: StateFlow<Long?> = checkedAtState.asStateFlow()

    /** Looks whether a key is saved, once, when the app starts. */
    suspend fun load() {
        hasKeyState.value = readKeyQuietly() != null
    }

    /**
     * Asks the service how much is used. An asking soon after the last one is skipped; one the user made themselves
     * has a shorter wait. Without a key nothing is asked.
     */
    suspend fun refresh(byUser: Boolean = false) {
        if (loadingState.value) return
        val rest = if (byUser) SHORT_REST_MILLIS else REST_MILLIS
        if (askedAt?.let { now() - it < rest } == true) return
        // Marked as asking before the key is read, so that a second asking meanwhile is not also sent.
        loadingState.value = true
        try {
            val key = readKeyQuietly()
            if (key == null) {
                hasKeyState.value = false
                usageState.value = null
                failureState.value = CloudUsageFailureKind.NO_KEY
                return
            }
            hasKeyState.value = true
            askedAt = now()
            usageState.value = provider.fetch(key)
            failureState.value = null
            checkedAtState.value = now()
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            failureState.value = cloudUsageFailure(failure)
        } finally {
            loadingState.value = false
        }
    }

    /**
     * Keeps the key on this device, trimmed, and forgets what was learned with any earlier one. An empty key is not
     * kept. A failure to keep it is thrown.
     */
    suspend fun saveKey(key: String) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return
        provider.writeKey(trimmed)
        hasKeyState.value = true
        forget()
    }

    /** Forgets the key and everything learned with it. A failure to forget it is thrown. */
    suspend fun removeKey() {
        provider.writeKey(null)
        hasKeyState.value = false
        forget()
    }

    private fun forget() {
        usageState.value = null
        failureState.value = null
        checkedAtState.value = null
        askedAt = null
    }

    /** The saved key; `null` when there is none, it is empty, or it cannot be read. */
    private suspend fun readKeyQuietly(): String? = try {
        provider.readKey()?.takeIf { it.isNotEmpty() }
    } catch (failure: CancellationException) {
        throw failure
    } catch (failure: Exception) {
        log("Reading the cloud usage key failed: ${failure.javaClass.simpleName}")
        null
    }

    companion object {
        /** The service allows few askings a minute, so it is asked no more often than this unless the user asks. */
        const val REST_MILLIS = 60_000L

        /** Even the user's own asking waits this long, since each asking is two requests. */
        const val SHORT_REST_MILLIS = 15_000L
    }
}
