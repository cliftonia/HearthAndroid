package app.hearth.domain

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

/** Which model a chat is held with when the one it wants is not listed, and what models are called where two would read alike. */
class ModelFallbackRuleTests {
    private val local = ChatModel(ModelId("gemma4:latest"))
    private val other = ChatModel(ModelId("qwen4:latest"))
    private val openAi = ChatModel(ModelAddress.of(CloudProviderKind.OPENAI, "gpt-x").id)
    private val anthropic = ChatModel(ModelAddress.of(CloudProviderKind.ANTHROPIC, "model-x").id)

    private fun offer(server: List<ChatModel> = emptyList(), cloud: List<ChatModel> = emptyList(), isServerConfigured: Boolean = true) =
        ModelFallbackRule.Offer(serverModels = server, cloudModels = cloud, isServerConfigured = isServerConfigured)

    @Test
    fun `a chat whose server model is not listed is never moved to a cloud provider`() {
        // The server is down and one cloud key is saved: the provider's models are all there is.
        val down = offer(cloud = listOf(openAi))

        assertNull(ModelFallbackRule.model(chatId = local.id, defaultId = local.id, offer = down))
        assertNull(ModelFallbackRule.model(chatId = null, defaultId = local.id, offer = down))
        assertNull(ModelFallbackRule.model(chatId = local.id, defaultId = openAi.id, offer = down))
        assertNull(ModelFallbackRule.model(chatId = local.id, defaultId = null, current = openAi, offer = down))
    }

    @Test
    fun `a chat whose provider was removed goes to the server's model, never to another provider's`() {
        val others = offer(server = listOf(other, local), cloud = listOf(anthropic))

        assertEquals(other, ModelFallbackRule.model(chatId = openAi.id, defaultId = null, offer = others))
        assertEquals(local, ModelFallbackRule.model(chatId = openAi.id, defaultId = local.id, offer = others))
        assertEquals(other, ModelFallbackRule.model(chatId = openAi.id, defaultId = anthropic.id, current = anthropic, offer = others))
        assertNull(ModelFallbackRule.model(chatId = openAi.id, defaultId = null, offer = offer(cloud = listOf(anthropic), isServerConfigured = false)))
        assertNull(ModelFallbackRule.model(chatId = ModelId("newprovider::m"), defaultId = null, offer = offer(cloud = listOf(anthropic))))
    }

    @Test
    fun `the model that is wanted is chosen wherever it is, the chat's before the default`() {
        val all = offer(server = listOf(local, other), cloud = listOf(openAi))

        assertEquals(openAi, ModelFallbackRule.model(chatId = openAi.id, defaultId = local.id, offer = all))
        assertEquals(openAi, ModelFallbackRule.model(chatId = null, defaultId = openAi.id, offer = all))
        assertEquals(other, ModelFallbackRule.model(chatId = other.id, defaultId = openAi.id, offer = all))
        // A server model that is gone gives way to the server model chosen at this moment, then to the default.
        val gone = ModelId("removed:latest")
        assertEquals(other, ModelFallbackRule.model(chatId = gone, defaultId = local.id, current = other, offer = all))
        assertEquals(other, ModelFallbackRule.model(chatId = gone, defaultId = other.id, current = openAi, offer = all))
    }

    @Test
    fun `with no model ever chosen the server's first is taken, and a provider's only when there is no server`() {
        assertEquals(local, ModelFallbackRule.model(chatId = null, defaultId = null, offer = offer(server = listOf(local), cloud = listOf(openAi))))
        assertNull(ModelFallbackRule.model(chatId = null, defaultId = null, offer = offer(cloud = listOf(openAi))))
        assertEquals(openAi, ModelFallbackRule.model(chatId = null, defaultId = null, offer = offer(cloud = listOf(openAi), isServerConfigured = false)))
        assertNull(ModelFallbackRule.model(chatId = null, defaultId = null, offer = offer(isServerConfigured = false)))
    }

    @Test
    fun `a chat held already that names no model is given only a model of the server's`() {
        val all = offer(server = listOf(local, other), cloud = listOf(openAi))

        // The provider's model chosen at this moment is not kept, nor is a default that is a provider's.
        assertEquals(local, ModelFallbackRule.serverModel(defaultId = null, current = openAi, offer = all))
        assertEquals(local, ModelFallbackRule.serverModel(defaultId = openAi.id, current = openAi, offer = all))
        assertEquals(other, ModelFallbackRule.serverModel(defaultId = other.id, current = openAi, offer = all))
        // The server's model chosen at this moment is kept, before the default.
        assertEquals(other, ModelFallbackRule.serverModel(defaultId = local.id, current = other, offer = all))
        assertNull(ModelFallbackRule.serverModel(defaultId = openAi.id, current = openAi, offer = offer(cloud = listOf(openAi))))
        assertNull(ModelFallbackRule.serverModel(defaultId = null, current = openAi, offer = offer(cloud = listOf(openAi), isServerConfigured = false)))
    }

    // Names

    @Test
    fun `models that share a short name are told apart by where they are found`() {
        val router = ChatModel(ModelAddress.of(CloudProviderKind.OPENROUTER, "openai/gpt-x").id)
        val passedOn = ChatModel(ModelId("gemma4:cloud"), isCloud = true)

        val names = ModelNamer.names(listOf(local, passedOn, openAi, router, anthropic))

        assertEquals(ModelName("gemma4", ModelGroup.Source.Local), names[local.id])
        assertEquals(ModelName("gemma4", ModelGroup.Source.ServerCloud), names[passedOn.id])
        assertEquals(ModelName("gpt-x", ModelGroup.Source.Provider(CloudProviderKind.OPENAI)), names[openAi.id])
        assertEquals(ModelName("gpt-x", ModelGroup.Source.Provider(CloudProviderKind.OPENROUTER)), names[router.id])
        assertEquals(ModelName("model-x"), names[anthropic.id])
    }

    @Test
    fun `two models of one source whose names end alike go by the whole of their names`() {
        val first = ChatModel(ModelAddress.of(CloudProviderKind.OPENROUTER, "vendor-a/model").id)
        val second = ChatModel(ModelAddress.of(CloudProviderKind.OPENROUTER, "vendor-b/model").id)

        val names = ModelNamer.names(listOf(first, second))

        assertEquals(ModelName("vendor-a/model"), names[first.id])
        assertEquals(ModelName("vendor-b/model"), names[second.id])
    }
}
