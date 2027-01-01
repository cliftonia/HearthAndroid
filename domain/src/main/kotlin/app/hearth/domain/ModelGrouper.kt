package app.hearth.domain

/** The models found in one place, under one heading of a list. */
data class ModelGroup(val source: Source, val models: List<ChatModel>) {
    /** Where a model is found, as a list of models is cut into groups. */
    sealed interface Source {
        /** Run by the user's own chat server. */
        data object Local : Source

        /** Passed on by the chat server to a cloud, as an Ollama `:cloud` model is. */
        data object ServerCloud : Source

        /** Asked of a cloud provider directly, with the user's own key. */
        data class Provider(val kind: CloudProviderKind) : Source

        companion object {
            fun of(model: ChatModel): Source {
                val provider = model.provider
                return when {
                    provider != null -> Provider(provider)
                    model.isOnServer && !model.isCloud -> Local
                    else -> ServerCloud
                }
            }
        }
    }
}

/** Groups models for a picker: the server's own first, then those it passes on, then one group for each cloud provider. */
object ModelGrouper {
    /** The groups in order, each in the order its models were given. A source with no model has no group. */
    fun groups(models: List<ChatModel>): List<ModelGroup> {
        val sources = listOf(ModelGroup.Source.Local, ModelGroup.Source.ServerCloud) + CloudProviderKind.entries.map(ModelGroup.Source::Provider)
        // A model of a provider this app does not know is found nowhere, and stands in no group.
        val bySource = models.filter { it.isOnServer || it.provider != null }.groupBy(ModelGroup.Source::of)
        return sources.mapNotNull { source -> bySource[source]?.let { ModelGroup(source, it) } }
    }
}
