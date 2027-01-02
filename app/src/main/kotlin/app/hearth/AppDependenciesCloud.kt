package app.hearth

import android.app.Application
import android.util.Log
import app.hearth.domain.CloudProviderDataProvider
import app.hearth.domain.CloudProviderStore
import app.hearth.integrations.CloudProviderKeyVault
import app.hearth.integrations.cloudConsent

// The cloud providers the user has given keys for, as the app itself is made with them.

private const val CLOUD_PROVIDERS_TAG = "CloudProviders"

/**
 * The cloud providers themselves: each key sealed by the phone's keystore, and the custom provider's name and address
 * in the app's files. What is logged names a provider and never a key.
 */
internal fun cloudProviders(application: Application): CloudProviderDataProvider {
    val vault = CloudProviderKeyVault(application)
    return CloudProviderDataProvider.live(application.filesDir, cloudConsent(application), readKey = vault::read, writeKey = vault::write)
}

/** The store of the cloud providers, which is read with the settings as the app starts. */
internal fun cloudProviderStore(provider: CloudProviderDataProvider) = CloudProviderStore(provider, log = { Log.w(CLOUD_PROVIDERS_TAG, it) })
