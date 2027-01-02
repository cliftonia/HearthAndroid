package app.hearth.domain

import kotlinx.serialization.Serializable

/**
 * A service the user holds a key of their own for, asked directly from this device.
 *
 * The order is the order they are listed in, in the settings and in the lists of models.
 *
 * @param raw The name a model's identifier is prefixed with (`openai::gpt-x`), which travels in chats and in sync.
 * @param fixedUrl The address the service's paths are under; `null` for the one whose address the user types.
 */
enum class CloudProviderKind(val raw: String, val fixedUrl: String?) {
    OPENAI("openai", "https://api.openai.com/v1"),

    /** Google's Gemini, through the address at which it speaks the OpenAI chat format. */
    GEMINI("gemini", "https://generativelanguage.googleapis.com/v1beta/openai"),
    OPENROUTER("openrouter", "https://openrouter.ai/api/v1"),

    /** Anthropic, through its own Messages API. */
    ANTHROPIC("anthropic", "https://api.anthropic.com"),

    /** Any service that speaks the OpenAI chat format, at an address the user gives. Its key is optional. */
    CUSTOM("custom", null),
}

/** The one provider whose name and address the user types. Neither is a secret; its key is kept apart, sealed. */
@Serializable
data class CustomProvider(val name: String, val address: String) {
    /** The address made ready to connect to; `null` while nothing usable has been typed. It is read as the servers' addresses are. */
    val url: String? get() = ServerSettings.normalised(address)
}

/** Why a cloud provider could not be used, in terms the screens can explain. */
enum class CloudFailureKind {
    /** No key is saved for the model's provider, or the custom provider has no address. */
    NOT_SET_UP,
    KEY_REJECTED,

    /** The provider's rate limit or quota was reached. */
    LIMIT_REACHED,

    /** The account has no credit left, or has reached its spending limit. */
    OUT_OF_CREDIT,
    MODEL_NOT_FOUND,

    /** The provider answered with a failure of its own. */
    PROVIDER_TROUBLE,

    /** The address is one a key may not be sent to: plain HTTP out on the internet. */
    ADDRESS_REFUSED,
    UNREACHABLE,

    /** A key is saved but could not be read, as while the phone's keystore will not give it up. Nothing is sent. */
    KEY_UNREADABLE,
}

/** Why what was typed for a cloud provider was not saved. */
class CloudProviderError(val kind: Kind) : Exception("A cloud provider was not saved: ${kind.name}") {
    enum class Kind {
        /** The key is empty, or has a space or anything but plain printable characters in it. */
        INVALID_KEY,
        INVALID_ADDRESS,

        /** The address is plain HTTP out on the internet. */
        ADDRESS_REFUSED,
        MISSING_NAME,
    }
}
