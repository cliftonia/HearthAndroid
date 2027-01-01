package app.hearth.domain

/** What a model is called in a list: its name, and where it is found when another model would read the same. */
data class ModelName(val name: String, val source: ModelGroup.Source? = null)

/** Names models so that no two in one list read alike. */
object ModelNamer {
    /**
     * A name for each model. Most go by their short name alone. Two of one source whose short names are the same go
     * by the whole of their names, and two of different sources are each told apart by their source.
     */
    fun names(models: List<ChatModel>): Map<ModelId, ModelName> {
        val byShortName = models.groupBy { it.displayName }
        return models.associate { model ->
            val source = ModelGroup.Source.of(model)
            val alike = byShortName[model.displayName].orEmpty().filter { it.id != model.id }
            val isSharedWithinSource = alike.any { ModelGroup.Source.of(it) == source }
            val isSharedElsewhere = alike.any { ModelGroup.Source.of(it) != source }
            model.id to ModelName(
                name = if (isSharedWithinSource) ModelAddress.of(model.id).name else model.displayName,
                source = source.takeIf { isSharedElsewhere },
            )
        }
    }
}
