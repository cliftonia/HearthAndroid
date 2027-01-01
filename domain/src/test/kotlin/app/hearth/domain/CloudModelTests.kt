package app.hearth.domain

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/**
 * How a model's identifier says where the model is found, how models are grouped for a picker, and which model the
 * short requests beside a chat go to.
 */
class CloudModelTests {
    private val local = ChatModel(ModelId("gemma4:latest"))
    private val passedOn = ChatModel(ModelId("glm-5.3:cloud"), isCloud = true)
    private val openAi = ChatModel(ModelAddress.of(CloudProviderKind.OPENAI, "gpt-x").id)
    private val custom = ChatModel(ModelAddress.of(CloudProviderKind.CUSTOM, "llama3:8b").id)

    @Test
    fun `the providers are named in identifiers as they always were, and listed in their order`() {
        assertEquals(listOf("openai", "gemini", "openrouter", "anthropic", "custom"), CloudProviderKind.entries.map { it.raw })
    }

    @Test
    fun `a provider's model keeps its provider and its name through its identifier`() {
        val names = listOf("gpt-x", "vendor/model:free", "llama3:8b", "models/with::colons", "a b")
        for (provider in CloudProviderKind.entries) {
            for (name in names) {
                val address = ModelAddress.of(provider, name)

                val read = ModelAddress.of(address.id)

                assertEquals(address, read)
                assertEquals(provider, read.provider)
                assertEquals("${provider.raw}::$name", address.id.raw)
                assertFalse(ChatModel(address.id).isOnServer)
            }
        }
    }

    @Test
    fun `a server's model is the server's, whatever its name looks like`() {
        val names = listOf(
            "gemma4:latest", "hf.co/someone/model:Q4", "registry.example:5000/library/model:tag", "::odd", "odd::", "Not A Provider::x", "a1::x",
            "OpenAI::gpt-x", "open-ai::gpt-x", "openai:gpt-x", "ópenai::gpt-x", "",
        )
        for (name in names) {
            val address = ModelAddress.of(ModelId(name))

            assertEquals(ModelAddress.Source.Server, address.source, name)
            assertEquals(name, address.name)
            assertEquals(name, address.id.raw)
            assertTrue(ChatModel(ModelId(name)).isOnServer, name)
            assertNull(ChatModel(ModelId(name)).provider)
        }
    }

    @Test
    fun `a model of a provider this app does not know is told apart, and kept as it was written`() {
        val address = ModelAddress.of(ModelId("newprovider::model-1"))

        assertEquals(ModelAddress.Source.UnknownProvider("newprovider"), address.source)
        assertNull(address.provider)
        assertEquals("newprovider::model-1", address.id.raw)
        assertFalse(ChatModel(address.id).isOnServer)
    }

    @Test
    fun `a model is shown by its name alone, without its provider`() {
        assertEquals("gpt-x", openAi.displayName)
        assertEquals("model-2", ChatModel(ModelAddress.of(CloudProviderKind.OPENROUTER, "vendor/model-2").id).displayName)
        assertEquals("llama3:8b", custom.displayName)
        assertEquals("gemma4", local.displayName)
    }

    @Test
    fun `models are grouped by where they are found, the server's first, and a source with none has no group`() {
        val anthropic = ChatModel(ModelAddress.of(CloudProviderKind.ANTHROPIC, "model-x").id)
        val unknown = ChatModel(ModelId("newprovider::model-1"))

        val groups = ModelGrouper.groups(listOf(custom, anthropic, passedOn, unknown, openAi, local))

        assertEquals(
            listOf(
                ModelGroup(ModelGroup.Source.Local, listOf(local)),
                ModelGroup(ModelGroup.Source.ServerCloud, listOf(passedOn)),
                ModelGroup(ModelGroup.Source.Provider(CloudProviderKind.OPENAI), listOf(openAi)),
                ModelGroup(ModelGroup.Source.Provider(CloudProviderKind.ANTHROPIC), listOf(anthropic)),
                ModelGroup(ModelGroup.Source.Provider(CloudProviderKind.CUSTOM), listOf(custom)),
            ),
            groups,
        )
        assertEquals(listOf<ModelGroup.Source>(ModelGroup.Source.Provider(CloudProviderKind.OPENAI)), ModelGrouper.groups(listOf(openAi)).map { it.source })
        assertTrue(ModelGrouper.groups(emptyList()).isEmpty())
    }

    @Test
    fun `side requests stay with a server model, and with a cloud model only when there is no server`() {
        val server = listOf(passedOn, local)
        fun side(chat: ChatModel, isServerConfigured: Boolean, models: List<ChatModel>, defaultId: ModelId? = null) =
            SideRequestRule.model(chat, isServerConfigured, models, defaultId)

        assertEquals(local, side(local, true, server))
        assertEquals(openAi, side(openAi, false, emptyList()))
        assertEquals(local, side(openAi, true, server))
        // A model the server runs itself comes before one it passes on, even when the latter is the default.
        assertEquals(local, side(openAi, true, server, passedOn.id))
        val passedOnOnly = listOf(ChatModel(ModelId("kimi:cloud"), isCloud = true), passedOn)
        assertEquals(passedOn, side(openAi, true, passedOnOnly, passedOn.id))
        assertEquals(local, side(openAi, true, server, openAi.id))
        assertEquals(passedOn, side(openAi, true, listOf(passedOn)))
    }

    @Test
    fun `a side request for a cloud chat is not made when the server has no model for it`() {
        assertNull(SideRequestRule.model(openAi, isServerConfigured = true, serverModels = emptyList(), defaultId = null))
    }

    @Test
    fun `the hub is offered no cloud provider's model for a task`() {
        val lookalike = ChatModel(ModelAddress.of(CloudProviderKind.CUSTOM, "glm-5.3:cloud").id)
        val models = listOf(local, passedOn, openAi, custom, lookalike)

        assertEquals(listOf(passedOn), TaskModels.cloud(models))
        assertEquals(listOf("auto", "glm-5.3:cloud"), TaskModels.choices(models))
        assertFalse(TaskModels.isAllowed(lookalike.id.raw) || TaskModels.isAllowed("openrouter::vendor/model-cloud"))
    }
}
