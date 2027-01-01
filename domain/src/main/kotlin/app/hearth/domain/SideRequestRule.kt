package app.hearth.domain

/**
 * Which model the short requests beside a chat go to: its title, the questions suggested after a reply, the summary
 * of a long chat, Learn from this chat and Tidy memories.
 *
 * They go to the user's own chat server whenever one is set, even for a chat held with a cloud provider's model, so
 * that a provider is sent no more of a chat than the chat itself. There a model the server runs itself is preferred
 * to one it passes on to a cloud. Only with no chat server at all do they go to the chat's own cloud model.
 */
object SideRequestRule {
    /**
     * The model to ask; `null` when the request is not to be made, as for a cloud chat while the server lists no model.
     *
     * @param serverModels The chat server's models, cloud providers' left out.
     * @param defaultId The model new chats start with, preferred among the server's.
     */
    fun model(chatModel: ChatModel, isServerConfigured: Boolean, serverModels: List<ChatModel>, defaultId: ModelId?): ChatModel? {
        if (chatModel.isOnServer || !isServerConfigured) return chatModel
        val own = serverModels.filter { !it.isCloud }
        return own.firstOrNull { it.id == defaultId } ?: own.firstOrNull() ?: serverModels.firstOrNull { it.id == defaultId } ?: serverModels.firstOrNull()
    }
}
