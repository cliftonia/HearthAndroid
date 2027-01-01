package app.hearth

import android.app.Application
import android.content.ClipboardManager
import android.util.Log
import app.hearth.domain.AudioPlaybackProvider
import app.hearth.domain.CameraProvider
import app.hearth.domain.ChatDataProvider
import app.hearth.domain.ChatFileInteractor
import app.hearth.domain.ChatFileProvider
import app.hearth.domain.ChatImportInteractor
import app.hearth.domain.ChatInteractor
import app.hearth.domain.CloudUsageProvider
import app.hearth.domain.CloudUsageStore
import app.hearth.domain.ConversationDataProvider
import app.hearth.domain.ConversationStore
import app.hearth.domain.DictationProvider
import app.hearth.domain.ImageDataProvider
import app.hearth.domain.ImageInteractor
import app.hearth.domain.ListDataProvider
import app.hearth.domain.MeaningSearchStore
import app.hearth.domain.MemoryStore
import app.hearth.domain.ModelId
import app.hearth.domain.ModelStore
import app.hearth.domain.PersonaStore
import app.hearth.domain.PromptStore
import app.hearth.domain.memories
import app.hearth.domain.personaStore
import app.hearth.domain.personas
import app.hearth.domain.promptStore
import app.hearth.domain.prompts
import app.hearth.domain.ProjectInteractor
import app.hearth.domain.ProjectFilesProvider
import app.hearth.domain.ProjectStore
import app.hearth.domain.ResearchInteractor
import app.hearth.domain.SavedDataLoader
import app.hearth.domain.SearchDataProvider
import app.hearth.domain.ServerSettings
import app.hearth.domain.SettingsDataProvider
import app.hearth.domain.SettingsStore
import app.hearth.domain.SiteIconProvider
import app.hearth.domain.SpeechDataProvider
import app.hearth.domain.SpeechInteractor
import app.hearth.chat.PictureWords
import app.hearth.chat.ReplyNoticeWords
import app.hearth.domain.EraseInteractor
import app.hearth.domain.NotificationProvider
import app.hearth.domain.ProfilePhotoProvider
import app.hearth.domain.ProfileStore
import app.hearth.domain.SyncDataProvider
import app.hearth.domain.SyncInteractor
import app.hearth.domain.SyncLocalChange
import app.hearth.domain.SyncStore
import app.hearth.domain.SyncStoreProvider
import app.hearth.domain.TaskDataProvider
import app.hearth.domain.TaskStore
import app.hearth.sync.BackgroundSync
import app.hearth.integrations.AttachmentLoader
import app.hearth.integrations.ChatImportFiles
import app.hearth.integrations.HubTokenVault
import app.hearth.sync.SyncHooks
import app.hearth.integrations.CameraLeave
import app.hearth.integrations.CloudKeyVault
import app.hearth.integrations.DeviceCamera
import app.hearth.integrations.PictureLibrary
import app.hearth.integrations.ProfilePhotoLoader
import app.hearth.integrations.DrawerFoldPreference
import app.hearth.integrations.SideListPreference
import app.hearth.integrations.TourPreference
import app.hearth.integrations.live
import app.hearth.shared.SHARE_EXPORTS_FOLDER
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What a voice conversation listens and speaks through. */
class VoiceParts(val dictation: DictationProvider, val speech: SpeechInteractor)

/** Everything the screens are built from, made once for the life of the app. */
// The one list of all the app is made of, on purpose: a holder split to pass a count would only hide what there is.
@Suppress("LongParameterList")
class AppDependencies(
    val settingsStore: SettingsStore,
    val modelStore: ModelStore,
    val conversationStore: ConversationStore,
    val memoryStore: MemoryStore,
    /** The saved prompts and the personas, which stay on this device. */
    val promptStore: PromptStore,
    val personaStore: PersonaStore,
    /** The text on the clipboard, empty when it holds none; read only for a saved prompt that asks for it. */
    val readClipboard: () -> String,
    val projectStore: ProjectStore,
    /** The scheduled tasks, which the hub runs. */
    val taskStore: TaskStore,
    /** Reads the chats, projects, memories and scheduled tasks as the app starts. */
    val savedData: SavedDataLoader,
    val chat: ChatInteractor,
    val speech: SpeechInteractor,
    val image: ImageInteractor,
    val research: ResearchInteractor,
    val projects: ProjectInteractor,
    val profileStore: ProfileStore,
    /** Brings in the chats of another service's export, from a file the user picks. */
    val chatImport: ChatImportInteractor,
    val eraser: EraseInteractor,
    val notifications: NotificationProvider,
    val dictation: DictationProvider,
    /** The same listening and speaking as the chat's, except in a build made for trying the app out. */
    val voice: VoiceParts,
    val camera: CameraProvider,
    val deviceCamera: DeviceCamera,
    val cameraLeave: CameraLeave,
    val attachments: AttachmentLoader,
    val projectFiles: ProjectFileParts,
    val pictures: PictureLibrary,
    val pictureWords: PictureWords,
    val noticeWords: ReplyNoticeWords,
    /** Makes a chat's file, when it is shared as a PDF or a web page. */
    val chatFiles: ChatFileInteractor,
    val profilePhotos: ProfilePhotoLoader,
    val sideList: SideListPreference,
    /** Whether the welcome tour has been seen on this device. */
    val tour: TourPreference,
    /** Whether the welcome tour stays away, as while the app shows the sample data its pictures are taken with. */
    val isTourSuppressed: () -> Boolean,
    /** Which sections of the chat list are folded away. */
    val drawerFolds: DrawerFoldPreference,
    /** The small pictures web sites show for themselves, drawn beside a reply's sources. */
    val siteIcons: SiteIconProvider,
    /** Sync's settings, status and journal. */
    val syncStore: SyncStore,
    /** How much of the cloud plan is used, as the service that hosts cloud models tells it. */
    val cloudUsageStore: CloudUsageStore,
    /** One sync with the hub; when it runs is the coordinator's scheduler's to decide. */
    val sync: SyncInteractor,
    /** Runs [sync], returning how many items were too large to send. Only a debug build's sample data puts anything else here. */
    val runSync: suspend () -> Int,
    /** Filled in by the coordinator once the chat and the scheduler exist. */
    val syncHooks: SyncHooks,
    /** Schedules the phone's background sync job while sync is on, and cancels it while it is off. */
    val backgroundSync: (Boolean) -> Unit,
    /** Searching the chats by what they mean: the index of them, and the reading that keeps it. */
    val meaningSearch: MeaningSearchStore,
) {
    companion object {
        /**
         * The real thing: files in the app's own directory, the user's servers, the phone's microphone and speaker.
         *
         * The addresses the app was built with are only where the settings start; what the user saves wins. Nothing
         * here reads the disk or the keystore: the stores are read off the main thread once the coordinator starts.
         */
        // One list, read from top to bottom, of how each real thing is made and where it goes: cut into parts it
        // would have to be put back together to be followed.
        @Suppress("LongMethod")
        fun live(application: Application): AppDependencies {
            val cloudProviders = cloudProviders(application)
            val chat = ChatDataProvider.live(cloudProviders)
            val search = SearchDataProvider.live()
            val files = application.filesDir
            val cloudStore = cloudProviderStore(cloudProviders)
            val settingsStore = SettingsStore(builtInSettings(), SettingsDataProvider.live(files))
            val conversationStore = ConversationStore(ConversationDataProvider.live(files))
            val projectStore = projectStore(files)
            val memoryStore = MemoryStore(ListDataProvider.memories(files))
            val taskStore = TaskStore(TaskDataProvider.live(files))
            val promptStore = promptStore(ListDataProvider.prompts(files))
            val personaStore = personaStore(ListDataProvider.personas(files))
            val profileStore = ProfileStore(ProfilePhotoProvider.live(files))
            val notifications = NotificationProvider.live(application)
            val sideList = SideListPreference.live(application)
            val dictation = DictationProvider.live(application)
            val speech = SpeechInteractor(SpeechDataProvider.live(), AudioPlaybackProvider.live(application))
            val deviceCamera = DeviceCamera(application)
            val cameraLeave = CameraLeave.live(application)
            val siteIconFolder = File(application.cacheDir, SITE_ICONS_FOLDER)
            val syncHooks = SyncHooks()
            val syncStore = SyncStore(
                syncStoreProvider(application, files),
                defaultHubAddress = BuildConfig.HUB_ADDRESS,
                log = { Log.w(SYNC_TAG, it) },
            )
            val sync = SyncInteractor(
                SyncInteractor.Stores(conversationStore, projectStore, memoryStore, syncStore, taskStore),
                SyncDataProvider.live(),
                isBusy = { syncHooks.isBusy(it) },
                didApplyRemote = { syncHooks.didApplyRemote(it) },
                didReceiveTaskChats = { syncHooks.didReceiveTaskChats(it) },
                log = { Log.i(SYNC_TAG, it) },
            )
            val cloudUsageStore = CloudUsageStore(
                showcaseCloudUsage(application, cloudUsageProvider(application)),
                log = { Log.w(CLOUD_TAG, it) },
            )
            // Each store tells sync of the changes made on this device: a deletion is noted at once, and a sync
            // follows a few seconds after any change.
            val record: suspend (SyncLocalChange) -> Unit = { change ->
                syncStore.record(change)
                syncHooks.localChangeHappened()
            }
            val meaningSearch = meaningSearchStore(application, settingsStore, conversationStore, projectStore)
            conversationStore.onLocalChange = record
            projectStore.onLocalChange = record
            memoryStore.onLocalChange = record
            taskStore.onLocalChange = record
            return AppDependencies(
                settingsStore = settingsStore,
                modelStore = ModelStore(cloudStore, showcaseModels(application, chat.fetchModels)),
                conversationStore = conversationStore,
                memoryStore = memoryStore,
                promptStore = promptStore,
                personaStore = personaStore,
                readClipboard = { clipboardText(application) },
                projectStore = projectStore,
                taskStore = taskStore,
                savedData = SavedDataLoader(
                    conversationStore,
                    projectStore,
                    memoryStore,
                    taskStore,
                    local = mapOf("saved prompts" to { promptStore.load() }, "personas" to { personaStore.load() }),
                    log = { Log.e("Stores", it) },
                ),
                chat = ChatInteractor(chat, search, files = ProjectFilesProvider.live(projectStore, meaningSearch)),
                speech = speech,
                image = ImageInteractor(ImageDataProvider.live()),
                // Research asks the same model through the same provider as a reply, and reads pages as a search does.
                research = ResearchInteractor(chat, search, log = { Log.i("Research", it) }),
                projects = ProjectInteractor(projectStore, conversationStore),
                profileStore = profileStore,
                chatImport = chatImport(application, conversationStore),
                eraser = EraseInteractor(
                    EraseInteractor.Stores(conversationStore, projectStore, memoryStore, profileStore, settingsStore, taskStore, promptStore, personaStore),
                    removeNotifications = notifications.removeAll,
                    // Sync is stopped, turned off and forgotten first, so that nothing erased here is deleted anywhere else.
                    // The key for asking about the cloud plan is forgotten with it.
                    stopSync = {
                        syncHooks.stopAndReset()
                        forgetCloudKey(cloudUsageStore)
                    },
                    removeLeftovers = {
                        removeLeftovers(application)
                        sideList.setHidden(false)
                    },
                    // Every cloud provider's key goes, and the custom provider with them.
                    cloudProviders = cloudStore,
                    meaningSearch = meaningSearch,
                ),
                notifications = notifications,
                dictation = dictation,
                voice = voiceParts(application, VoiceParts(dictation, speech)),
                camera = CameraProvider.live(deviceCamera, cameraLeave),
                deviceCamera = deviceCamera,
                cameraLeave = cameraLeave,
                attachments = AttachmentLoader(application),
                projectFiles = projectFileParts(application, projectStore),
                pictures = PictureLibrary(application),
                pictureWords = PictureWords.live(application.resources),
                noticeWords = ReplyNoticeWords.live(application.resources),
                chatFiles = ChatFileInteractor(ChatFileProvider.live(application, File(File(application.cacheDir, SHARE_EXPORTS_FOLDER), CHAT_FILES_FOLDER))),
                profilePhotos = ProfilePhotoLoader(application),
                sideList = sideList,
                tour = TourPreference.live(application),
                isTourSuppressed = { showcaseAllowsCapture(application) },
                drawerFolds = DrawerFoldPreference.live(application),
                // A site is asked for its icon only where the pages of a search may be read.
                siteIcons = SiteIconProvider.live(siteIconFolder).onlyWhen { settingsStore.settings.value.isPageReadingEnabled },
                syncStore = syncStore,
                cloudUsageStore = cloudUsageStore,
                sync = sync,
                runSync = showcaseSync(application) { sync.sync() },
                syncHooks = syncHooks,
                backgroundSync = { isOn -> BackgroundSync.update(application, isOn) },
                meaningSearch = meaningSearch,
            )
        }

        private const val SYNC_TAG = "Sync"
        private const val CLOUD_TAG = "CloudUsage"
        private const val SITE_ICONS_FOLDER = "site-icons"

        /** Where a chat's file waits to be shared, inside the folder exports are lent from, so that erasing takes it too. */
        private const val CHAT_FILES_FOLDER = "chats"

        /** Where the settings start: the addresses and the model the app was built with. */
        private fun builtInSettings() = ServerSettings(
            ollamaAddress = BuildConfig.OLLAMA_ADDRESS,
            searchAddress = BuildConfig.SEARCH_ADDRESS,
            speechAddress = BuildConfig.SPEECH_ADDRESS,
            imageAddress = BuildConfig.IMAGE_ADDRESS,
            defaultModelId = BuildConfig.DEFAULT_MODEL.takeIf { it.isNotEmpty() }?.let(::ModelId),
        )

        /**
         * Removes what the app keeps outside the stores: a photo taken for a message, a picture or a long chat lent to
         * another app, the icons of sources' sites, and a file of memories, prompts or personas set aside because it
         * could not be read.
         */
        private suspend fun removeLeftovers(application: Application) {
            val cache = application.cacheDir
            val leftovers = listOf(
                File(cache, "camera"),
                File(cache, "pictures"),
                File(cache, SHARE_EXPORTS_FOLDER),
                File(cache, SITE_ICONS_FOLDER),
                File(application.filesDir, "Memory"),
                File(application.filesDir, "Prompts"),
                File(application.filesDir, "Personas"),
            )
            withContext(Dispatchers.IO) {
                if (!leftovers.all { it.deleteRecursively() }) throw IOException("A leftover file could not be removed")
            }
        }

        /** Brings chats in from a file the user picks, reading as much of it as the app's memory has room for. */
        private fun chatImport(application: Application, store: ConversationStore): ChatImportInteractor {
            val files = ChatImportFiles(application)
            return ChatImportInteractor(store, application.getString(R.string.import_picture), files::maximumHeap, files::file)
        }

        /** The text on the clipboard. What cannot be read as text, or may not be read at this moment, counts as none. */
        private fun clipboardText(application: Application): String {
            val clipboard = application.getSystemService(ClipboardManager::class.java)
            return runCatching { clipboard?.primaryClip?.getItemAt(0)?.text?.toString() }.getOrNull().orEmpty()
        }

        /** The cloud service itself, and the key for asking it sealed by the phone's keystore. */
        private fun cloudUsageProvider(application: Application): CloudUsageProvider {
            val vault = CloudKeyVault(application)
            return CloudUsageProvider.live(readKey = vault::read, writeKey = vault::write)
        }

        /** Forgets the key for asking about the cloud plan, as erasing does. A failure is logged, never the key. */
        private suspend fun forgetCloudKey(store: CloudUsageStore) {
            try {
                store.removeKey()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                Log.e(CLOUD_TAG, "Forgetting the cloud usage key failed: ${failure.javaClass.simpleName}")
            }
        }

        /** The sync settings and journal in the app's files, and the token sealed by the phone's keystore. */
        private fun syncStoreProvider(application: Application, files: File): SyncStoreProvider {
            val vault = HubTokenVault(application)
            return SyncStoreProvider.live(files, readToken = vault::read, writeToken = vault::write)
        }
    }
}
