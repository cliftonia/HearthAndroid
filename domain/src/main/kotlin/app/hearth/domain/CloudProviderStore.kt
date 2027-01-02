package app.hearth.domain

import app.hearth.data.ApiKey
import app.hearth.data.CloudAddressPolicy
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is known of one cloud provider. The key itself is never held here. */
data class CloudProviderStatus(
    /** The last characters of the saved key, empty for a short one; `null` when no key is saved or it cannot be read. */
    val keyHint: String? = null,
    val models: List<ChatModel> = emptyList(),
    /** Why the provider could not be used when it was last asked, or why its key could not be read. */
    val failure: ChatError? = null,
    val isLoading: Boolean = false,
    /** Whether the provider has listed its models since its key or address was last changed. */
    val hasAnswered: Boolean = false,
)

/**
 * The cloud providers the user has set up, and the models each one lists.
 *
 * Like every store, it is changed from the main thread only. It knows of no key until [load] has looked, which the
 * app does as it starts.
 *
 * @param log Told of failures, in words that hold only a provider's name: never a key, nor what a provider said of one.
 */
class CloudProviderStore(private val provider: CloudProviderDataProvider, private val log: (String) -> Unit = {}) {
    private val statusState = MutableStateFlow(CloudProviderKind.entries.associateWith { CloudProviderStatus() })
    private val customState = MutableStateFlow<CustomProvider?>(null)

    /** Counts the changes to each provider's key and address, so that an answer to an asking made before one is dropped. */
    private val changeCounts = mutableMapOf<CloudProviderKind, Int>()

    /** Told after anything known of a provider has changed. The list of models to chat with follows it (`ModelStore`). */
    internal var onChange: () -> Unit = {}

    val statuses: StateFlow<Map<CloudProviderKind, CloudProviderStatus>> = statusState.asStateFlow()

    /** The custom provider's name and address; `null` while it is not set up. */
    val custom: StateFlow<CustomProvider?> = customState.asStateFlow()

    /** Every provider's models, in the providers' order. */
    val models: List<ChatModel> get() = CloudProviderKind.entries.flatMap { status(it).models }

    fun status(kind: CloudProviderKind): CloudProviderStatus = statusState.value[kind] ?: CloudProviderStatus()

    /** Whether a provider can be asked: the custom one once it has an address, the others once they have a key. */
    fun isSetUp(kind: CloudProviderKind): Boolean = isSetUp(kind, status(kind), customState.value)

    /** Reads the custom provider and looks which keys are saved, once, when the app starts. */
    suspend fun load() {
        customState.value = provider.loadCustom()
        rereadKeys()
    }

    /**
     * Looks again which keys are saved, as when the app comes back to the front: a key the keystore would not give up
     * before may be readable now. A key that cannot be read is an error for its provider, not no key. Whether anything
     * changed.
     */
    suspend fun rereadKeys(): Boolean {
        var isChanged = false
        for (kind in CloudProviderKind.entries) {
            val asking = changeCounts[kind] ?: 0
            try {
                val hint = provider.keys.read(kind)?.hint
                // A key saved or removed while this one was being read is the one that stands, not what was read.
                if (asking != (changeCounts[kind] ?: 0)) continue
                val before = status(kind)
                val wasUnreadable = before.failure == UNREADABLE
                isChanged = isChanged || wasUnreadable || (hint == null) != (before.keyHint == null)
                update(kind) { it.copy(keyHint = hint, failure = if (wasUnreadable) null else it.failure) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                log("Reading a cloud provider's key failed: ${kind.raw}")
                if (asking == (changeCounts[kind] ?: 0)) update(kind) { it.copy(failure = UNREADABLE) }
            }
        }
        return isChanged
    }

    /** Who must be agreed to before the model is sent anything; `null` when nobody must, or they have been already. */
    fun consentNeeded(model: ChatModel): CloudRecipientKind? = CloudRecipientKind.of(model)?.takeUnless(provider.consent::isGiven)

    /** The user agrees to have chats sent to the recipient, until its key is removed or everything is erased. */
    fun allow(recipient: CloudRecipientKind) = provider.consent.give(recipient)

    /** Asks every provider that is set up for its models, all at once. With [onlyMissing], only those that have not answered yet. */
    suspend fun refresh(onlyMissing: Boolean = false) = coroutineScope {
        CloudProviderKind.entries
            .filter { isSetUp(it) && !(onlyMissing && status(it).hasAnswered) }
            .forEach { kind -> launch { refresh(kind) } }
    }

    /**
     * Asks one provider for its models. A failure is kept for the provider beside the models it listed before. An
     * answer that arrives after the key or the address was changed is about one no longer kept, and is dropped.
     */
    suspend fun refresh(kind: CloudProviderKind) {
        if (!isSetUp(kind)) return
        val asking = changeCounts[kind] ?: 0
        update(kind) { it.copy(isLoading = true) }
        val answer = try {
            Result.success(provider.transport(kind).fetchModels(provider.endpoint(kind)))
        } catch (cancelled: CancellationException) {
            if (asking == (changeCounts[kind] ?: 0)) update(kind) { it.copy(isLoading = false) }
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
        if (asking != (changeCounts[kind] ?: 0)) return
        answer.fold(
            onSuccess = { models -> update(kind) { it.copy(models = models, failure = null, isLoading = false, hasAnswered = true) } },
            onFailure = { failure ->
                log("Asking a cloud provider for its models failed: ${kind.raw}")
                update(kind) { it.copy(failure = failure as? ChatError ?: ChatError.Cloud(CloudFailureKind.UNREACHABLE), isLoading = false) }
            },
        )
    }

    /** Keeps a provider's key, trimmed, in place of any kept before, and forgets what was learned with the earlier one. */
    suspend fun saveKey(text: String, kind: CloudProviderKind) {
        val key = ApiKey.of(text) ?: throw CloudProviderError(CloudProviderError.Kind.INVALID_KEY)
        provider.keys.write(kind, key)
        forget(kind)
        update(kind) { it.copy(keyHint = key.hint) }
    }

    /** Forgets a provider's key, and its models with it. */
    suspend fun removeKey(kind: CloudProviderKind) {
        provider.keys.remove(kind)
        provider.consent.withdraw(CloudRecipientKind.Provider(kind))
        forget(kind)
    }

    /**
     * Keeps the custom provider's name and address, with a key if one was typed. All of it is checked before any of
     * it is kept, so that it is saved together or not at all.
     *
     * A key is saved for one address: when the scheme, the host or the port changes, or the provider is set up anew,
     * the saved key is forgotten, so that it is never sent somewhere it was not typed for.
     */
    suspend fun saveCustom(name: String, address: String, key: String? = null) {
        val candidate = CustomProvider(name.trim(), address.trim())
        val typed = key?.let { ApiKey.of(it) ?: throw CloudProviderError(CloudProviderError.Kind.INVALID_KEY) }
        if (candidate.name.isEmpty()) throw CloudProviderError(CloudProviderError.Kind.MISSING_NAME)
        val url = candidate.url ?: throw CloudProviderError(CloudProviderError.Kind.INVALID_ADDRESS)
        if (CloudAddressPolicy.verdict(url) == CloudAddressPolicy.Verdict.REFUSED) throw CloudProviderError(CloudProviderError.Kind.ADDRESS_REFUSED)
        var hint = status(CloudProviderKind.CUSTOM).keyHint
        val standing = customState.value
        val isMoved = origin(standing?.url) != origin(url)
        // The key as it stands, to put back if the address cannot be kept. One found with no provider beside it is not put back.
        val earlier = if ((isMoved || typed != null) && standing != null) readableCustomKey() else null
        if (isMoved) {
            provider.keys.remove(CloudProviderKind.CUSTOM)
            // What was agreed to was the old address.
            provider.consent.withdraw(CloudRecipientKind.Provider(CloudProviderKind.CUSTOM))
            hint = null
            update(CloudProviderKind.CUSTOM) { it.copy(keyHint = null) }
        }
        try {
            if (typed != null) {
                provider.keys.write(CloudProviderKind.CUSTOM, typed)
                hint = typed.hint
            }
            provider.saveCustom(candidate)
        } catch (failure: Exception) {
            // Saved together or not at all: the key goes back to what it was beside the address that still stands.
            if (isMoved || typed != null) restoreCustomKey(earlier)
            throw failure
        }
        customState.value = candidate
        forget(CloudProviderKind.CUSTOM)
        update(CloudProviderKind.CUSTOM) { it.copy(keyHint = hint) }
    }

    /** Forgets the custom provider: its name, its address and its key. */
    suspend fun removeCustom() {
        provider.keys.remove(CloudProviderKind.CUSTOM)
        update(CloudProviderKind.CUSTOM) { it.copy(keyHint = null) }
        provider.saveCustom(null)
        provider.consent.withdraw(CloudRecipientKind.Provider(CloudProviderKind.CUSTOM))
        customState.value = null
        forget(CloudProviderKind.CUSTOM)
    }

    /**
     * Forgets every key and the custom provider, as erasing everything does. The keys go first, and whatever can be
     * forgotten is: the first thing that would not go is thrown afterwards, with what is still kept shown as it stands.
     */
    suspend fun reset() {
        var first: Exception? = null
        provider.consent.withdrawAll()
        try {
            provider.keys.removeAll()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            first = failure
        }
        try {
            provider.saveCustom(null)
            customState.value = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            first = first ?: failure
        }
        CloudProviderKind.entries.forEach(::forget)
        val failure = first ?: return
        // A key that would not go is still there, and is not said to be gone.
        rereadKeys()
        throw failure
    }

    /** The custom provider's key if it can be read. One that cannot is not worth putting back, and must not stop a new one being saved. */
    private suspend fun readableCustomKey(): ApiKey? = try {
        provider.keys.read(CloudProviderKind.CUSTOM)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /** Puts the custom provider's key back as it was, or forgets it with `null`. A failure here is logged, and the first one is what is thrown. */
    private suspend fun restoreCustomKey(earlier: ApiKey?) {
        val kind = CloudProviderKind.CUSTOM
        val hint = try {
            withContext(NonCancellable) { if (earlier == null) provider.keys.remove(kind) else provider.keys.write(kind, earlier) }
            earlier?.hint
        } catch (_: Exception) {
            log("Putting a cloud provider's key back failed: ${kind.raw}")
            null
        }
        update(kind) { it.copy(keyHint = hint) }
    }

    /** An asking still under way was made with what is now gone: it no longer counts, and its answer is dropped. */
    private fun forget(kind: CloudProviderKind) {
        changeCounts[kind] = (changeCounts[kind] ?: 0) + 1
        update(kind) { CloudProviderStatus() }
    }

    private fun update(kind: CloudProviderKind, change: (CloudProviderStatus) -> CloudProviderStatus) {
        val before = statusState.value
        val after = before + (kind to change(before[kind] ?: CloudProviderStatus()))
        if (after == before) return
        statusState.value = after
        onChange()
    }

    companion object {
        private val UNREADABLE = ChatError.Cloud(CloudFailureKind.KEY_UNREADABLE)

        /** Whether a provider can be asked, from what is known of it, for a screen that follows [statuses] and [custom] as they change. */
        fun isSetUp(kind: CloudProviderKind, status: CloudProviderStatus?, custom: CustomProvider?): Boolean =
            if (kind == CloudProviderKind.CUSTOM) custom != null else status?.keyHint != null

        /** Whether an address is plain HTTP on the user's own network: allowed, and warned of where it is typed. */
        fun isPlain(address: String): Boolean =
            CustomProvider("", address).url?.let { CloudAddressPolicy.verdict(it) == CloudAddressPolicy.Verdict.PLAIN_LOCAL } ?: false

        /** The scheme, host and port of an address: what a key is saved for. `null` for none, or one that cannot be read. */
        private fun origin(url: String?): Triple<String?, String?, Int>? =
            url?.let { runCatching { URI(it) }.getOrNull() }?.let { Triple(it.scheme?.lowercase(), it.host?.lowercase(), it.port) }
    }
}
