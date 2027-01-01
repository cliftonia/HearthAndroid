package app.hearth.chat

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.hearth.designsystem.HapticEffect
import app.hearth.designsystem.HapticKind
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HearthIconButton
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.ChatModel
import app.hearth.domain.ServerSettings
import app.hearth.integrations.AttachmentLoader
import app.hearth.shared.customProviderName
import app.hearth.shared.modelLabels
import app.hearth.shared.rememberMicrophoneRequest
import app.hearth.shared.shortName

/** How much larger the composer stands while a finger rests on it. */
private const val HELD_SCALE = 1.06f

/**
 * How much of the card colour the composer keeps. It floats over the conversation, and the rest lets what scrolls
 * beneath show through without making what is typed hard to read.
 */
private const val COMPOSER_ALPHA = 0.84f

/** Where a message is written, with the controls that shape the reply. */
@Composable
fun ComposerFooter(
    viewModel: ChatViewModel,
    models: List<ChatModel>,
    settings: ServerSettings,
    presenter: ChatPresenter,
    attachments: AttachmentLoader,
    modifier: Modifier = Modifier,
) {
    val spacing = HearthTheme.spacing
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val requestMicrophone = rememberMicrophoneRequest()
    var isFocused by remember { mutableStateOf(false) }
    var isModelSheetOpen by remember { mutableStateOf(false) }
    // At rest the composer is a single row. It opens out, showing its options, while a message is being written,
    // and stays so while a model is being chosen for it.
    val isExpanded = isFocused || viewModel.draft.isNotEmpty() || isModelSheetOpen
    // Whether the composer is being held down to talk, so the recording row shows in place of its own.
    val isHeld = viewModel.holdToTalk.isActive
    val field = rememberDraftField(viewModel.draft, presenter::draftAction)
    val placeholder = placeholderWords(viewModel, settings, isExpanded)
    val takeKeyboard = {
        focusRequester.requestFocus()
        keyboard?.show()
        Unit
    }
    ComposerEffects(viewModel, presenter, field, takeKeyboard)
    // The moment a finger rests on it the composer grows a little, and stays so for as long as it is held.
    var isPressed by remember { mutableStateOf(false) }
    ComposerSurface(isRaised = isPressed || isHeld, isExpanded = isExpanded, presenter, attachments, modifier) {
        if (viewModel.editingMessageId != null) EditingRow(presenter::cancelEditAction)
        PendingAttachments(viewModel, presenter, Modifier.padding(start = spacing.m, bottom = spacing.m))
        ComposerPrompts(viewModel, presenter)
        // The recording row lies over the composer's own row, which stays in place so the field keeps its identity.
        Box {
            // While held, the composer's own row can be neither seen nor read out, and the row over it takes its touches.
            val concealed = if (isHeld) Modifier.alpha(0f).clearAndSetSemantics { } else Modifier
            ComposerLayout(isCompact = !isExpanded, modifier = concealed) {
                Box(propagateMinConstraints = true) {
                    DraftTextField(field, placeholder, focusRequester, onFocusChange = { isFocused = it }, onSend = presenter::returnAction)
                    // Lies over the resting field: a tap gives the field the keyboard as before, and a hold starts
                    // recording. Once the composer has opened out, touches go straight to the field.
                    if (!isExpanded) {
                        Box(
                            Modifier.matchParentSize().holdToTalkTouch(
                                onTap = takeKeyboard,
                                onPressChanged = { isPressed = it },
                                onHoldBegan = { presenter.holdToTalkBeganAction(requestMicrophone) },
                                onHoldEnded = presenter::holdToTalkEndedAction,
                            ),
                        )
                    }
                }
                LeadingControls(viewModel, settings, presenter, attachments, isExpanded) { chipModifier ->
                    ComposerModelChip(viewModel, settings, chosenModelLabel(viewModel, models, presenter), chipModifier) { isModelSheetOpen = true }
                }
                TrailingControls(viewModel, settings, presenter)
            }
            if (isHeld) HoldToTalkRow(viewModel.voiceLevel, presenter::holdToTalkEndedAction, Modifier.matchParentSize())
        }
    }
    if (isModelSheetOpen) ModelPickerSheet(viewModel, models, settings, presenter) { isModelSheetOpen = false }
}

/** What the empty field says, which is also how it is read out. */
@Composable
private fun placeholderWords(viewModel: ChatViewModel, settings: ServerSettings, isExpanded: Boolean): String = stringResource(
    composerPlaceholder(
        ComposerPlaceholderState(
            isPictureMode = viewModel.isPictureMode,
            hasPendingImages = viewModel.pendingImages.isNotEmpty(),
            hasPicture = viewModel.conversation.messages.any { it.isPicture },
            isResearchChosen = viewModel.isResearchChosen(settings),
            isExpanded = isExpanded,
            hasMessages = viewModel.conversation.messages.isNotEmpty(),
        ),
    ),
)

/** What the composer does of itself as the chat changes: where the keyboard goes, and what is felt. */
@Composable
private fun ComposerEffects(viewModel: ChatViewModel, presenter: ChatPresenter, field: DraftField, takeKeyboard: () -> Unit) {
    val focusManager = LocalFocusManager.current
    val isRecordingHeld = viewModel.holdToTalk.isRecording
    // A different conversation starts with the composer at rest.
    LaunchedEffect(viewModel.conversation.id) { focusManager.clearFocus() }
    // Words dictated by holding, or written by a saved prompt, are there to be read and sent, so the composer opens
    // out with the keyboard.
    var shownDictatedCount by remember { mutableIntStateOf(viewModel.insertedDraftCount) }
    LaunchedEffect(viewModel.insertedDraftCount) {
        if (viewModel.insertedDraftCount != shownDictatedCount) {
            shownDictatedCount = viewModel.insertedDraftCount
            // The cursor goes after what was put there, ready for more to be typed.
            field.moveCursorToEnd()
            takeKeyboard()
        }
    }
    // Choosing Edit puts the message in the field to be changed, so the field takes the keyboard at once.
    LaunchedEffect(viewModel.editingMessageId) {
        if (viewModel.editingMessageId != null) {
            field.moveCursorToEnd()
            takeKeyboard()
        }
    }
    // An alert asking for the microphone, or the app being left, may swallow the lift of the finger.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { presenter.holdToTalkEndedAction() }
    HapticEffect(HapticKind.LIGHT, viewModel.isPictureMode)
    // Felt when the composer, held, begins to listen, and again when it stops.
    HapticEffect(HapticKind.LIGHT, isRecordingHeld) { _, isRecording -> isRecording }
    HapticEffect(HapticKind.SOFT, isRecordingHeld) { wasRecording, _ -> wasRecording }
}

/**
 * The card the composer is drawn on, floating over the conversation. It stands a little larger while [isRaised], and
 * takes what is dropped on it.
 */
@Composable
private fun ComposerSurface(
    isRaised: Boolean,
    isExpanded: Boolean,
    presenter: ChatPresenter,
    attachments: AttachmentLoader,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    var isDropHovering by remember { mutableStateOf(false) }
    val heldScale by animateFloatAsState(
        if (isRaised) HELD_SCALE else 1f,
        spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessHigh),
        label = "heldScale",
    )
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.xl, vertical = spacing.m)
            .graphicsLayer {
                scaleX = heldScale
                scaleY = heldScale
            }
            // Touches stop here, so that the conversation beneath is not scrolled through it.
            .pointerInput(Unit) { }
            // See-through, so the conversation that scrolls on beneath the composer shows faintly through it.
            .background(colors.card.copy(alpha = COMPOSER_ALPHA), HearthTheme.shapes.composer)
            // Its edge turns the brand colour while something it can take is held over it.
            .border(HearthTheme.strokes.hairline, if (isDropHovering) colors.pine else colors.line, HearthTheme.shapes.composer)
            .takesDrops(attachments, onHovering = { isDropHovering = it }) { text, shared ->
                presenter.receiveSharedAction(text, shared.images, shared.documents, shared.unreadableCount)
            }
            .padding(start = spacing.m, end = spacing.m, top = if (isExpanded) spacing.xl else spacing.s, bottom = spacing.s),
        content = content,
    )
}

/** Says that a message already sent is being changed, with the way out of changing it. */
@Composable
private fun EditingRow(onCancel: () -> Unit) {
    val colors = HearthTheme.colors
    Row(Modifier.padding(start = HearthTheme.spacing.m), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.composer_editing), color = colors.pine, style = HearthTheme.type.footnote, modifier = Modifier.weight(1f))
        HearthIconButton(Icons.Outlined.Close, stringResource(R.string.composer_cancel_edit), tint = colors.mute, onClick = onCancel)
    }
}

/** The controls after the field: dictating, and sending or talking. */
@Composable
private fun TrailingControls(viewModel: ChatViewModel, settings: ServerSettings, presenter: ChatPresenter) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        DictationButton(viewModel.isDictating, presenter)
        SendButton(viewModel, canTalk = settings.speechUrl != null, presenter = presenter)
    }
}

/** The controls before the field's own: what can be attached or switched on, and, once opened out, the model. */
@Composable
private fun LeadingControls(
    viewModel: ChatViewModel,
    settings: ServerSettings,
    presenter: ChatPresenter,
    attachments: AttachmentLoader,
    isExpanded: Boolean,
    modelChip: @Composable (Modifier) -> Unit,
) {
    val model = viewModel.selectedModel
    val isPictureMode = viewModel.isPictureMode
    val isResearchChosen = viewModel.isResearchChosen(settings)
    val personas by presenter.personas.collectAsStateWithLifecycle()
    Row(verticalAlignment = Alignment.CenterVertically) {
        AttachMenu(
            // A photo can be shown to a model that sees, or handed to the picture server to change or enlarge.
            canSee = model?.canSee == true || isPictureMode,
            canMakePictures = settings.imageUrl != null,
            isPictureMode = isPictureMode,
            isResearching = isResearchChosen.takeIf { settings.searchUrl != null },
            isReadingAloud = settings.isAutoReadEnabled.takeIf { settings.speechUrl != null },
            presenter = presenter,
            attachments = attachments,
            personas = personaChoices(viewModel, personas, presenter::choosePersonaAction),
        )
        // Shows that the next message asks for a picture; tapping it goes back to chatting.
        if (isPictureMode) {
            ComposerToggle(Icons.Filled.Brush, stringResource(R.string.picture_mode), true, presenter::togglePictureModeAction)
            // A photo to change is added from here, with no trip back to the plus button.
            PicturePhotoButton(presenter, attachments)
        }
        if (isExpanded) modelChip(Modifier.weight(1f, fill = false))
        // A model that can call tools searches when it sees fit; any other must be told to.
        val mustBeToldToSearch = model != null && !model.canUseTools && settings.searchUrl != null
        if (isExpanded && !isPictureMode && mustBeToldToSearch) {
            ComposerToggle(Icons.Outlined.Language, stringResource(R.string.composer_search), viewModel.isSearchForced, presenter::toggleSearchAction)
        }
    }
}

/** The chosen model, called as the picker calls it: one that shares its name with another says where it is found. */
@Composable
private fun chosenModelLabel(viewModel: ChatViewModel, models: List<ChatModel>, presenter: ChatPresenter): String? =
    viewModel.selectedModel?.let { modelLabels(models, customProviderName(presenter.cloudProviders))[it.id] }

/** The model the next message goes to, or the one that makes the next picture, with the effort shown beside it. */
@Composable
private fun ComposerModelChip(viewModel: ChatViewModel, settings: ServerSettings, modelLabel: String?, modifier: Modifier, onClick: () -> Unit) {
    val model = viewModel.selectedModel
    val isPictureMode = viewModel.isPictureMode
    val isResearchChosen = viewModel.isResearchChosen(settings)
    ModelChip(
        name = when {
            !isPictureMode -> modelLabel ?: model?.displayName ?: stringResource(R.string.chat_no_model)
            else -> viewModel.selectedPictureModel(settings)?.shortName() ?: stringResource(R.string.picture_section)
        },
        // Research is shown whenever it is switched on, a thinking level only for a model that thinks.
        effort = when {
            isPictureMode -> ""
            isResearchChosen || model?.canThink == true -> viewModel.effortChoice(settings).title(canThink = model?.canThink == true)
            else -> ""
        },
        label = stringResource(if (isPictureMode) R.string.picture_model_picker else R.string.chat_model_picker),
        modifier = modifier.padding(horizontal = HearthTheme.spacing.xs),
        isEffortProminent = isResearchChosen,
        onClick = onClick,
    )
}

/**
 * Arranges the composer's field, its leading controls and its trailing controls, given in that order.
 *
 * At rest the three sit in one row. While a message is being written the field takes a row of its own above the
 * controls. The field is the same element in both, so it keeps the keyboard as the arrangement changes.
 *
 * The leading controls are offered only the room the trailing ones leave, so a long model name is shortened
 * instead of running under them.
 *
 * The controls are never given up for height. Where there is not room for two rows, as on a phone held sideways
 * with the keyboard up, the one row is kept; and the field is given only the height the controls leave, past
 * which it scrolls.
 */
@Composable
private fun ComposerLayout(isCompact: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier.fillMaxWidth()) { measurables, constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val trailing = measurables[2].measure(loose)
        val leading = measurables[1].measure(loose.copy(maxWidth = (width - trailing.width).coerceAtLeast(0)))
        val controlsHeight = maxOf(leading.height, trailing.height)
        val rowGap = HearthTheme.spacing.xs.roundToPx()
        val hasRoomForTwoRows = HearthTheme.sizes.fieldMinHeight.roundToPx() + rowGap + controlsHeight <= constraints.maxHeight
        val isOneRow = isCompact || !hasRoomForTwoRows
        val gap = if (isOneRow) 0 else rowGap
        val fieldWidth = if (isOneRow) (width - leading.width - trailing.width).coerceAtLeast(0) else width
        val fieldMaxHeight = if (isOneRow || !constraints.hasBoundedHeight) constraints.maxHeight else constraints.maxHeight - gap - controlsHeight
        val field = measurables[0].measure(loose.copy(minWidth = fieldWidth, maxWidth = fieldWidth, maxHeight = fieldMaxHeight.coerceAtLeast(0)))
        val height = if (isOneRow) maxOf(field.height, controlsHeight) else field.height + gap + controlsHeight
        layout(width, height) {
            val controlsTop = height - controlsHeight
            field.placeRelative(if (isOneRow) leading.width else 0, if (isOneRow) (height - field.height) / 2 else 0)
            leading.placeRelative(0, controlsTop + (controlsHeight - leading.height) / 2)
            trailing.placeRelative(width - trailing.width, controlsTop + (controlsHeight - trailing.height) / 2)
        }
    }
}
