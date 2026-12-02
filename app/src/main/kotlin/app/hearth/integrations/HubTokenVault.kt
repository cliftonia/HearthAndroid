package app.hearth.integrations

import android.content.Context

/**
 * Keeps the hub's access token sealed on this device, as [SealedVault] seals it: under a key of its own in the
 * phone's keystore.
 *
 * Nothing here logs the token, and it is never synced.
 */
class HubTokenVault(context: Context) {
    private val vault = SealedVault(context, preferencesName = "sync", entryName = "sealedHubToken", keyAlias = "hearth.hubToken")

    /** The token; `null` when none is kept. A token that can no longer be opened, as after the key was lost, is thrown. */
    fun read(): String? = vault.read()

    /** Keeps the token, replacing any kept before, or forgets it and its key with `null`. */
    fun write(token: String?) = vault.write(token)
}
