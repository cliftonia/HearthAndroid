package app.hearth

import app.hearth.canvas.CanvasPresenter
import app.hearth.canvas.CanvasPresenterDelegate
import app.hearth.chat.ChatPresenterDelegate
import app.hearth.chat.conversationMoved
import app.hearth.chat.followModels
import app.hearth.chat.isWriting
import app.hearth.chat.openAction
import app.hearth.chat.resetAction
import app.hearth.chat.stopDictation
import app.hearth.chat.stopSpeaking
import app.hearth.domain.CanvasReference
import app.hearth.domain.ConversationId
import app.hearth.domain.MessageId
import app.hearth.domain.ProjectId
import app.hearth.drawer.DrawerPresenter
import app.hearth.drawer.DrawerSearch
import app.hearth.drawer.DrawerPresenterDelegate
import app.hearth.lock.LockPresenter
import app.hearth.project.ProjectOutcome
import app.hearth.project.ProjectPresenterDelegate
import app.hearth.projectpicker.ProjectPickerPresenter
import app.hearth.projectpicker.ProjectPickerPresenterDelegate
import app.hearth.settings.SettingsPresenterDelegate
import app.hearth.settings.cloudProvidersAction
import app.hearth.settings.scheduleTaskAction
import app.hearth.settings.tasksPageAction
import app.hearth.shared.UndoPresenter
import app.hearth.tags.TagsPresenter
import app.hearth.voice.VoicePresenterDelegate
import app.hearth.voice.closedAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The screens that can fill the window. The chat list is not one: it opens over, or sits beside, the chat. */
enum class Screen { CHAT, SETTINGS, VOICE }

/**
 * Owns the presenters and decides which screen is showing.
 *
 * Presenters never speak to each other. Each tells the coordinator what the user asked for through its
 * delegate, and the coordinator calls whichever presenter must act on it.
 *
 * How the presenters are made is in `AppCoordinatorPresenters.kt`, and what the window and the rest of the phone ask
 * of the coordinator in `AppCoordinatorWindow.kt`, which is why some of the state here is `internal`.
 */
class AppCoordinator(
    dependencies: AppDependencies,
    // The app's own scope, so that a reply keeps streaming while the screen is rotated or in the background.
    internal val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) : ChatPresenterDelegate,
    DrawerPresenterDelegate,
    SettingsPresenterDelegate,
    VoicePresenterDelegate,
    ProjectPresenterDelegate,
    ProjectPickerPresenterDelegate,
    CanvasPresenterDelegate {
    internal val screenState = MutableStateFlow(Screen.CHAT)
    internal val drawerState = MutableStateFlow(false)
    internal val projectSheetState = MutableStateFlow<ProjectSheetKind?>(null)
    private val sideList = dependencies.sideList
    private val sideListState = MutableStateFlow(true)
    private val canvasState = MutableStateFlow(false)
    internal val readyState = MutableStateFlow(false)
    internal val tourState = MutableStateFlow(false)

    /** Whether the window is wide enough for the chat list to sit beside the chat, and how wide it is in dp. Only the root view can tell. */
    internal var isWide = false
    internal var windowWidth = 0f
    val screen: StateFlow<Screen> = screenState.asStateFlow()

    /**
     * Whether the settings have been read. Until they have, the window draws nothing: the lock, the theme and the
     * addresses all come from them, and a first frame drawn from the defaults would be wrong.
     */
    val isReady: StateFlow<Boolean> = readyState.asStateFlow()

    /** Whether the welcome tour is up, over the chat or over the settings. */
    val isTourShown: StateFlow<Boolean> = tourState.asStateFlow()

    /** Whether the chat list should be open as a drawer. It has no meaning on a wide screen, where the list sits beside the chat. */
    val isDrawerOpen: StateFlow<Boolean> = drawerState.asStateFlow()

    /**
     * Whether the chat list is shown beside the chat on a wide screen. It is there until the user puts it away,
     * and the choice is remembered from one launch to the next.
     */
    val isSideListShown: StateFlow<Boolean> = sideListState.asStateFlow()

    /** The sheet that is showing, if one is (`ProjectSheetKind`). One value drives them all, so that the picker can give way to the editor. */
    val projectSheet: StateFlow<ProjectSheetKind?> = projectSheetState.asStateFlow()

    /**
     * Whether the canvas is open. A wide window shows it beside the chat; a narrow one as a page over it. It
     * belongs to the chat it was opened from, so it closes whenever something else is put in front of the user.
     */
    val isCanvasOpen: StateFlow<Boolean> = canvasState.asStateFlow()
    val settingsStore = dependencies.settingsStore

    /** Read by the activity, which hands the sites' icons down to the replies' sources. */
    val siteIcons = dependencies.siteIcons
    private val syncStore = dependencies.syncStore
    private val cloudUsageStore = dependencies.cloudUsageStore
    private val savedData = dependencies.savedData
    internal val meaningSearch = dependencies.meaningSearch
    val modelStore = dependencies.modelStore
    val attachments = dependencies.attachments
    val projectFiles = dependencies.projectFiles
    val pictures = dependencies.pictures
    val profilePhotos = dependencies.profilePhotos

    /** What draws the camera's live picture in a voice conversation, and what asks the user for leave to use it. */
    val deviceCamera = dependencies.deviceCamera
    val cameraLeave = dependencies.cameraLeave

    /** Whether the app's window is in front of the user. Only the window can tell. */
    internal var isOnScreen = false

    /** Holds the latest delete back while its snackbar offers to undo it. */
    val undo = UndoPresenter()

    val lock = LockPresenter(isLockEnabled = { settingsStore.settings.value.isLockEnabled }, onLock = ::quieten)

    val chat = dependencies.chatPresenter(scope, undo, isLocked = { lock.isLocked.value }, isOnScreen = { isOnScreen })

    /** The canvas reads the open chat through closures, and is told nothing else of the chat screen. */
    val canvas = CanvasPresenter(
        messages = { chat.viewModel.value.conversation.messages },
        streamingMessageId = { chat.viewModel.value.let { if (it.isStreaming) it.conversation.messages.lastOrNull()?.id else null } },
    )

    /** Sync as the app lives with it: when it runs, what it tells the chat, and the phone's background job. */
    internal val sync = dependencies.appSync(scope, isOnScreen = { isOnScreen })
    val drawer = DrawerPresenter(
        scope,
        dependencies.conversationStore,
        dependencies.projectStore,
        undo,
        saveFolds = dependencies.drawerFolds.save,
        search = DrawerSearch.live(related = dependencies.meaningSearch::related),
        isOnScreen = { if (isWide) sideListState.value else drawerState.value },
    )
    private val loadDrawerFolds = dependencies.drawerFolds.load
    val project = dependencies.projectPresenter(scope)
    val projectPicker = ProjectPickerPresenter(scope, dependencies.projectStore, dependencies.conversationStore)
    val tags = TagsPresenter(scope, dependencies.conversationStore)
    val settings = dependencies.settingsPresenter(scope, undo, chat, sync)
    val voice = dependencies.voicePresenter(scope, chat)
    val tour = dependencies.tourPresenter(this)
    private val hasSeenTour = dependencies.tour.hasSeenTour

    /** Wires each presenter back to the coordinator and loads what was saved. Called once, as the app starts. */
    fun start() {
        chat.delegate = this
        drawer.delegate = this
        settings.delegate = this
        voice.delegate = this
        project.delegate = this
        projectPicker.delegate = this
        canvas.delegate = this
        tour.delegate = tourDelegate()
        connectTags()
        sync.connect(isWriting = { chat.isWriting(it) }, conversationsChangedRemotely = { chatsChangedRemotely(it) })
        connectMeaningSearch()
        scope.launch { chat.followModels() }
        scope.launch { load() }
        // The canvas follows the chat: a reply as it is written, and its piece going when the chat is changed.
        scope.launch {
            chat.viewModel
                .map { Triple(it.conversation.id, it.conversation.messages, it.isStreaming) }
                .distinctUntilChanged()
                .collect { canvas.chatChangedAction() }
        }
    }

    /**
     * Reads what was saved, off the main thread: first the settings and where the chat list was left, so that the
     * window can draw, then the chats, projects and memories. Sync starts only if every one of those was read; then
     * the server is asked for its models.
     */
    private suspend fun load() {
        settingsStore.load()
        meaningSearch.settingsLoaded()
        syncStore.load()
        cloudUsageStore.load()
        modelStore.cloud.load()
        sync.followSwitch()
        sideListState.value = !withContext(Dispatchers.IO) { sideList.isHidden() }
        drawer.restoreFoldsAction(withContext(Dispatchers.IO) { loadDrawerFolds() })
        lock.settingsLoadedAction()
        readyState.value = true
        val isLoaded = savedData.load()
        sync.savedDataLoaded(isLoaded)
        // With the saved chats and projects read, what is not yet read for searching by meaning can be. Not when they
        // could not all be read: a reading lets go of every chat and file it is not shown.
        if (isLoaded) meaningSearch.savedDataLoaded()
        meaningSearch.refresh()
        startTour(hasSeenTour)
        chat.refreshModelsAction()
    }

    /** Brings the chat to the front, putting away whatever was over it. */
    internal fun showChat() {
        if (screenState.value == Screen.VOICE) quietenVoice()
        closeCanvas()
        drawerState.value = false
        projectSheetState.value = null
        screenState.value = Screen.CHAT
    }

    /**
     * Opens the sheet that chooses a project for a chat, whether it was asked for from the chat list or from the
     * open chat's menu.
     */
    private fun presentProjectPicker(id: ConversationId) {
        // The open chat may not have been saved yet, in which case only its own copy knows its project.
        val open = chat.viewModel.value.conversation
        projectPicker.begin(id, unsavedProjectId = if (open.id == id) open.projectId else null)
        projectSheetState.value = ProjectSheetKind.PICKER
    }

    /** Puts the canvas away, if it is open. */
    internal fun closeCanvas() {
        if (canvasState.value) canvas.closeAction()
    }

    /** Opens the settings in place of the chat, and with it puts the canvas away. */
    private fun showSettings() {
        closeCanvas()
        drawerState.value = false
        screenState.value = Screen.SETTINGS
    }

    /** Nothing is heard, said or shown while the app is locked: anyone could be holding the phone. */
    private fun quieten() {
        closeCanvas()
        chat.stopSpeaking()
        chat.stopDictation()
        if (screenState.value == Screen.VOICE) {
            quietenVoice()
            screenState.value = Screen.CHAT
        }
    }

    /** Stops a voice conversation that is being put away: its camera first, then its listening and speaking. */
    private fun quietenVoice() {
        voice.closedAction()
        scope.launch { voice.halt() }
    }

    override fun chatPresenterDidRequestDrawer() {
        // With the canvas open and no room for all three columns, the list is put away to make room, so its
        // button brings it back by closing the canvas.
        val isCrowdedOut = isWide && canvasState.value && sideListState.value &&
            columns(windowWidth, isSideListShown = true, isCanvasOpen = true).sideListWidth == 0f
        if (isCrowdedOut) {
            closeCanvas()
            return
        }
        // Beside the chat the list is put away and brought back by the same button; as a drawer it only opens.
        if (isWide) {
            sideListState.value = !sideListState.value
            sideList.setHidden(!sideListState.value)
        } else {
            drawerState.value = true
        }
    }

    override fun chatPresenterDidRequestSettings() = showSettings()

    override fun chatPresenterDidRequestCloudProviders() {
        settings.cloudProvidersAction()
        showSettings()
    }

    override fun chatPresenterDidRequestVoice() = startVoice()

    override fun chatPresenterDidRequestProject(id: ConversationId) = presentProjectPicker(id)

    /** Opens a piece of a reply in the canvas: beside the chat on a wide window, as a page over it on a narrow one. */
    override fun chatPresenterDidRequestCanvas(reference: CanvasReference) {
        canvas.open(reference)
        canvasState.value = true
    }

    /** Opens a new scheduled task in the settings, asking what was written; without sync, the tasks page, which says why. */
    override fun chatPresenterDidRequestTask(question: String) {
        settings.scheduleTaskAction(question)
        showSettings()
    }

    override fun canvasPresenterDidClose() {
        canvasState.value = false
    }

    override fun voicePresenterDidFinish() {
        screenState.value = Screen.CHAT
    }

    override fun drawerPresenterDidSelect(id: ConversationId, messageId: MessageId?) {
        chat.openAction(id, messageId)
        drawerState.value = false
    }

    override fun drawerPresenterDidDelete(id: ConversationId) = chat.conversationDeleted(id)

    override fun drawerPresenterDidRename(id: ConversationId, title: String) = chat.conversationRenamed(id, title)

    override fun drawerPresenterDidRequestNewChat(projectId: ProjectId?) {
        chat.newChatAction(projectId)
        drawerState.value = false
    }

    override fun chatPresenterDidRequestNewProject() {
        project.begin()
        projectSheetState.value = ProjectSheetKind.EDITOR
    }

    override fun drawerPresenterDidRequestEditing(projectId: ProjectId) {
        project.begin(editing = projectId)
        projectSheetState.value = ProjectSheetKind.EDITOR
    }

    override fun drawerPresenterDidRequestProject(id: ConversationId) = presentProjectPicker(id)

    override fun projectPickerPresenterDidMove(id: ConversationId, projectId: ProjectId?) {
        chat.conversationMoved(id, projectId)
        projectSheetState.value = null
    }

    /** The picker gives way to the sheet that makes a project, which puts the chat in it once it is made. */
    override fun projectPickerPresenterDidRequestNewProject(id: ConversationId) {
        project.begin(adopting = id)
        projectSheetState.value = ProjectSheetKind.EDITOR
    }

    override fun projectPickerPresenterDidCancel() {
        projectSheetState.value = null
    }

    override fun projectPresenterDidFinish(outcome: ProjectOutcome) {
        projectSheetState.value = null
        when (outcome) {
            is ProjectOutcome.Cancelled, is ProjectOutcome.Updated -> Unit
            is ProjectOutcome.Created -> if (outcome.adopted != null) {
                // Made for a chat: the chat is told where it now belongs, and the list stays as it was.
                chat.conversationMoved(outcome.adopted, outcome.id)
            } else {
                // Made from the composer's + menu, for no chat in particular: the list opens the new project, ready
                // for its first chat.
                drawer.selectProjectAction(outcome.id)
            }
            // Its chats are back among all the others, so the list goes back to showing them all.
            is ProjectOutcome.Deleted -> if (drawer.selectedProjectId.value == outcome.id) drawer.allChatsAction()
        }
    }

    override fun drawerPresenterDidRequestSettings() = showSettings()

    override fun drawerPresenterDidRequestTasks() {
        settings.tasksPageAction()
        showSettings()
    }

    override fun settingsPresenterDidRequestTour() = showTourFromSettings()

    override fun settingsPresenterDidFinish() {
        screenState.value = Screen.CHAT
        // The addresses may have changed, so the models are asked for afresh.
        scope.launch { chat.refreshModelsAction() }
    }

    /**
     * With everything erased the app goes back to how it first opened: no sheet, every choice in the chat list
     * forgotten, an empty chat, and the models of the server it was built to start with.
     */
    override fun settingsPresenterDidErase() {
        // Whatever was waiting to be deleted is gone with everything else.
        undo.dropAction()
        closeCanvas()
        screenState.value = Screen.CHAT
        drawerState.value = false
        projectSheetState.value = null
        sideListState.value = true
        drawer.resetAction()
        scope.launch { chat.resetAction() }
    }
}
