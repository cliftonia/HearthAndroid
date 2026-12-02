package app.hearth.integrations

import android.content.Context

/**
 * Keeps the key that lets the app ask about the cloud plan sealed on this device, as [SealedVault] seals it: under a
 * key of its own in the phone's keystore, apart from the hub's token.
 *
 * Nothing here logs the key, and it is never synced.
 */
class CloudKeyVault(context: Context) {
    private val vault = SealedVault(context, preferencesName = "cloud", entryName = "sealedUsageKey", keyAlias = "hearth.cloudUsageKey")

    /** The key; `null` when none is kept. A key that can no longer be opened is thrown. */
    fun read(): String? = vault.read()

    /** Keeps the key, replacing any kept before, or forgets it with `null`. */
    fun write(key: String?) = vault.write(key)
}
