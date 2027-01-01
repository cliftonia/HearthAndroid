package app.hearth

import app.hearth.chat.ChatPresenter
import app.hearth.chat.quietAction
import app.hearth.domain.EmbeddingModelRule
import app.hearth.domain.tidyPlan
import app.hearth.project.ProjectFileStatus
import app.hearth.project.ProjectPresenter
import app.hearth.settings.SettingsPresenter
import app.hearth.settings.SyncControls
import app.hearth.settings.TaskControls
import app.hearth.shared.UndoPresenter
import app.hearth.sync.AppSync
import app.hearth.sync.TaskChatNotifier
import app.hearth.voice.VoicePresenter
import kotlinx.coroutines.CoroutineScope

// How the coordinator's larger presenters are made from what the app is built of. What one needs of another, or of
// the coordinator, it is handed as a closure, so that none of them holds another.

/** The chat, told whether the app is locked and whether it is in front of the user by those who know. */
internal fun AppDependencies.chatPresenter(scope: CoroutineScope, undo: UndoPresenter, isLocked: () -> Boolean, isOnScreen: () -> Boolean) = ChatPresenter(
    scope,
    ChatPresenter.Dependencies(
        chat = chat,
        speech = speech,
        image = image,
        research = research,
        chatFiles = chatFiles,
        dictation = dictation,
        notifications = notifications,
        pictureWords = pictureWords,
        noticeWords = noticeWords,
        encodePicture = pictures::jpegBase64,
        settingsStore = settingsStore,
        modelStore = modelStore,
        conversationStore = conversationStore,
        memoryStore = memoryStore,
        promptStore = promptStore,
        personaStore = personaStore,
        readClipboard = readClipboard,
        projectStore = projectStore,
        cloudUsageStore = cloudUsageStore,
        isLocked = isLocked,
        isOnScreen = isOnScreen,
        undo = undo,
    ),
)

/** Sync as the app lives with it: when it runs, what it tells the chat, and the phone's background job. */
/** The project sheet, which is told how the reading of files for searching by meaning stands and what sync left here. */
internal fun AppDependencies.projectPresenter(scope: CoroutineScope) = ProjectPresenter(
    scope,
    projectStore,
    conversationStore,
    projects,
    status = ProjectFileStatus(
        isReading = {
            val settings = settingsStore.settings.value
            settings.isMeaningSearchEnabled && settings.ollamaUrl != null && EmbeddingModelRule.allows(settings.embeddingModel)
        },
        isSyncOn = { syncStore.settings.value.canSync },
        wasRefused = syncStore::isKeptHere,
    ),
    readingProgress = meaningSearch.documentProgress,
    readFiles = projectFiles.loader::files,
)

internal fun AppDependencies.appSync(scope: CoroutineScope, isOnScreen: () -> Boolean) = AppSync(
    scope,
    syncStore,
    syncHooks,
    runSync = runSync,
    scheduleBackgroundJob = backgroundSync,
    taskNotifier = TaskChatNotifier(
        notifications,
        isEnabled = { settingsStore.settings.value.isTaskNotificationsEnabled },
        isOnScreen = isOnScreen,
        isLockEnabled = { settingsStore.settings.value.isLockEnabled },
        brand = noticeWords.brand,
        replyReady = noticeWords.replyReady,
    ),
)

/** The settings, which stop the chat before everything is erased and ask sync to run. */
internal fun AppDependencies.settingsPresenter(scope: CoroutineScope, undo: UndoPresenter, chat: ChatPresenter, appSync: AppSync) = SettingsPresenter(
    scope,
    SettingsPresenter.Dependencies(
        settingsStore = settingsStore,
        modelStore = modelStore,
        memoryStore = memoryStore,
        promptStore = promptStore,
        personaStore = personaStore,
        profileStore = profileStore,
        cloudUsageStore = cloudUsageStore,
        speech = speech,
        image = image,
        eraser = eraser,
        notifications = notifications,
        quietChat = { chat.quietAction() },
        tasks = TaskControls(taskStore),
        sync = SyncControls(
            store = syncStore,
            syncNow = { appSync.syncNow() },
            check = { url, token -> sync.check(url, token) },
        ),
        meaningSearch = meaningSearch,
        undo = undo,
        tidyPlan = { memories, model, settings -> this.chat.tidyPlan(memories, model, settings) },
        // The chats brought in are read for searching by meaning.
        importChats = { address -> chatImport.importChatGpt(address).also { meaningSearch.refresh() } },
    ),
)

/** The voice conversation, which reaches the chat only through closures. */
internal fun AppDependencies.voicePresenter(scope: CoroutineScope, chat: ChatPresenter) = VoicePresenter(
    scope,
    VoicePresenter.Dependencies(
        dictation = voice.dictation,
        speech = voice.speech,
        camera = camera,
        settings = { settingsStore.settings.value },
        modelName = { chat.viewModel.value.selectedModel?.displayName.orEmpty() },
        modelCanSee = { chat.viewModel.value.selectedModel?.canSee == true },
        // The picture is shrunk as an attached photo is, and goes with the words as one.
        prepareFrame = attachments::frame,
        // The chat keeps a failed turn's error for its own screen, which is behind this one; the voice says it too.
        runTurn = { words, frame, onDelta ->
            chat.submitSpoken(words, listOfNotNull(frame), onDelta)
            chat.viewModel.value.error == null
        },
        stopTurn = { chat.stopAndWait() },
    ),
)
