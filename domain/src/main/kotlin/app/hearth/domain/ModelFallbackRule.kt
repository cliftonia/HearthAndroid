package app.hearth.domain

/**
 * Which model a chat is held with when the one it wants is not listed.
 *
 * A chat is never moved to a cloud provider by itself. A chat may hold what the user meant only for their own
 * server, and a provider's model in a missing model's place would send it all away at the next message. So a missing
 * model gives way only to a model of the chat server, and with none of those to no model at all, which the user
 * then chooses.
 */
object ModelFallbackRule {
    /** The models there are to choose from. */
    data class Offer(
        /** The chat server's models, as they are listed. */
        val serverModels: List<ChatModel> = emptyList(),
        /** The cloud providers' models. */
        val cloudModels: List<ChatModel> = emptyList(),
        /** Whether a chat server address is set, whether or not the server answers. */
        val isServerConfigured: Boolean = true,
    )

    /**
     * The model for a chat; `null` when none may be chosen for it.
     *
     * The model that is wanted, the chat's own before the default, is chosen wherever it is found. When it is not
     * listed, the server model chosen at this moment stands in, then the default if it is the server's, then the
     * server's first. A provider's model is taken unasked only where nothing was ever chosen and no chat server is set.
     *
     * @param chatId The model the chat was last held with; `null` for a chat that has none yet.
     * @param defaultId The model new chats start with.
     * @param current The model chosen at this moment.
     */
    fun model(chatId: ModelId?, defaultId: ModelId?, current: ChatModel? = null, offer: Offer): ChatModel? {
        val wantedId = chatId ?: defaultId
            ?: return offer.serverModels.firstOrNull() ?: offer.cloudModels.firstOrNull().takeIf { !offer.isServerConfigured }
        (offer.serverModels + offer.cloudModels).firstOrNull { it.id == wantedId }?.let { return it }
        return serverModel(defaultId, current, offer)
    }

    /**
     * The model of the chat server's that may stand in where a chat's own cannot be chosen; `null` when the server
     * lists none: the one chosen at this moment if it is the server's, then the default if it is, then the server's
     * first.
     *
     * It is also the model for a chat that was held already and yet names no model, as one brought in from elsewhere
     * or synced may be: nothing says where such a chat may be sent, so it is never left with a provider's model.
     */
    fun serverModel(defaultId: ModelId?, current: ChatModel? = null, offer: Offer): ChatModel? =
        listOfNotNull(current?.id, defaultId).firstNotNullOfOrNull { id -> offer.serverModels.firstOrNull { it.id == id } }
            ?: offer.serverModels.firstOrNull()
}
