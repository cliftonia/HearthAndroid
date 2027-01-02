package app.hearth.domain

/** A model to chat with: one of the chat server's, or one of a cloud provider's (`ModelAddress`). */
data class ChatModel(
    val id: ModelId,
    /** Whether the server passes the chat on to a model hosted elsewhere, rather than running it itself. */
    val isCloud: Boolean = false,
    /** How large the model is, in the server's own words, such as `8B`. */
    val parameterSize: String? = null,
    /** Whether the model can reason before it replies. */
    val canThink: Boolean = false,
    /** Whether the model can look at photos. */
    val canSee: Boolean = false,
    /** Whether the model can call tools, and so decide for itself when to search the web. */
    val canUseTools: Boolean = false,
    /**
     * Whether it is not known if the model looks at photos, as when a provider lists names alone or says nothing of
     * what a model takes in. It may be sent pictures, since it may well see them, but the app does not say that it does.
     */
    val isUndescribed: Boolean = false,
) {
    /** The cloud provider the model is found at; `null` for the chat server's own. */
    val provider: CloudProviderKind? get() = ModelAddress.of(id).provider

    /** Whether the model is the chat server's, rather than a cloud provider's, known or not. */
    val isOnServer: Boolean get() = ModelAddress.of(id).source == ModelAddress.Source.Server

    /** Whether the model is known to look at photos, and may be said to. */
    val isKnownToSee: Boolean get() = canSee && !isUndescribed

    /** The name without its provider and without the tags that say nothing to a reader, such as `:latest`. */
    val displayName: String
        get() {
            var name = ModelAddress.of(id).name
            for (suffix in listOf(":latest", ":cloud")) {
                if (name.endsWith(suffix)) name = name.dropLast(suffix.length)
            }
            return name.substringAfterLast('/')
        }

    companion object {
        /** A model listed by its name alone: it may be sent pictures, and is said to think or call tools only where that is known. */
        fun undescribed(id: ModelId, canThink: Boolean = false, canUseTools: Boolean = false) =
            ChatModel(id, canThink = canThink, canSee = true, canUseTools = canUseTools, isUndescribed = true)
    }
}
