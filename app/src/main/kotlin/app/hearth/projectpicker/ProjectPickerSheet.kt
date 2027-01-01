package app.hearth.projectpicker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HearthChoiceCard
import app.hearth.designsystem.HearthChoiceRow
import app.hearth.designsystem.HearthSheetHeader
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.Project
import app.hearth.domain.ProjectId
import app.hearth.shared.ErrorDialog

/**
 * The sheet that files a chat: the projects to choose from, then a new project and, for a chat already in one,
 * the way out of it.
 */
@Composable
fun ProjectPickerSheet(presenter: ProjectPickerPresenter) {
    val viewModel by presenter.viewModel.collectAsStateWithLifecycle()
    val projects by presenter.projects.collectAsStateWithLifecycle()
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    val sheetState = rememberModalBottomSheetState()
    ModalBottomSheet(
        onDismissRequest = presenter::closeAction,
        sheetState = sheetState,
        containerColor = colors.paper,
        // No tint from elevation: the sheet is the same paper as the screen it rises over.
        tonalElevation = 0.dp,
    ) {
        HearthSheetHeader(stringResource(if (viewModel.isMoving) R.string.project_move else R.string.project_add))
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = spacing.xxxl, end = spacing.xxxl, bottom = spacing.xxxl),
            verticalArrangement = Arrangement.spacedBy(spacing.xxxl),
        ) {
            if (projects.isEmpty()) {
                Text(
                    stringResource(R.string.project_none),
                    color = colors.mute,
                    style = HearthTheme.type.subhead,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = spacing.m),
                )
            } else {
                SavedProjectsCard(projects, viewModel.currentProjectId, presenter::chooseAction)
            }
            OtherChoicesCard(viewModel.isMoving, presenter)
        }
    }
    viewModel.error?.let { ErrorDialog(it, presenter::dismissErrorAction) }
}

/** The saved projects in one card, the chat's present one ticked. */
@Composable
private fun SavedProjectsCard(projects: List<Project>, currentId: ProjectId?, onChoose: (ProjectId?) -> Unit) {
    HearthChoiceCard {
        projects.forEachIndexed { index, project ->
            HearthChoiceRow(
                project.name,
                isSelected = project.id == currentId,
                isLast = index == projects.lastIndex,
                icon = Icons.Outlined.Folder,
                verticalPadding = HearthTheme.spacing.xxl,
            ) { onChoose(project.id) }
        }
    }
}

/** A new project for the chat to go in and, when the chat is in one already, the way out of it. */
@Composable
private fun OtherChoicesCard(isMoving: Boolean, presenter: ProjectPickerPresenter) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    HearthChoiceCard {
        HearthChoiceRow(
            stringResource(R.string.project_new_ellipsis),
            isSelected = null,
            isLast = !isMoving,
            icon = Icons.Outlined.CreateNewFolder,
            tint = colors.pine,
            verticalPadding = spacing.xxl,
            onClick = presenter::newProjectAction,
        )
        if (isMoving) {
            HearthChoiceRow(
                stringResource(R.string.project_remove),
                isSelected = null,
                isLast = true,
                icon = Icons.Outlined.FolderOff,
                tint = colors.danger,
                verticalPadding = spacing.xxl,
            ) { presenter.chooseAction(null) }
        }
    }
}
