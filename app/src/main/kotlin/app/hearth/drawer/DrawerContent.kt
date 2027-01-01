package app.hearth.drawer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HearthCircleButton
import app.hearth.designsystem.HearthMark
import app.hearth.designsystem.HearthTheme
import app.hearth.shared.withoutHeld
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.ModelStore
import app.hearth.domain.Project
import app.hearth.domain.ProjectId
import app.hearth.domain.SettingsStore
import app.hearth.shared.ErrorDialog
import app.hearth.shared.RenameDialog
import java.time.LocalDate

/**
 * The chat list: the brand beside the search button, the projects, the tags, the chats grouped by day, and Settings and New
 * chat floating at the foot. The search field shows once its button opens it, and while it holds words.
 *
 * The projects, and the heading of a project whose chats are being looked at, are drawn in `DrawerProjects.kt`.
 */
@Composable
fun DrawerContent(
    presenter: DrawerPresenter,
    /** The conversation open in the chat, which is marked in the list. */
    selectedId: ConversationId,
    settingsStore: SettingsStore,
    modelStore: ModelStore,
    modifier: Modifier = Modifier,
    /** Whether the list can be seen. A drawer is drawn while it is closed too, and nothing is searched for then. */
    isOnScreen: Boolean = true,
) {
    val query by presenter.query.collectAsStateWithLifecycle()
    val error by presenter.error.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf<Conversation?>(null) }
    // The search field shows once its button has opened it, and while it holds words.
    val isSearchOpen by presenter.isSearchOpen.collectAsStateWithLifecycle()
    val isSearchShowing = isSearchOpen || query.isNotEmpty()
    Column(modifier.fillMaxHeight().padding(horizontal = HearthTheme.spacing.xl)) {
        BrandRow(isSearchShowing, presenter::toggleSearchAction)
        if (isSearchShowing) SearchField(query, isSearchOpen, presenter::queryAction)
        Box(Modifier.weight(1f)) {
            DrawerList(presenter, selectedId, query, isOnScreen) { renaming = it }
            DrawerFloatingControls(settingsStore, modelStore, presenter, Modifier.align(Alignment.BottomCenter))
        }
    }
    renaming?.let { conversation ->
        RenameDialog(conversation.title, onDismiss = { renaming = null }) { title ->
            presenter.renameAction(conversation.id, title)
            renaming = null
        }
    }
    error?.let { ErrorDialog(it, presenter::dismissErrorAction) }
}

/**
 * The list itself: the projects, or the heading of the one being looked at, the tags (`DrawerTagRows.kt`), and then
 * the chats in their groups, or in their place the chats a search found.
 */
@Composable
private fun DrawerList(presenter: DrawerPresenter, selectedId: ConversationId, query: String, isOnScreen: Boolean, onRename: (Conversation) -> Unit) {
    val spacing = HearthTheme.spacing
    val saved by presenter.conversations.collectAsStateWithLifecycle()
    val heldDelete by presenter.heldDelete.collectAsStateWithLifecycle()
    // A chat being deleted is gone from the list while it can still be undone.
    val conversations = remember(saved, heldDelete) { saved.withoutHeld(heldDelete) }
    val projects by presenter.projects.collectAsStateWithLifecycle()
    val selectedProjectId by presenter.selectedProjectId.collectAsStateWithLifecycle()
    // A project deleted while its chats were being looked at leaves the list showing every chat.
    val selectedProject = projects.firstOrNull { it.id == selectedProjectId }
    val tags = rememberDrawerTags(presenter, conversations, query, isProjectSelected = selectedProject != null)
    val sections = rememberSections(tags.conversations, projects, selectedProject?.id)
    val listedProjects = remember(projects, query) { DrawerSections.projects(projects, query) }
    val folds by presenter.folds.collectAsStateWithLifecycle()
    // The chats are searched again whenever anything the search depends on changes: the words, the chats, the
    // project or the tag looked at, or the list coming into sight.
    val searchKey = remember(conversations, projects, selectedProjectId, tags.selected, query, isOnScreen) { presenter.searchKey() }
    LaunchedEffect(searchKey) { presenter.searchAction() }
    val found by presenter.searchResults.collectAsStateWithLifecycle()
    val related by presenter.relatedResults.collectAsStateWithLifecycle()
    val isRelatedPending by presenter.isRelatedPending.collectAsStateWithLifecycle()
    // Nothing is folded while what a search found is listed, so a match is never folded out of sight; until the
    // first search answers, the list and its folded sections stay as they were.
    val isSearching = found != null
    val isFolded = { kind: DrawerFoldKind? -> kind != null && !isSearching && kind in folds }
    // The bottom padding leaves room for the last chat to be scrolled clear of the floating controls.
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = spacing.floatingClearance)) {
        // The room above the list is its first item, always there, so that the list holds to its top when the
        // projects are read after the chats: a list keeps its place by its first item in view, and would
        // otherwise keep the first chat there and leave the projects above it, out of sight.
        item(key = "top") { Spacer(Modifier.height(spacing.xs)) }
        if (selectedProject != null) {
            projectHeaderItems(selectedProject, presenter)
        } else {
            projectListItems(listedProjects, presenter, isFolded(DrawerFoldKind.PROJECTS), isSearching)
        }
        tagItems(tags, presenter, isFolded(DrawerFoldKind.TAGS), isSearching)
        val results = found
        if (results != null) {
            val listing = DrawerSearchListing(results, related, isRelatedPending)
            searchResultItems(listing, selectedId, hasProjectMark = selectedProject == null, presenter, onRename)
        } else {
            sectionItems(sections, isFolded, presenter, if (selectedProject != null) R.string.project_no_chats else R.string.drawer_empty) { row ->
                ConversationRow(row, row.conversation.id == selectedId, hasProjectMark = selectedProject == null, presenter) {
                    onRename(row.conversation)
                }
            }
        }
    }
}

/**
 * The chats in their groups, each under its heading and drawn by [row], or the [emptyNote] that there are none: the
 * list as it always is.
 */
private fun LazyListScope.sectionItems(
    sections: List<DrawerSection>,
    isFolded: (DrawerFoldKind?) -> Boolean,
    presenter: DrawerPresenter,
    emptyNote: Int,
    row: @Composable (DrawerRow) -> Unit,
) {
    sections.forEach { section ->
        val isSectionFolded = isFolded(section.kind.foldKind)
        item(key = section.kind.name) { SectionHeading(section, isSectionFolded, presenter) }
        items(if (isSectionFolded) emptyList() else section.rows, key = { it.conversation.id.raw }) { row(it) }
    }
    // The note stands beneath the projects, which are always there.
    if (sections.isEmpty()) item { EmptyNote(stringResource(emptyNote)) }
}

/** The chats under their headings, grouped here and now, which reads no message and is quick. */
@Composable
private fun rememberSections(conversations: List<Conversation>, projects: List<Project>, projectId: ProjectId?): List<DrawerSection> {
    // Keyed by the day as well, so that Today and Yesterday are right again after midnight.
    val today = LocalDate.now().toEpochDay()
    return remember(conversations, projects, projectId, today) {
        DrawerSections.build(conversations, System.currentTimeMillis(), projectId = projectId, projects = projects)
    }
}

/** Says that there are no chats to list: none at all, none in the project being looked at, or none that a search found. */
@Composable
internal fun EmptyNote(words: String) {
    Text(
        words,
        color = HearthTheme.colors.mute,
        style = HearthTheme.type.callout,
        modifier = Modifier.padding(HearthTheme.spacing.l),
    )
}

/** A heading of the list: over the projects, and over each group of chats. */
@Composable
internal fun DrawerHeading(title: String) {
    val spacing = HearthTheme.spacing
    Text(
        title,
        color = HearthTheme.colors.mute,
        style = HearthTheme.type.footnote,
        modifier = Modifier.padding(start = spacing.l, top = spacing.xxl, bottom = spacing.xs).semantics { heading() },
    )
}

/** The words for a heading of the list. */
private val DrawerSectionKind.title: Int
    get() = when (this) {
        DrawerSectionKind.PINNED -> R.string.drawer_pinned
        DrawerSectionKind.SCHEDULED_TASKS -> R.string.drawer_scheduled_tasks
        DrawerSectionKind.TODAY -> R.string.drawer_today
        DrawerSectionKind.YESTERDAY -> R.string.drawer_yesterday
        DrawerSectionKind.PREVIOUS_WEEK -> R.string.drawer_previous_week
        DrawerSectionKind.EARLIER -> R.string.drawer_earlier
    }

/** The brand, and the button that opens the search field, or closes it and forgets what was searched for. */
@Composable
private fun BrandRow(isSearchShowing: Boolean, onToggleSearch: () -> Unit) {
    val spacing = HearthTheme.spacing
    Row(Modifier.fillMaxWidth().padding(start = spacing.s, top = spacing.m), verticalAlignment = Alignment.CenterVertically) {
        HearthMark(HearthTheme.sizes.markS)
        Text(
            stringResource(R.string.brand),
            style = HearthTheme.type.brand,
            color = HearthTheme.colors.ink,
            modifier = Modifier.weight(1f).padding(start = spacing.l),
        )
        // In a circle of its own, like the buttons at the top of a chat.
        HearthCircleButton(
            if (isSearchShowing) Icons.Outlined.Close else Icons.Outlined.Search,
            stringResource(if (isSearchShowing) R.string.drawer_search_close else R.string.drawer_search),
            onClick = onToggleSearch,
        )
    }
}

/** The field the chats are searched from. Opened by its button, it takes the keyboard at once. */
@Composable
private fun SearchField(query: String, isOpen: Boolean, onQuery: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text(stringResource(R.string.drawer_search)) },
        leadingIcon = { Icon(Icons.Outlined.Search, null, modifier = Modifier.size(HearthTheme.sizes.iconM)) },
        singleLine = true,
        shape = HearthTheme.shapes.field,
        modifier = Modifier.fillMaxWidth().padding(vertical = HearthTheme.spacing.m).focusRequester(focus),
    )
    LaunchedEffect(isOpen) { if (isOpen) focus.requestFocus() }
}

/** What stands over a group of chats: its name alone, or a heading that folds the group away, where it can be folded. */
@Composable
private fun SectionHeading(section: DrawerSection, isFolded: Boolean, presenter: DrawerPresenter) {
    val fold = section.kind.foldKind
    if (fold == null) {
        DrawerHeading(stringResource(section.kind.title))
        return
    }
    val manage = stringResource(R.string.drawer_manage_tasks)
    DrawerFoldingHeading(
        stringResource(section.kind.title),
        count = section.rows.size,
        isFolded = isFolded,
        // The groups are not listed while what a search found is.
        isSearching = false,
        onToggle = { presenter.toggleFoldAction(fold) },
        action = if (fold == DrawerFoldKind.SCHEDULED_TASKS) manage to presenter::manageTasksAction else null,
    )
}
