package app.hearth.domain

/**
 * Where a model is found, as its identifier says it.
 *
 * A cloud provider's model is written `provider::name`, such as `openai::gpt-x`. Every other identifier is the
 * chat server's own, whatever it looks like. The identifier is the same text in a chat, in the settings and in sync:
 * nothing else says where a model is found.
 */
data class ModelAddress(val source: Source, val name: String) {
    /** Where a model is found. */
    sealed interface Source {
        /** The user's own chat server. */
        data object Server : Source

        data class Provider(val kind: CloudProviderKind) : Source

        /** A provider this version of the app does not know, as a chat synced from a newer one may name. It has no route. */
        data class UnknownProvider(val prefix: String) : Source
    }

    /** The provider the model is found at; `null` for the chat server's and for one of a provider not known. */
    val provider: CloudProviderKind? get() = (source as? Source.Provider)?.kind

    /** The identifier that says all of this again. */
    val id: ModelId
        get() = when (source) {
            Source.Server -> ModelId(name)
            is Source.Provider -> ModelId(source.kind.raw + SEPARATOR + name)
            is Source.UnknownProvider -> ModelId(source.prefix + SEPARATOR + name)
        }

    companion object {
        const val SEPARATOR = "::"

        /** The model of that name at a provider. */
        fun of(provider: CloudProviderKind, name: String) = ModelAddress(Source.Provider(provider), name)

        /**
         * Reads an identifier. Only a prefix of lowercase ASCII letters before the first `::`, with a name after it,
         * names a provider; anything else is a model of the chat server, kept whole.
         */
        fun of(id: ModelId): ModelAddress {
            val prefix = id.raw.substringBefore(SEPARATOR, missingDelimiterValue = "")
            val name = id.raw.substringAfter(SEPARATOR, missingDelimiterValue = "")
            if (prefix.isEmpty() || name.isEmpty() || !prefix.all { it in 'a'..'z' }) return ModelAddress(Source.Server, id.raw)
            val kind = CloudProviderKind.entries.firstOrNull { it.raw == prefix }
            return ModelAddress(kind?.let(Source::Provider) ?: Source.UnknownProvider(prefix), name)
        }
    }
}
