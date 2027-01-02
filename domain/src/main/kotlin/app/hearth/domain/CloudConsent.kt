package app.hearth.domain

import java.util.concurrent.atomic.AtomicReference

/** Someone other than the user's own server that a chat's words go to when a cloud model answers. */
sealed interface CloudRecipientKind {
    /** The name it is saved under. */
    val savedName: String

    /** The service behind the cloud models the user's own server passes on. */
    data object ServerCloud : CloudRecipientKind {
        override val savedName = "server-cloud"
    }

    data class Provider(val kind: CloudProviderKind) : CloudRecipientKind {
        override val savedName get() = "provider.${kind.raw}"
    }

    companion object {
        /** Who a request to the model is read by; `null` for a model that runs on the user's own server. */
        fun of(model: ChatModel): CloudRecipientKind? = when (val source = ModelAddress.of(model.id).source) {
            ModelAddress.Source.Server -> ServerCloud.takeIf { model.isCloud }
            is ModelAddress.Source.Provider -> Provider(source.kind)
            is ModelAddress.Source.UnknownProvider -> null
        }

        val everyone: Set<CloudRecipientKind> get() = CloudProviderKind.entries.map(::Provider).toSet() + ServerCloud
    }
}

/**
 * Which recipients the user has agreed to have chats sent to. Nothing is sent to one before ([ChatRouter]).
 *
 * @param read The saved names of those agreed to.
 * @param write Keeps them, in place of those kept before.
 */
class CloudConsent(private val read: () -> Set<String>, private val write: (Set<String>) -> Unit) {
    fun isGiven(recipient: CloudRecipientKind): Boolean = recipient.savedName in read()

    fun give(recipient: CloudRecipientKind) = write(read() + recipient.savedName)

    fun withdraw(recipient: CloudRecipientKind) = write(read() - recipient.savedName)

    fun withdrawAll() = write(emptySet())

    companion object {
        /** Held in memory only, starting with the given recipients agreed to: for tests and previews. */
        fun inMemory(recipients: Set<CloudRecipientKind> = CloudRecipientKind.everyone): CloudConsent {
            val kept = AtomicReference(recipients.map { it.savedName }.toSet())
            return CloudConsent(read = kept::get, write = kept::set)
        }
    }
}
