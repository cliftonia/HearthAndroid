package app.hearth.domain

import app.hearth.data.CloudAddressError
import app.hearth.data.HttpError
import java.io.IOException
import kotlinx.coroutines.CancellationException

/** Why a chat could not be had, in terms the screens can explain. */
sealed class ChatError(message: String) : Exception(message) {
    /** No chat server address has been given yet. */
    data object ServerNotConfigured : ChatError("No server address is set")

    /** There is no model to send the message to. */
    data object NoModelSelected : ChatError("No model is selected")

    /** The server did not answer at all. */
    data object Unreachable : ChatError("The server could not be reached")

    /** The server answered with a failure; the detail is its own account of it. */
    data class Server(val detail: String) : ChatError(detail)

    /** The model is not on the user's own server, and they have not agreed to have chats sent where it is. */
    data object ConsentNeeded : ChatError("Sending chats to this model's service has not been agreed to")

    /** A cloud provider could not be used. The message names the kind only, never a key or what a provider said. */
    data class Cloud(val kind: CloudFailureKind) : ChatError("A cloud provider could not be used: ${kind.name}")
}

/** Gives transport and server failures a domain meaning; anything else passes through untouched. */
internal fun remapping(error: Throwable): Throwable = when (error) {
    is ChatError -> error
    is CloudAddressError -> ChatError.Cloud(CloudFailureKind.ADDRESS_REFUSED)
    is HttpError.Server -> ChatError.Server(error.detail)
    is HttpError.Status -> ChatError.Server(if (error.body.isEmpty()) "HTTP ${error.code}" else "HTTP ${error.code}: ${error.body}")
    is IOException -> ChatError.Unreachable
    else -> error
}

/** What a provider that answers a key it will not take with HTTP 400 says of it, in any case of letters. */
private val keyRefusals = listOf("API key not valid", "API_KEY_INVALID")

/**
 * Whether a refusal is of the key: by its status, or by its words where the status does not say so. Gemini answers a
 * key that is not valid as it would a request it could not read.
 */
private val HttpError.Status.refusesKey: Boolean
    get() = code == 401 || code == 403 || (code == 400 && keyRefusals.any { body.contains(it, ignoreCase = true) })

/**
 * Gives a cloud provider's failures a domain meaning: a status the app has words for becomes that failure, as does a
 * refusal that says the key is not valid, any other refusal keeps the provider's own message, and no answer at all is
 * the provider not reached. Being stopped is not a failure, and passes through untouched.
 */
internal fun cloudRemapping(error: Throwable): Throwable = when (error) {
    is ChatError, is CancellationException -> error
    is CloudAddressError -> ChatError.Cloud(CloudFailureKind.ADDRESS_REFUSED)
    is HttpError.Status -> if (error.refusesKey) ChatError.Cloud(CloudFailureKind.KEY_REJECTED) else when (error.code) {
        402 -> ChatError.Cloud(CloudFailureKind.OUT_OF_CREDIT)
        429 -> ChatError.Cloud(CloudFailureKind.LIMIT_REACHED)
        404 -> ChatError.Cloud(CloudFailureKind.MODEL_NOT_FOUND)
        in 500..599 -> ChatError.Cloud(CloudFailureKind.PROVIDER_TROUBLE)
        else -> ChatError.Server(error.body.ifEmpty { "HTTP ${error.code}" })
    }
    is HttpError.Server -> ChatError.Server(error.detail)
    is IOException -> ChatError.Cloud(CloudFailureKind.UNREACHABLE)
    else -> error
}
