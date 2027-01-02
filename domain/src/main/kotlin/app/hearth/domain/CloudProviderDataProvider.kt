package app.hearth.domain

import app.hearth.data.ApiKey
import app.hearth.data.CloudAddressPolicy
import app.hearth.data.FileStoreService
import app.hearth.data.hearthJson
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Where the cloud providers' keys are kept: one to a provider, sealed by the app, and nowhere else. A key is never
 * put in the settings, a file, a log, sync or an export.
 *
 * @param readText The saved key of a provider, `null` when none is saved. One that cannot be read is thrown.
 * @param writeText Keeps a provider's key, or forgets it when given `null`.
 */
class CloudKeyVault(
    private val readText: suspend (CloudProviderKind) -> String?,
    private val writeText: suspend (CloudProviderKind, String?) -> Unit,
) {
    internal suspend fun read(kind: CloudProviderKind): ApiKey? = readText(kind)?.let(ApiKey::of)

    internal suspend fun write(kind: CloudProviderKind, key: ApiKey) = writeText(kind, key.revealed)

    suspend fun remove(kind: CloudProviderKind) = writeText(kind, null)

    /** Forgets every key. Each is tried even when one before it would not go, and the first failure is thrown afterwards. */
    suspend fun removeAll() {
        var first: Exception? = null
        for (kind in CloudProviderKind.entries) {
            try {
                remove(kind)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                first = first ?: failure
            }
        }
        first?.let { throw it }
    }

    companion object {
        /**
         * The keys where the app seals them, each under its provider's name ([CloudProviderKind.raw]). The keystore is
         * read and written off the main thread.
         */
        fun live(readKey: (String) -> String?, writeKey: (String, String?) -> Unit) = CloudKeyVault(
            readText = { kind -> withContext(Dispatchers.IO) { readKey(kind.raw) } },
            writeText = { kind, key -> withContext(Dispatchers.IO) { writeKey(kind.raw, key) } },
        )

        /** Keys held in memory only, for tests and previews. */
        fun inMemory(): CloudKeyVault {
            val keys = ConcurrentHashMap<CloudProviderKind, String>()
            return CloudKeyVault(readText = { keys[it] }, writeText = { kind, key -> if (key == null) keys.remove(kind) else keys[kind] = key })
        }
    }
}

/** What the cloud providers are made of: their keys, the custom provider's name and address, and a transport for each. */
class CloudProviderDataProvider(
    val keys: CloudKeyVault,
    val loadCustom: suspend () -> CustomProvider?,
    /** Keeps the custom provider, or forgets it when given `null`. */
    val saveCustom: suspend (CustomProvider?) -> Unit,
    val transport: (CloudProviderKind) -> ChatTransport,
    /** Whom the user has agreed to have chats sent to. */
    val consent: CloudConsent = CloudConsent.inMemory(),
) {
    /**
     * Where a provider is asked, and with which key. Throws a [ChatError.Cloud], and so nothing is sent: for a key
     * that is saved but cannot be read, which is not the same as none; for a provider that is not set up; and for a
     * custom address a key may not be sent to.
     */
    suspend fun endpoint(kind: CloudProviderKind): CloudEndpoint {
        val key = try {
            keys.read(kind)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw ChatError.Cloud(CloudFailureKind.KEY_UNREADABLE)
        }
        val fixed = kind.fixedUrl
        if (fixed != null) return CloudEndpoint(fixed, key ?: throw ChatError.Cloud(CloudFailureKind.NOT_SET_UP))
        val url = loadCustom()?.url ?: throw ChatError.Cloud(CloudFailureKind.NOT_SET_UP)
        if (CloudAddressPolicy.verdict(url) == CloudAddressPolicy.Verdict.REFUSED) throw ChatError.Cloud(CloudFailureKind.ADDRESS_REFUSED)
        return CloudEndpoint(url, key)
    }

    companion object {
        private const val CUSTOM_FILE_NAME = "cloud-provider.json"

        /**
         * The real providers. The keys are read and written by the app, which seals them; the custom provider's name
         * and address, which are no secret, are kept as one JSON file in [directory].
         */
        fun live(
            directory: File,
            consent: CloudConsent,
            readKey: (String) -> String?,
            writeKey: (String, String?) -> Unit,
        ): CloudProviderDataProvider {
            val store = FileStoreService(directory)
            val transports = CloudProviderKind.entries.associateWith { kind ->
                if (kind == CloudProviderKind.ANTHROPIC) AnthropicTransport.transport() else OpenAiTransport.transport(kind)
            }
            return CloudProviderDataProvider(
                keys = CloudKeyVault.live(readKey, writeKey),
                loadCustom = { store.load(CUSTOM_FILE_NAME)?.let { runCatching { hearthJson.decodeFromString(CustomProvider.serializer(), it) }.getOrNull() } },
                saveCustom = { custom ->
                    val text = custom?.let { hearthJson.encodeToString(CustomProvider.serializer(), it) }
                    if (text == null) store.delete(CUSTOM_FILE_NAME) else store.save(text, CUSTOM_FILE_NAME)
                },
                transport = transports::getValue,
                consent = consent,
            )
        }

        /** Providers kept in memory only, all asked through one transport, for tests and previews. */
        fun inMemory(custom: CustomProvider? = null, transport: ChatTransport = ChatTransport.unavailable): CloudProviderDataProvider {
            val kept = AtomicReference(custom)
            return CloudProviderDataProvider(CloudKeyVault.inMemory(), loadCustom = { kept.get() }, saveCustom = { kept.set(it) }, transport = { transport })
        }
    }
}
