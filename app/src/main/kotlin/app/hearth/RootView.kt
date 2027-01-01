package app.hearth

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.canvas.CanvasLayout
import app.hearth.canvas.CanvasScreen
import app.hearth.chat.ChatScreen
import app.hearth.chat.MarkdownSection
import app.hearth.designsystem.HearthTheme
import app.hearth.designsystem.fadeThrough
import app.hearth.drawer.DrawerContent
import app.hearth.project.ProjectSheet
import app.hearth.projectpicker.ProjectPickerSheet
import app.hearth.tags.TagsSheet
import app.hearth.settings.SettingsScreen
import app.hearth.shared.UnlockMethodKind
import app.hearth.shared.UndoSnackbarHost
import app.hearth.voice.VoiceScreen
import app.hearth.tour.TourScreen

/**
 * Lays out whichever screen the coordinator says is showing, with the chat list as a drawer on a phone and
 * as a column of its own on anything wide, where the chat's menu button puts it away and brings it back.
 * The canvas, when it is open, is a column beside the chat on anything wide and a page over it on a phone.
 * Also decides what the back button does, and raises the project sheets over it all.
 *
 * [authenticate] asks the phone to confirm who is holding it, and reports whether it did; [unlockMethod] is what it
 * will ask for.
 */
@Composable
internal fun RootView(coordinator: AppCoordinator, unlockMethod: UnlockMethodKind, authenticate: (onResult: (Boolean) -> Unit) -> Unit) {
    val screen by coordinator.screen.collectAsStateWithLifecycle()
    val isDrawerOpen by coordinator.isDrawerOpen.collectAsStateWithLifecycle()
    val isSideListShown by coordinator.isSideListShown.collectAsStateWithLifecycle()
    val projectSheet by coordinator.projectSheet.collectAsStateWithLifecycle()
    val isCanvasOpen by coordinator.isCanvasOpen.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    DrawerSync(coordinator, drawerState, isDrawerOpen, isCanvasOpen)
    val back = rememberBackGestures(coordinator, screen, isDrawerOpen, isCanvasOpen)

    // Under the project editor everything is still there, but a screen reader is not led into it.
    val isEditingProject = projectSheet == ProjectSheetKind.EDITOR
    val hiddenBehindEditor = if (isEditingProject) Modifier.clearAndSetSemantics { } else Modifier
    BoxWithConstraints(Modifier.fillMaxSize().background(HearthTheme.colors.paper).then(hiddenBehindEditor)) {
        // On a tablet or an unfolded phone the chat list sits beside the conversation until it is put away.
        val isWide = maxWidth >= HearthTheme.sizes.wideLayoutMinWidth
        val width = maxWidth.value
        SideEffect { coordinator.widthChanged(isWide, width) }
        val insets = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
        val screens: @Composable (Modifier) -> Unit = { modifier ->
            Screens(coordinator, screen, back.settings, unlockMethod, authenticate, modifier)
        }
        if (isWide) {
            // The canvas has half of the room beside the chat list, and the list gives way while there is not room for all three.
            WideLayout(coordinator, coordinator.columns(width, isSideListShown, isCanvasOpen), back, screens)
        } else {
            NarrowLayout(coordinator, drawerState, canOpenDrawer = screen == Screen.CHAT && !isCanvasOpen, isCanvasOpen, screens)
            CanvasPage(coordinator, isCanvasOpen, back)
        }
        // Offers to undo the latest delete, over whatever is showing and clear of the keyboard and the system bars.
        UndoSnackbarHost(coordinator.undo, Modifier.align(Alignment.BottomCenter).then(insets))
    }
    // The project sheets rise over whatever is showing, the chat list included.
    when (projectSheet) {
        ProjectSheetKind.EDITOR -> ProjectSheet(coordinator.project)
        ProjectSheetKind.PICKER -> ProjectPickerSheet(coordinator.projectPicker)
        ProjectSheetKind.TAGS -> TagsSheet(coordinator.tags)
        null -> Unit
    }
    // The welcome tour rises over the chat on a new install, and over the settings from its row there.
    val isTourShown by coordinator.isTourShown.collectAsStateWithLifecycle()
    if (isTourShown) TourScreen(coordinator.tour)
}

/** Keeps the drawer and the coordinator in step, and puts the keyboard away under what opens over it. */
@Composable
private fun DrawerSync(coordinator: AppCoordinator, drawerState: DrawerState, isDrawerOpen: Boolean, isCanvasOpen: Boolean) {
    val focusManager = LocalFocusManager.current
    // The coordinator says when the drawer should be open; a swipe by hand is reported back to it.
    LaunchedEffect(isDrawerOpen) {
        if (isDrawerOpen) {
            focusManager.clearFocus()
            drawerState.open()
        } else {
            drawerState.close()
        }
    }
    LaunchedEffect(drawerState.currentValue) { coordinator.drawerChanged(drawerState.currentValue == DrawerValue.Open) }
    // The canvas takes the whole of a narrow window, so the keyboard under it is put away as it opens.
    LaunchedEffect(isCanvasOpen) { if (isCanvasOpen) focusManager.clearFocus() }
}

/** The screen that is showing. One gives way to another by Material's fade through: they are not one inside the other. */
@Composable
private fun Screens(
    coordinator: AppCoordinator,
    screen: Screen,
    settingsBack: BackPreview,
    unlockMethod: UnlockMethodKind,
    authenticate: (onResult: (Boolean) -> Unit) -> Unit,
    modifier: Modifier,
) {
    // On a phone the chat runs on beneath the status bar and keeps its header clear of it itself; the other screens
    // are held below it.
    val topInset = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
    AnimatedContent(targetState = screen, modifier = modifier, transitionSpec = { fadeThrough() }, label = "screen") { shown ->
        when (shown) {
            Screen.CHAT -> ChatScreen(
                coordinator.chat,
                coordinator.settingsStore,
                coordinator.modelStore,
                coordinator.attachments,
                coordinator.pictures,
                Modifier.fillMaxSize(),
            )
            Screen.SETTINGS -> SettingsScreen(
                coordinator.settings,
                coordinator.profilePhotos,
                authenticate,
                unlockMethod,
                Modifier.fillMaxSize().then(topInset).backPreview(settingsBack),
            )
            Screen.VOICE -> VoiceScreen(coordinator.voice, coordinator.deviceCamera, coordinator.cameraLeave, Modifier.fillMaxSize().then(topInset))
        }
    }
}

/** The canvas. A document in it is laid out by the chat's own renderer, which the canvas itself knows nothing of. */
@Composable
private fun CanvasPane(coordinator: AppCoordinator, modifier: Modifier, canMakePage: Boolean, isFullScreen: Boolean) {
    CanvasScreen(coordinator.canvas, { MarkdownSection(it) }, modifier, canMakePage, isFullScreen)
}

/** A wide window: the chat list, the screen and the canvas side by side, each in a column of the width it is given. */
@Composable
private fun WideLayout(
    coordinator: AppCoordinator,
    columns: CanvasLayout.Columns,
    back: BackGestures,
    screens: @Composable (Modifier) -> Unit,
) {
    val chat by coordinator.chat.viewModel.collectAsStateWithLifecycle()
    val insets = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
    val divider: @Composable () -> Unit = { Box(Modifier.width(HearthTheme.strokes.hairline).fillMaxHeight().background(HearthTheme.colors.line)) }
    Row(insets) {
        if (columns.sideListWidth > 0f) {
            DrawerContent(
                coordinator.drawer,
                chat.conversation.id,
                coordinator.settingsStore,
                coordinator.modelStore,
                Modifier.width(columns.sideListWidth.dp),
            )
            divider()
        }
        screens(Modifier.weight(1f))
        if (columns.canvasWidth > 0f) {
            divider()
            CanvasPane(coordinator, Modifier.width(columns.canvasWidth.dp).fillMaxHeight().fadedByBack(back), canMakePage = true, isFullScreen = false)
        }
    }
}

/** A narrow window: the screen, with the chat list as a drawer over it. */
@Composable
private fun NarrowLayout(
    coordinator: AppCoordinator,
    drawerState: DrawerState,
    canOpenDrawer: Boolean,
    isCanvasOpen: Boolean,
    screens: @Composable (Modifier) -> Unit,
) {
    val chat by coordinator.chat.viewModel.collectAsStateWithLifecycle()
    val isDrawerOpen by coordinator.isDrawerOpen.collectAsStateWithLifecycle()
    val sideAndBottomInsets = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = canOpenDrawer,
        // Under the canvas the chat is still there, as it was left, but a screen reader is not led into it.
        modifier = if (isCanvasOpen) Modifier.clearAndSetSemantics { } else Modifier,
        drawerContent = {
            // Given the drawer's state, the sheet follows a back gesture as it is made and closes on it.
            ModalDrawerSheet(
                drawerState = drawerState,
                drawerContainerColor = HearthTheme.colors.paper,
                // No tint from elevation: the drawer is the same paper as the fade under its floating buttons.
                drawerTonalElevation = 0.dp,
                modifier = Modifier.widthIn(max = HearthTheme.sizes.drawerWidth),
            ) {
                // Inside a project's chats, back first goes up to every chat, and only then closes the drawer.
                // Set here, after the sheet's own, so that it is asked first.
                val drawerProjectId by coordinator.drawer.selectedProjectId.collectAsStateWithLifecycle()
                val projects by coordinator.drawer.projects.collectAsStateWithLifecycle()
                BackHandler(enabled = isDrawerOpen && projects.any { it.id == drawerProjectId }) { coordinator.drawer.allChatsAction() }
                DrawerContent(coordinator.drawer, chat.conversation.id, coordinator.settingsStore, coordinator.modelStore, isOnScreen = isDrawerOpen)
            }
        },
    ) { screens(sideAndBottomInsets) }
}

/** On a narrow window the canvas is a page of the full height, which rises over the chat. */
@Composable
private fun CanvasPage(coordinator: AppCoordinator, isCanvasOpen: Boolean, back: BackGestures) {
    val insets = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
    AnimatedVisibility(isCanvasOpen, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
        // A web view made while the page slides in can be drawn over the whole window, so the page's web view
        // waits until the page has risen into place.
        var hasRisen by remember { mutableStateOf(false) }
        LaunchedEffect(transition.currentState) { if (transition.currentState == EnterExitState.Visible) hasRisen = true }
        // Touches stop here, so that nothing under the page is reached through it. A back gesture draws it
        // down a little, as it will go.
        val page = Modifier
            .fillMaxSize()
            .drawnDownByBack(back)
            .clipToBounds()
            .background(HearthTheme.colors.paper)
            .pointerInput(Unit) { }
            .then(insets)
        CanvasPane(coordinator, page, canMakePage = hasRisen, isFullScreen = true)
    }
}
