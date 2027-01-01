package app.hearth.shared

import app.hearth.domain.ChatError
import app.hearth.domain.ChatModel
import app.hearth.domain.ChatTransport
import app.hearth.domain.CloudKeyVault
import app.hearth.domain.CloudProviderDataProvider
import app.hearth.domain.CloudProviderKind
import app.hearth.domain.CloudProviderStore
import app.hearth.domain.CustomProvider
import app.hearth.domain.ModelAddress
import java.io.IOException
import kotlinx.coroutines.flow.emptyFlow

/**
 * Cloud providers whose keys are held in memory, behind a keystore a test can lock, and who list the models the test
 * says. Nothing here reaches a real provider, and every key in a test is made up.
 */
internal class CloudProvidersFixture(custom: CustomProvider? = null, private val names: List<String> = listOf("model-1", "model-2")) {
    /** The keys as the phone keeps them, by provider. */
    val keys = mutableMapOf<CloudProviderKind, String>()

    /** Whether the keystore refuses to give up or take a key, as while the phone is locked. */
    var isLocked = false

    /** The custom provider as it is kept on the disk. */
    var kept: CustomProvider? = custom

    /** What every provider answers with in place of its models, when it is to fail. */
    var failure: ChatError? = null

    /** What every provider waits for before it answers; the default answers at once. */
    var answerDelay: suspend () -> Unit = {}

    /** The providers asked for their models, in order. */
    val asked = mutableListOf<CloudProviderKind>()

    val provider = CloudProviderDataProvider(
        keys = CloudKeyVault(
            readText = { kind ->
                checkUnlocked()
                keys[kind]
            },
            writeText = { kind, key ->
                checkUnlocked()
                if (key == null) keys.remove(kind) else keys[kind] = key
            },
        ),
        loadCustom = { kept },
        saveCustom = { kept = it },
        transport = { kind ->
            ChatTransport(
                fetchModels = {
                    asked += kind
                    answerDelay()
                    failure?.let { throw it }
                    names.map { ChatModel(ModelAddress.of(kind, it).id) }
                },
                streamChat = { _, _ -> emptyFlow() },
                complete = { _, _ -> "" },
            )
        },
    )
    val store = CloudProviderStore(provider)

    private fun checkUnlocked() {
        if (isLocked) throw IOException("The keystore would not open")
    }

    companion object {
        /** Made-up keys, long enough to stand for real ones. */
        const val SECRET = "sk-made-up-for-tests-0000wxyz"
        const val OTHER = "sk-made-up-for-tests-1111abcd"
    }
}
