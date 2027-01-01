package app.hearth.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import app.hearth.R
import app.hearth.domain.ConversationExporter
import app.hearth.domain.DocumentSourceWording

/** Writes a chat out as Markdown for the share sheet, in the app's words for who said what and for a chat with no title. */
@Composable
fun rememberConversationExporter(): ConversationExporter {
    val user = stringResource(R.string.export_user)
    val brand = stringResource(R.string.brand)
    val untitled = stringResource(R.string.untitled)
    // The words for a reply's cited passages of files, each pattern filled with its number as it is written.
    val heading = stringResource(R.string.file_sources_heading_plain)
    val page = stringResource(R.string.file_source_page)
    val passage = stringResource(R.string.file_source_passage)
    return remember(user, brand, untitled, heading, page, passage) {
        val files = DocumentSourceWording(heading) { source -> source.page?.let { page.format(it) } ?: passage.format(source.ordinal) }
        ConversationExporter(user, brand, untitled, files)
    }
}
