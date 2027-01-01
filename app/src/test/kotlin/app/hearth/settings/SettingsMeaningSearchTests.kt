package app.hearth.settings

import app.hearth.domain.MeaningIndexProgress
import app.hearth.domain.ServerSettings
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The settings for searching by meaning: the switch, the embedding model, what the row says, and what deletes the index. */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsMeaningSearchTests {
    private val SettingsPresenter.shown get() = meaningSearchPageState(settings.value, embeddingModels.value)

    @Test
    fun `it is off until switched on, and cannot be switched on while the server has no embedding model`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        fixture.subject.meaningSearchAction()
        fixture.subject.loadEmbeddingModelsAction()
        advanceUntilIdle()

        assertEquals(SettingsPageKind.MEANING_SEARCH, fixture.subject.page.value)
        assertFalse(fixture.subject.settings.value.isMeaningSearchEnabled)
        assertFalse(fixture.subject.shown.canSwitch)
        assertFalse(fixture.subject.shown.showsModelMenu)
        assertEquals(EmbeddingModelsNote.NO_MODELS, fixture.subject.shown.note)
        assertEquals(MeaningSearchRowStatus.Off, meaningSearchRowStatus(fixture.subject.settings.value, null))
    }

    @Test
    fun `a server that does not answer is said to be why there is no model to choose`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        fixture.embeddingModels = null

        fixture.subject.loadEmbeddingModelsAction()
        advanceUntilIdle()

        assertEquals(EmbeddingModelsNote.NO_ANSWER, fixture.subject.shown.note)
        assertFalse(fixture.subject.shown.canSwitch)
    }

    @Test
    fun `switching it on takes the first model the server has, keeps the choice at once, and has the chats read`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        fixture.conversationStore.load()
        fixture.embeddingModels = listOf("first-embedder", "second-embedder")
        fixture.subject.loadEmbeddingModelsAction()
        advanceUntilIdle()
        assertTrue(fixture.subject.shown.canSwitch)
        assertFalse(fixture.subject.shown.showsModelMenu)

        fixture.subject.meaningSearchSwitchAction(true)
        assertTrue(fixture.settingsStore.settings.value.isMeaningSearchEnabled)
        assertEquals("first-embedder", fixture.settingsStore.settings.value.embeddingModel)
        advanceUntilIdle()

        assertTrue(fixture.subject.shown.showsModelMenu)
        assertNull(fixture.subject.shown.note)
        // The one chat on the device has no message, so there is nothing to read of it.
        assertEquals(MeaningIndexProgress(read = 0, total = 0), fixture.subject.meaningIndexProgress.value)
    }

    @Test
    fun `a model chosen before is kept when it is switched on again, and another chosen is kept at once`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        fixture.embeddingModels = listOf("first-embedder", "second-embedder")
        fixture.subject.loadEmbeddingModelsAction()
        fixture.subject.updateAction { it.copy(embeddingModel = "second-embedder") }
        advanceUntilIdle()

        fixture.subject.meaningSearchSwitchAction(true)
        advanceUntilIdle()
        assertEquals("second-embedder", fixture.settingsStore.settings.value.embeddingModel)

        fixture.subject.embeddingModelAction("first-embedder")
        assertEquals("first-embedder", fixture.settingsStore.settings.value.embeddingModel)
        advanceUntilIdle()
    }

    @Test
    fun `the row says off, that a model is needed, or how much has been read`() {
        val off = ServerSettings()
        val progress = MeaningIndexProgress(read = 1_240, total = 3_010)

        assertEquals(MeaningSearchRowStatus.Off, meaningSearchRowStatus(off.copy(embeddingModel = "an-embedder"), progress))
        assertEquals(MeaningSearchRowStatus.NeedsModel, meaningSearchRowStatus(off.copy(isMeaningSearchEnabled = true), progress))
        val on = off.copy(isMeaningSearchEnabled = true, embeddingModel = "an-embedder")
        assertEquals(MeaningSearchRowStatus.On(progress), meaningSearchRowStatus(on, progress))
        assertEquals(MeaningSearchRowStatus.On(null), meaningSearchRowStatus(on, null))
    }

    @Test
    fun `the numbers read are written as the reader's country writes them`() {
        val progress = MeaningIndexProgress(read = 1_240, total = 3_010)

        assertEquals("1,240" to "3,010", meaningIndexCounts(progress, Locale.UK))
        assertEquals("1.240" to "3.010", meaningIndexCounts(progress, Locale.GERMANY))
    }

    @Test
    fun `a chosen model the server no longer lists is still listed, first, so the menu shows what is chosen`() {
        val settings = ServerSettings(isMeaningSearchEnabled = true, embeddingModel = "gone-embedder")

        assertEquals(listOf("gone-embedder", "first-embedder"), meaningSearchPageState(settings, listOf("first-embedder")).models)
        assertEquals(listOf("gone-embedder"), meaningSearchPageState(settings, null).models)
        assertTrue(meaningSearchPageState(settings, null).showsModelMenu)
        assertNull(meaningSearchPageState(settings, null).note)
        // It can always be switched off, even with no server to list a model.
        assertTrue(meaningSearchPageState(settings.copy(embeddingModel = ""), null).canSwitch)
        assertFalse(meaningSearchPageState(settings.copy(embeddingModel = ""), listOf("first-embedder")).showsModelMenu)
    }

    @Test
    fun `switching it off deletes the index, and clearing it deletes it and has it made again`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        fixture.embeddingModels = listOf("first-embedder")
        fixture.subject.loadEmbeddingModelsAction()
        advanceUntilIdle()
        fixture.subject.meaningSearchSwitchAction(true)
        advanceUntilIdle()
        assertEquals(0, fixture.meaningDeleteCount)

        fixture.subject.clearMeaningIndexAction()
        advanceUntilIdle()
        assertEquals(1, fixture.meaningDeleteCount)
        assertNotNull(fixture.subject.meaningIndexProgress.value)

        fixture.subject.meaningSearchSwitchAction(false)
        advanceUntilIdle()
        assertEquals(2, fixture.meaningDeleteCount)
        assertNull(fixture.subject.meaningIndexProgress.value)
        // The model stays chosen for the next time it is switched on.
        assertEquals("first-embedder", fixture.settingsStore.settings.value.embeddingModel)
    }

    @Test
    fun `another address for the chat server deletes the index once the servers page is left, and the same address does not`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        fixture.subject.serversAction()
        fixture.subject.backAction()
        advanceUntilIdle()
        assertEquals(0, fixture.meaningDeleteCount)

        fixture.subject.serversAction()
        fixture.subject.updateAction { it.copy(ollamaAddress = "https://other.example") }
        advanceUntilIdle()
        // Not while it is being typed.
        assertEquals(0, fixture.meaningDeleteCount)
        fixture.embeddingModels = listOf("first-embedder")
        fixture.subject.backAction()
        advanceUntilIdle()

        assertEquals(1, fixture.meaningDeleteCount)
        // The other server is asked for its own embedding models.
        assertEquals(listOf("first-embedder"), fixture.subject.embeddingModels.value)
    }

    @Test
    fun `an address changed on the servers page is acted on when the app goes out of sight, and only once`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        fixture.subject.chatServerEditedAction()
        fixture.subject.serversAction()
        fixture.subject.updateAction { it.copy(ollamaAddress = "https://other.example") }

        fixture.subject.chatServerEditedAction()
        fixture.subject.chatServerEditedAction()
        advanceUntilIdle()
        assertEquals(1, fixture.meaningDeleteCount)

        fixture.subject.backAction()
        advanceUntilIdle()
        assertEquals(1, fixture.meaningDeleteCount)
    }

    @Test
    fun `erasing everything deletes the index and switches searching by meaning off`() = runTest {
        val fixture = SettingsEraseTests.Fixture(this)
        fixture.conversationStore.load()
        fixture.embeddingModels = listOf("first-embedder")
        fixture.subject.loadEmbeddingModelsAction()
        advanceUntilIdle()
        fixture.subject.meaningSearchSwitchAction(true)
        advanceUntilIdle()

        fixture.subject.eraseAction()
        advanceUntilIdle()

        assertEquals(2, fixture.meaningDeleteCount)
        assertFalse(fixture.settingsStore.settings.value.isMeaningSearchEnabled)
        assertNull(fixture.subject.meaningIndexProgress.value)
    }
}
