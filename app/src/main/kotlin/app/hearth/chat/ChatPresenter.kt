package app.hearth.chat

import android.util.Log
import app.hearth.designsystem.HapticKind
import app.hearth.designsystem.Haptics
import app.hearth.domain.CanvasReference
import app.hearth.domain.ChatError
import app.hearth.domain.ChatInteractor
import app.hearth.domain.ChatModel
import app.hearth.domain.CloudUsageStore
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.ConversationStore
import app.hearth.domain.DictationProvider
import app.hearth.domain.ImageInteractor
import app.hearth.domain.MemoryStore
import app.hearth.domain.Message
import app.hearth.domain.MessageId
import app.hearth.domain.MessageRole
import app.hearth.domain.ModelStore
import app.hearth.domain.NotificationProvider
import app.hearth.domain.ProjectId
import app.hearth.domain.ProjectStore
import app.hearth.domain.ReplyStyle
import app.hearth.domain.ResearchInteractor
import app.hearth.domain.ServerSettings
import app.hearth.domain.SettingsStore
import app.hearth.domain.SpeechInteractor
import app.hearth.domain.ThinkingLevel
import app.hearth.domain.showingVersion
import app.hearth.shared.ErrorKind
import app.hearth.shared.ErrorViewConfiguration
import app.hearth.shared.UndoPresenter
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the chat asks of the coordinator: the screens it cannot open itself. */
interface ChatPresenterDelegate {
    fun chatPresenterDidRequestDrawer()
    fun chatPresenterDidRequestSettings()
    fun chatPresenterDidRequestVoice()

    /** A project is to be chosen for the chat. */
    fun chatPresenterDidRequestProject(id: ConversationId)

    /** A piece of a reply is to be opened in the canvas. */
    fun chatPresenterDidRequestCanvas(reference: CanvasReference)

    /** A scheduled task is to be made, asking [question]. */
    fun chatPresenterDidRequestTask(question: String)

    /** A new project is to be made. */
    fun chatPresenterDidRequestNewProject()
}

/**
 * Runs the conversation on screen: sends messages, streams replies into the view model and saves what arrives.
 *
 * The actions for attachments, editing, dictation, pictures, research, reading aloud, notifications, the canvas, the cloud plan's usage and the chat's menu, and the
 * making of a reply itself, are extensions in the files beside this one, which is why some of its state is `internal` and not `private`.
 */
class ChatPresenter(
    internal val scope: CoroutineScope,
    internal val dependencies: Dependencies,
    /** The time in milliseconds; a test may hand in a clock of its own. */
    internal val now: () -> Long = System::currentTimeMillis,
) {
    /** What the chat is run with. */
    class Dependencies(
        val chat: ChatInteractor,
        val speech: SpeechInteractor,
        val image: ImageInteractor,
        val research: ResearchInteractor,
        val dictation: DictationProvider,
        val notifications: NotificationProvider,
        val pictureWords: PictureWords,
        val noticeWords: ReplyNoticeWords,
        /** Squeezes a finished picture into a JPEG in Base64 for keeping. `null` if it is no picture. */
        val encodePicture: suspend (ByteArray) -> String?,
        val settingsStore: SettingsStore,
        val modelStore: ModelStore,
        val conversationStore: ConversationStore,
        val memoryStore: MemoryStore,
        val projectStore: ProjectStore,
        /** How much of the cloud plan is used, for the ring in the bar. */
        val cloudUsageStore: CloudUsageStore,
        /** Whether the app is locked, in which case nothing is read aloud. */
        val isLocked: () -> Boolean,
        /** Whether the app is in front of the user at this moment. */
        val isOnScreen: () -> Boolean,
        /** Plays a haptic, if haptics are wanted. A test may hand in its own. */
        val haptic: (HapticKind) -> Unit = Haptics::play,
        /** Holds a deleted chat back while the delete can be undone. */
        val undo: UndoPresenter = UndoPresenter(),
    )

    internal val state = MutableStateFlow(ChatViewModel())
    val viewModel: StateFlow<ChatViewModel> = state.asStateFlow()
    var delegate: ChatPresenterDelegate? = null

    /** The dictation under way, if any. */
    internal var dictationJob: Job? = null

    /** The reading aloud under way, if any. */
    internal var speakJob: Job? = null

    /** The message being sent and answered, with the naming and suggestions that follow the answer. */
    private var turnJob: Job? = null

    /**
     * How many conversations have been put on screen. A turn notes the count as it begins; if the count has moved on
     * by the time it ends, its conversation was left meanwhile, even if it is the one open again.
     */
    internal var visit = 0

    /** Conversations deleted while open. A turn of theirs that winds up afterwards must not write them back. */
    internal val deleted = mutableSetOf<ConversationId>()

    /** The naming of a chat begun by voice, which runs on after its turn and is settled before the chat is deleted. */
    internal var namingJob: Job? = null

    /** The failure of the last asking for the models, if it failed: while the banner shows it, retry asks for them again. */
    private var modelRefreshError: ErrorViewConfiguration? = null

    /**
     * What was typed and not sent in each chat other than the open one, kept while the app runs, so that each chat
     * has its own draft to come back to and none follows the user into another.
     */
    internal val drafts = mutableMapOf<ConversationId, String>()

    // Models

    /** Asks the server for its models afresh and makes sure one that it still offers is selected. */
    suspend fun refreshModelsAction() {
        try {
            dependencies.modelStore.refresh(dependencies.settingsStore.settings.value)
            state.update { it.copy(error = null) }
            modelRefreshError = null
        } catch (failure: ChatError.ServerNotConfigured) {
            // The empty state invites the user to add a server; no error is shown for it.
        } catch (failure: ChatError) {
            Log.e(TAG, "Refreshing models failed: ${failure.javaClass.simpleName}")
            val error = ErrorViewConfiguration.from(failure)
            modelRefreshError = error
            state.update { it.copy(error = error) }
        }
        selectAvailableModel()
    }

    // Conversation

    fun draftAction(text: String) = state.update { it.copy(draft = text) }

    /** Sends what is in the composer, with its attachments. Sending an edited message drops what it replaces first. */
    fun sendAction() {
        val current = state.value
        if (!current.canSend || current.isStreaming) return
        val message = Message(
            role = MessageRole.USER,
            text = current.draft.trim(),
            images = current.pendingImages,
            documents = current.pendingDocuments,
            createdAt = now(),
        )
        stopDictation()
        discardEditedMessages()
        state.update { it.copy(draft = "", pendingImages = emptyList(), pendingDocuments = emptyList()) }
        turnJob = scope.launch {
            when {
                current.isPictureMode -> submitPicture(message)
                // Research is of a question in words; a message that is only a photo or a file is answered as usual.
                isResearchChosen && message.text.isNotEmpty() -> submitResearch(message)
                else -> submit(message)
            }
        }
    }

    /** Sends one of the suggested questions as the next message. */
    fun followUpAction(question: String) {
        if (state.value.isStreaming) return
        val message = Message(role = MessageRole.USER, text = question, createdAt = now())
        // While research is chosen for the chat, a suggested question is researched like a typed one.
        turnJob = scope.launch { if (isResearchChosen) submitResearch(message) else submit(message) }
    }

    /**
     * Sends what was said, as a voice conversation does, and returns when the reply is complete.
     *
     * @param images The picture taken as the words ended, if the camera was on. It is kept on the message like any attached photo.
     */
    suspend fun submitSpoken(text: String, images: List<String> = emptyList(), onDelta: (String) -> Unit) {
        val message = Message(role = MessageRole.USER, text = text, images = images, createdAt = now())
        val job = scope.launch { submit(message, ReplyStyle.VOICE, onDelta) }
        turnJob = job
        job.join()
    }

    /** Stops a reply on its way, and with it any reading of that reply aloud. What has arrived is kept. */
    fun stopAction() {
        turnJob?.cancel()
        stopSpeaking()
    }

    /** Stops a reply and returns once what arrived has been written down. */
    suspend fun stopAndWait() {
        turnJob?.cancelAndJoin()
        stopSpeaking()
    }

    /** Makes a chat that has not yet begun private, or ordinary again. A private chat neither uses nor adds to memory. */
    fun togglePrivateAction() = state.update {
        if (it.conversation.messages.isEmpty()) it.copy(conversation = it.conversation.copy(isPrivate = !it.conversation.isPrivate)) else it
    }

    /** Repeats what failed: fetching the models if that is what failed or there are none, otherwise the last reply. */
    fun retryAction() {
        // The very failure on show, not one like it: a reply that failed since is asked for again.
        val isModelRefreshOwed = state.value.error.let { it != null && it === modelRefreshError }
        state.update { it.copy(error = null) }
        if (isModelRefreshOwed || dependencies.modelStore.models.value.isEmpty()) {
            scope.launch { refreshModelsAction() }
        } else {
            regenerateAction()
        }
    }

    /** Asks for another reply to the same message. The last reply is kept behind the new one as an earlier version. */
    fun regenerateAction() {
        val current = state.value
        if (current.isStreaming) return
        val previous = current.conversation.messages.lastOrNull()?.takeIf { it.role == MessageRole.ASSISTANT }
        val messages = if (previous != null) current.conversation.messages.dropLast(1) else current.conversation.messages
        val asked = messages.lastOrNull()?.takeIf { it.role == MessageRole.USER } ?: return
        // A picture is asked for again from the picture server, not from the chat model.
        if (previous?.isPicture == true || (previous == null && current.isPictureMode)) {
            state.update { it.copy(conversation = it.conversation.copy(messages = messages.dropLast(1))) }
            turnJob = scope.launch {
                try {
                    submitPicture(asked)
                } finally {
                    // Reached as well when the attempt is stopped, which is when a cancelled coroutine can write nothing.
                    withContext(NonCancellable) { restorePicture(previous, asked) }
                }
            }
            return
        }
        val model = current.selectedModel ?: return
        // A report is researched again, not answered from what the model already knows.
        val isResearch = previous?.isResearch == true || (previous == null && isResearchChosen)
        state.update { it.copy(conversation = it.conversation.copy(messages = messages)) }
        turnJob = scope.launch {
            if (isResearch) research(model, previous) else reply(model, ReplyStyle.CHAT, previous)
            suggestFollowUps(model)
        }
    }

    /** Shows another version of a reply that was asked for more than once. */
    fun selectVersionAction(index: Int, id: MessageId) {
        val current = state.value
        val message = current.conversation.messages.firstOrNull { it.id == id }
        if (current.isStreaming || message == null) return
        stopSpeaking()
        state.update { it.copy(followUps = emptyList(), conversation = it.conversation.replacing(message.showingVersion(index))) }
        scope.launch { save(state.value.conversation) }
    }

    /**
     * Starts afresh, with an empty composer. Anything half written stays with the chat it was written in.
     *
     * [projectId] is the project the new chat belongs to; `null` for an ordinary chat.
     */
    fun newChatAction(projectId: ProjectId? = null) = show(Conversation(modelId = state.value.selectedModel?.id, projectId = projectId))

    /** Opens a saved conversation, and with it the model it was last held with if the server still has it. */
    fun selectConversationAction(id: ConversationId) {
        if (id == state.value.conversation.id) return
        val conversation = dependencies.conversationStore.conversation(id) ?: return
        show(conversation)
        dependencies.modelStore.model(conversation.modelId)?.let { model -> state.update { it.copy(selectedModel = model) } }
    }

    /** A conversation deleted while it is open is replaced by a fresh one. */
    fun conversationDeleted(id: ConversationId) {
        // Noted for every deletion: a chat just left may still have a turn winding up.
        deleted += id
        if (id != state.value.conversation.id) return
        newChatAction()
    }

    /** Keeps the open conversation in step when it is renamed. */
    fun conversationRenamed(id: ConversationId, title: String) = state.update {
        if (it.conversation.id == id) it.copy(conversation = it.conversation.copy(title = title)) else it
    }

    /** Chooses the model for this and later chats. */
    fun selectModelAction(model: ChatModel) {
        state.update { it.copy(selectedModel = model) }
        updateSettings { it.copy(defaultModelId = model.id) }
    }

    /** Sets how hard a model that reasons should think, for this and later chats. */
    fun thinkingLevelAction(level: ThinkingLevel) = updateSettings { it.copy(thinkingLevel = level) }

    /** Has every message searched for, or stops that. Only a model that cannot ask for a search itself is given the switch. */
    fun toggleSearchAction() = state.update { it.copy(isSearchForced = !it.isSearchForced) }

    fun dismissErrorAction() = state.update { it.copy(error = null) }

    fun drawerAction() = delegate?.chatPresenterDidRequestDrawer() ?: Unit

    fun settingsAction() = delegate?.chatPresenterDidRequestSettings() ?: Unit

    fun voiceAction() = delegate?.chatPresenterDidRequestVoice() ?: Unit

    // Internals

    /** Writes a change to the settings the composer can reach: the model, the thinking level, reading aloud. */
    internal fun updateSettings(change: (ServerSettings) -> ServerSettings) {
        val changed = change(dependencies.settingsStore.settings.value)
        // Undispatched, so that the change is shown before this returns; only the write waits for the disk.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                dependencies.settingsStore.update(changed)
            } catch (failure: IOException) {
                Log.e(TAG, "Saving the settings failed: ${failure.javaClass.simpleName}")
                state.update { it.copy(error = ErrorViewConfiguration(ErrorKind.SETTINGS_SAVE_FAILED)) }
            }
        }
    }

    /**
     * Puts a conversation on screen, stopping whatever the one before was doing. A half-written draft stays with the
     * chat it was written in, and the chat shown gets back its own, if it had one. A message being edited is not a
     * draft: it is let go of.
     */
    private fun show(conversation: Conversation) {
        stopAction()
        visit += 1
        // A chat put on screen is not a deleted one: its deletion was undone.
        deleted -= conversation.id
        stopDictation()
        val leaving = state.value
        if (leaving.editingMessageId == null && leaving.draft.isNotEmpty()) drafts[leaving.conversation.id] = leaving.draft else drafts.remove(leaving.conversation.id)
        val draft = drafts.remove(conversation.id).orEmpty()
        state.update {
            it.copy(
                conversation = conversation,
                draft = draft,
                pendingImages = emptyList(),
                pendingDocuments = emptyList(),
                editingMessageId = null,
                followUps = emptyList(),
                memoryNotice = null,
                hasSearchFailed = false,
                error = null,
                isStreaming = false,
                // Research is chosen for one chat at a time, so that another is never researched by accident.
                isResearchMode = false,
                researchStep = null,
            )
        }
    }

    /** Keeps the chosen model while the server still offers it, otherwise falls back to the default or the first. */
    private fun selectAvailableModel() {
        val models = dependencies.modelStore.models.value
        val wanted = state.value.selectedModel?.id ?: dependencies.settingsStore.settings.value.defaultModelId
        state.update { it.copy(selectedModel = models.firstOrNull { model -> model.id == wanted } ?: models.firstOrNull()) }
    }

    internal companion object {
        const val TAG = "ChatPresenter"
    }
}
