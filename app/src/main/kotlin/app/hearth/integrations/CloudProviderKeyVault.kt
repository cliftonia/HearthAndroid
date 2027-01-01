package app.hearth.integrations

import android.content.Context

/**
 * Keeps the cloud providers' keys sealed on this device, one to a provider, as [SealedVault] seals each: under a key
 * of its own in the phone's keystore, apart from the hub's token and the key for asking about the cloud plan.
 *
 * A provider is named as it is in a model's identifier. Nothing here logs a key, and none is ever synced.
 */
class CloudProviderKeyVault(private val context: Context) {
    /** The key kept for a provider; `null` when none is. A key that can no longer be opened is thrown. */
    fun read(provider: String): String? = vault(provider).read()

    /** Keeps a provider's key, replacing any kept before, or forgets it with `null`. */
    fun write(provider: String, key: String?) = vault(provider).write(key)

    private fun vault(provider: String) =
        SealedVault(context, preferencesName = "cloudProviders", entryName = "sealedKey.$provider", keyAlias = "hearth.cloudProvider.$provider")
}
