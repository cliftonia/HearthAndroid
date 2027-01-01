package app.hearth.settings

import app.hearth.domain.AudioPlaybackProvider
import app.hearth.domain.ListDataProvider
import app.hearth.domain.personaStore
import app.hearth.domain.promptStore
import app.hearth.domain.ChatImportOutcome
import app.hearth.domain.ChatModel
import app.hearth.domain.CloudProviderDataProvider
import app.hearth.domain.CloudProviderStore
import app.hearth.domain.CloudUsage
import app.hearth.domain.CloudUsageError
import app.hearth.domain.CloudUsageFailureKind
import app.hearth.domain.CloudUsageProvider
import app.hearth.domain.CloudUsageStore
import app.hearth.domain.ScheduledTask
import app.hearth.domain.TaskDataProvider
import app.hearth.domain.TaskId
import app.hearth.domain.TaskStore
import java.time.ZoneId
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationDataProvider
import app.hearth.domain.ConversationStore
import app.hearth.domain.EraseInteractor
import app.hearth.domain.ImageCapabilities
import app.hearth.domain.ImageDataProvider
import app.hearth.domain.ImageInteractor
import app.hearth.domain.MemoryDataProvider
import app.hearth.domain.MemoryStore
import app.hearth.domain.ModelStore
import app.hearth.domain.MeaningSearchDataProvider
import app.hearth.domain.MeaningSearchInteractor
import app.hearth.domain.MeaningSearchStore
import app.hearth.domain.Memory
import app.hearth.domain.NotificationKind
import app.hearth.domain.NotificationProvider
import app.hearth.domain.ProfilePhotoProvider
import app.hearth.domain.ProfileStore
import app.hearth.domain.ProjectDataProvider
import app.hearth.domain.ProjectStore
import app.hearth.domain.ServerSettings
import app.hearth.domain.SettingsDataProvider
import app.hearth.domain.SettingsStore
import app.hearth.domain.SpeechDataProvider
import app.hearth.domain.SpeechInteractor
import app.hearth.domain.SyncHubCheck
import app.hearth.domain.SyncStore
import app.hearth.domain.SyncStoreProvider
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import app.hearth.shared.Outcome
import app.hearth.shared.UndoPresenter
import org.junit.Test

/** The settings' own part in the profile, the notifications switch and erasing everything. */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsEraseTests {

    /**
     * The settings presenter over a device that holds one chat and saved settings, with a record of what happened in
     * what order. The sync page's tests use it too.
     */
    internal class Fixture(
        scope: CoroutineScope,
        /** The cloud providers the user has given keys for; none unless a test sets some up. */
        val cloudProviders: CloudProviderStore = CloudProviderStore(CloudProviderDataProvider.inMemory()),
    ) : SettingsPresenterDelegate {
        val events = mutableListOf<String>()
        var failsConversations = false
        var isNotificationAllowed = false
        var photoFile: ByteArray? = null

        val settingsStore = SettingsStore(DEFAULTS, SettingsDataProvider(load = { null }, save = {}, clear = { events += "settings cleared" }))
        val conversationStore = ConversationStore(
            ConversationDataProvider(
                loadAll = { listOf(Conversation(title = "Holiday")) },
                save = {},
                delete = {},
                deleteAll = {
                    if (failsConversations) throw IOException("disk full")
                    events += "conversations erased"
                },
            ),
        )
        var savedMemories = listOf<Memory>()
        var memoryWriteCount = 0
        val memoryStore = MemoryStore(MemoryDataProvider(load = { savedMemories }, save = { memoryWriteCount += 1 }))
            .also { runBlocking { it.load() } }

        /** Lets a file of chats being brought in finish reading; the chat in it is then added. */
        val importRead = CompletableDeferred<Unit>()

        var failsSavedLists = false
        // Both lists have been read, as they have by the time the settings can be opened.
        val promptStore = promptStore(ListDataProvider(load = { emptyList() }, save = { if (failsSavedLists) throw IOException("disk full") }))
            .also { runBlocking { it.load() } }
        val personaStore = personaStore(ListDataProvider(load = { emptyList() }, save = { if (failsSavedLists) throw IOException("disk full") }))
            .also { runBlocking { it.load() } }

        /** The kinds of notification whose channel is turned off in the phone's settings. */
        val blockedKinds = mutableSetOf<NotificationKind>()
        val undo = UndoPresenter()
        val profileStore = ProfileStore(ProfilePhotoProvider(load = { photoFile }, save = { photoFile = it }, delete = { photoFile = null }))
        val projectStore = ProjectStore(ProjectDataProvider(loadAll = { emptyList() }, save = {}, delete = {}))
        val taskFiles = mutableMapOf<TaskId, ScheduledTask>()
        var failsTasks = false

        /** The clock the task editor reads: Monday 16 November 2026, 10:00 in Brisbane. */
        var now = 1_794_787_200_000L
        var models = listOf<ChatModel>()
        val modelStore = ModelStore(cloudProviders) { models }
        val taskStore = TaskStore(
            TaskDataProvider(
                loadAll = { taskFiles.values.toList() },
                save = {
                    if (failsTasks) throw IOException("disk full")
                    taskFiles[it.id] = it
                },
                delete = { taskFiles.remove(it) },
            ),
        )
        var syncSettingsFile: String? = null
        var token: String? = null
        var syncNowCount = 0
        var checkAnswer: SyncHubCheck = SyncHubCheck.Reachable
        val syncStore = SyncStore(
            SyncStoreProvider(
                loadSettings = { syncSettingsFile },
                saveSettings = { syncSettingsFile = it },
                loadJournal = { null },
                saveJournal = {},
                readToken = { token },
                writeToken = { token = it },
            ),
        )

        /** The key for asking about the cloud plan as the phone keeps it, and how the cloud service answers with it. */
        var cloudKey: String? = null
        var failsCloudKey = false
        var cloudFailure: CloudUsageFailureKind? = null
        var cloudAskedCount = 0
        val cloudUsageStore = CloudUsageStore(
            CloudUsageProvider(
                fetch = {
                    cloudAskedCount += 1
                    cloudFailure?.let { throw CloudUsageError(it) }
                    CloudUsage(session = CloudUsage.Limit(usedPercent = 4))
                },
                readKey = { cloudKey },
                writeKey = {
                    if (failsCloudKey) throw IOException("keystore unavailable")
                    cloudKey = it
                },
            ),
        )

        /** The embedding models the chat server has; `null` for a server that does not answer. */
        var embeddingModels: List<String>? = emptyList()
        var meaningIndexFile: ByteArray? = null
        var meaningDeleteCount = 0
        private val meaningProvider = MeaningSearchDataProvider(
            embed = { _, _, texts -> texts.map { floatArrayOf(1f, 0f) } },
            fetchModels = { embeddingModels ?: throw IOException("unreachable") },
            load = { meaningIndexFile },
            save = { meaningIndexFile = it },
            delete = {
                meaningDeleteCount += 1
                meaningIndexFile = null
            },
        )

        /** Searching by meaning, reading and searching on the test's own clock. */
        val meaningSearch = MeaningSearchStore(
            scope,
            meaningProvider,
            settingsStore,
            conversationStore,
            MeaningSearchInteractor(meaningProvider, scope.coroutineContext[ContinuationInterceptor] as CoroutineDispatcher),
            // The saved chats count as read, as they are by the time the settings can be opened.
        ).also { it.chatsLoaded() }

        val subject = SettingsPresenter(
            scope,
            SettingsPresenter.Dependencies(
                settingsStore = settingsStore,
                modelStore = modelStore,
                memoryStore = memoryStore,
                promptStore = promptStore,
                personaStore = personaStore,
                profileStore = profileStore,
                cloudUsageStore = cloudUsageStore,
                speech = SpeechInteractor(
                    SpeechDataProvider(synthesize = { _, _, _ -> ByteArray(0) }, fetchVoices = { emptyList() }),
                    AudioPlaybackProvider(play = {}, stop = {}),
                ),
                image = ImageInteractor(ImageDataProvider(fetchCapabilities = { ImageCapabilities() }, render = { _, _, _, _ -> awaitCancellation() })),
                eraser = EraseInteractor(
                    EraseInteractor.Stores(conversationStore, projectStore, memoryStore, profileStore, settingsStore, taskStore, promptStore, personaStore),
                    removeNotifications = { events += "notifications removed" },
                    cloudProviders = cloudProviders,
                    meaningSearch = meaningSearch,
                ),
                notifications = NotificationProvider(isAllowed = { isNotificationAllowed }, isKindAllowed = { it !in blockedKinds }, post = {}),
                quietChat = { events += "chat quietened" },
                tasks = TaskControls(taskStore, zone = { ZoneId.of("Australia/Brisbane") }, now = { now }),
                sync = SyncControls(
                    store = syncStore,
                    syncNow = { syncNowCount += 1 },
                    check = { _, _ -> checkAnswer },
                ),
                meaningSearch = meaningSearch,
                undo = undo,
                importChats = {
                    importRead.await()
                    ChatImportOutcome(importedCount = conversationStore.addImported(listOf(Conversation(title = "Imported", isImported = true))))
                },
            ),
        ).also { it.delegate = this }

        override fun settingsPresenterDidFinish() {
            events += "finished"
        }

        override fun settingsPresenterDidRequestTour() {
            events += "asked for the tour"
        }

        override fun settingsPresenterDidErase() {
            events += "told to start afresh"
        }

        companion object {
            val DEFAULTS = ServerSettings(ollamaAddress = "https://built-in.example")
        }
    }

    @Test
    fun `erasing stops the chat first, erases, and only then says to start afresh`() = runTest {
        val fixture = Fixture(this)
        fixture.conversationStore.load()
        fixture.subject.updateAction { it.copy(nickname = "Sam", ollamaAddress = "https://mine.example") }
        fixture.subject.profileAction()

        fixture.subject.eraseAction()
        advanceUntilIdle()

        assertEquals(listOf("chat quietened", "notifications removed", "conversations erased", "settings cleared", "told to start afresh"), fixture.events)
        assertEquals(Fixture.DEFAULTS, fixture.settingsStore.settings.value)
        assertTrue(fixture.conversationStore.conversations.value.isEmpty())
        // The settings open next on their first page, as on first launch.
        assertEquals(SettingsPageKind.MAIN, fixture.subject.page.value)
        assertNull(fixture.subject.profileError.value)
        assertFalse(fixture.subject.isErasing.value)
    }

    @Test
    fun `erasing gives up a file of chats being brought in, so none of them comes back`() = runTest {
        val fixture = Fixture(this)
        fixture.conversationStore.load()
        fixture.subject.chatImporter.importAction("content://files/conversations.json")
        runCurrent()

        fixture.subject.eraseAction()
        advanceUntilIdle()
        // The file would have been read by now.
        fixture.importRead.complete(Unit)
        advanceUntilIdle()

        assertTrue(fixture.conversationStore.conversations.value.isEmpty())
        assertEquals("told to start afresh", fixture.events.last())
        assertEquals(Outcome.Idle, fixture.subject.chatImporter.status.value)
    }

    @Test
    fun `when something cannot be erased the settings stay open and say so`() = runTest {
        val fixture = Fixture(this)
        fixture.conversationStore.load()
        fixture.subject.updateAction { it.copy(nickname = "Sam") }
        fixture.subject.profileAction()
        fixture.failsConversations = true

        fixture.subject.eraseAction()
        advanceUntilIdle()

        assertEquals(ProfileErrorKind.ERASE_FAILED, fixture.subject.profileError.value)
        assertFalse("told to start afresh" in fixture.events)
        assertFalse("settings cleared" in fixture.events)
        assertEquals("Sam", fixture.settingsStore.settings.value.nickname)
        assertEquals(SettingsPageKind.PROFILE, fixture.subject.page.value)
        assertFalse(fixture.subject.isErasing.value)
    }

    @Test
    fun `a chosen photo is kept at once, and one that cannot be read says so`() = runTest {
        val fixture = Fixture(this)

        fixture.subject.setPhotoAction { byteArrayOf(1, 2) }
        advanceUntilIdle()
        assertEquals(listOf<Byte>(1, 2), fixture.subject.photo.value?.toList())
        assertEquals(listOf<Byte>(1, 2), fixture.photoFile?.toList())

        fixture.subject.setPhotoAction { null }
        advanceUntilIdle()
        assertEquals(ProfileErrorKind.PHOTO_FAILED, fixture.subject.profileError.value)
        assertEquals(listOf<Byte>(1, 2), fixture.subject.photo.value?.toList())

        fixture.subject.removePhotoAction()
        advanceUntilIdle()
        assertNull(fixture.subject.photo.value)
        assertNull(fixture.subject.profileError.value)
    }

    @Test
    fun `the Replies switch is kept as it is thrown, and stays on when the phone refuses`() = runTest {
        val fixture = Fixture(this)
        assertNull(fixture.subject.notificationsAllowed.value)

        fixture.subject.replyNotificationsAction(true)
        fixture.subject.refreshNotificationPermissionAction()

        assertTrue(fixture.settingsStore.settings.value.isReplyNotificationsEnabled)
        assertEquals(false, fixture.subject.notificationsAllowed.value)

        // The user has been to the phone's own settings and allowed them.
        fixture.isNotificationAllowed = true
        fixture.subject.refreshNotificationPermissionAction()
        assertEquals(true, fixture.subject.notificationsAllowed.value)
        assertTrue(fixture.settingsStore.settings.value.isReplyNotificationsEnabled)
    }

    @Test
    fun `back leads from a page to the list, and from the list out of the settings`() = runTest {
        val fixture = Fixture(this)
        fixture.subject.notificationsAction()
        assertEquals(SettingsPageKind.NOTIFICATIONS, fixture.subject.page.value)

        fixture.subject.backAction()
        assertEquals(SettingsPageKind.MAIN, fixture.subject.page.value)
        assertTrue(fixture.events.isEmpty())

        fixture.subject.backAction()
        advanceUntilIdle()
        assertEquals(listOf("finished"), fixture.events)
    }
}
