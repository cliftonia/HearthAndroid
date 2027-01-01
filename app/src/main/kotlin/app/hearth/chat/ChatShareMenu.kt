package app.hearth.chat

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.ChatFileKind
import app.hearth.domain.Conversation
import app.hearth.domain.SharedChatFile
import app.hearth.shared.rememberConversationExporter
import app.hearth.shared.share
import app.hearth.shared.shareFile

/**
 * What Share offers for the open chat: its text, as Markdown, or a file of it, as a PDF or a web page.
 *
 * Its text is shared at once. A file is made first, and the share sheet opens when it is ready ([ChatFileShare]);
 * while one is being made neither kind of file can be asked for again.
 */
@Composable
internal fun ChatShareMenu(conversation: Conversation, isOpen: Boolean, presenter: ChatPresenter, onDismiss: () -> Unit) {
    val colors = HearthTheme.colors
    val context = LocalContext.current
    val viewModel by presenter.viewModel.collectAsStateWithLifecycle()
    val exporter = rememberConversationExporter()
    val canShareFile = viewModel.canShareChatFile
    val choices: List<Triple<Int, Boolean, () -> Unit>> = listOf(
        Triple(R.string.export_text, true) { share(context, exporter.markdown(conversation)) },
        Triple(R.string.export_pdf, canShareFile) { presenter.shareChatFileAction(ChatFileKind.PDF) },
        Triple(R.string.export_web_page, canShareFile) { presenter.shareChatFileAction(ChatFileKind.WEB_PAGE) },
    )
    DropdownMenu(expanded = isOpen, onDismissRequest = onDismiss) {
        choices.forEach { (label, isEnabled, action) ->
            DropdownMenuItem(
                text = { Text(stringResource(label)) },
                enabled = isEnabled,
                colors = MenuDefaults.itemColors(textColor = colors.ink, disabledTextColor = colors.mute),
                onClick = {
                    onDismiss()
                    action()
                },
            )
        }
    }
}

/**
 * Opens the share sheet for a file of the chat once it has been made, and tells the presenter that it has, or that
 * it could not be opened. It draws nothing.
 */
@Composable
internal fun ChatFileShare(file: SharedChatFile?, presenter: ChatPresenter) {
    val context = LocalContext.current
    LaunchedEffect(file) {
        if (file != null) presenter.chatFileSharedAction(file, hasOpened = shareFile(context, file.address, file.kind.mimeType))
    }
}
