package app.hearth.drawer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import app.hearth.R
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.Conversation
import app.hearth.domain.ConversationId
import app.hearth.domain.MessageRole

// What a search found: the chats under one heading, each with the line of the message found beneath its title, and
// under a second heading the chats found by what they mean.

/**
 * The chats a search found, best first, under one heading in place of the dated groups, and beneath them, under a
 * heading of their own, those found by what they mean; or a note that none was. Nothing of the second group shows
 * while there are none in it, and the note is held back while they are awaited.
 */
internal fun LazyListScope.searchResultItems(
    listing: DrawerSearchListing,
    selectedId: ConversationId,
    hasProjectMark: Boolean,
    presenter: DrawerPresenter,
    onRename: (Conversation) -> Unit,
) {
    if (listing.isEmpty) {
        item(key = "no results") { EmptyNote(stringResource(R.string.search_no_results)) }
        return
    }
    if (listing.found.isNotEmpty()) item(key = "results") { DrawerHeading(stringResource(R.string.search_results)) }
    items(listing.found, key = { it.row.conversation.id.raw }) { result ->
        val conversation = result.row.conversation
        ConversationRow(result.row, conversation.id == selectedId, hasProjectMark, presenter, result.match, result.tag) { onRename(conversation) }
    }
    if (listing.related.isNotEmpty()) item(key = "related") { DrawerHeading(stringResource(R.string.search_related)) }
    // Keyed apart from the chats the words found: for a moment a chat may be in both, between one search and the next.
    items(listing.related, key = { "related " + it.row.conversation.id.raw }) { result ->
        val conversation = result.row.conversation
        ConversationRow(result.row, conversation.id == selectedId, hasProjectMark, presenter, result.match) { onRename(conversation) }
    }
}

/**
 * A found chat's title, and beneath it who wrote the message found and the part of it around the words searched
 * for, which stand out. The two are read out as one: the title as it is spoken ([spokenTitle]), then who said what.
 */
@Composable
internal fun SearchResultLines(title: String, spokenTitle: String, match: DrawerSearchMatch, lineLimit: Int, modifier: Modifier = Modifier) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    val speaker = stringResource(if (match.role == MessageRole.USER) R.string.search_speaker_you else R.string.brand)
    val label = stringResource(R.string.search_result_label, spokenTitle, speaker, match.snippet)
    Column(modifier.padding(vertical = spacing.s).clearAndSetSemantics { contentDescription = label }) {
        Text(title, color = colors.ink, style = HearthTheme.type.listRow, maxLines = lineLimit, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
            Text(speaker, color = colors.mute, style = HearthTheme.type.captionStrong, maxLines = 1)
            val strong = HearthTheme.type.captionStrong.toSpanStyle().copy(color = colors.ink)
            val line = remember(match, strong) { emphasised(match, strong) }
            Text(line, color = colors.mute, style = HearthTheme.type.caption, maxLines = lineLimit, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * The title of a chat found by one of its tags and in no message, and beneath it that tag, where the line of a
 * message would be. The two are read out as one: the title, then the tag.
 */
@Composable
internal fun TagResultLines(title: String, tag: String, lineLimit: Int, modifier: Modifier = Modifier) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    val mark = stringResource(R.string.tags_mark)
    val label = stringResource(R.string.search_result_label, title, mark, tag)
    Column(modifier.padding(vertical = spacing.s).clearAndSetSemantics { contentDescription = label }) {
        Text(title, color = colors.ink, style = HearthTheme.type.listRow, maxLines = lineLimit, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(spacing.xs)) {
            Text(mark, color = colors.mute, style = HearthTheme.type.captionStrong, maxLines = 1)
            Text(tag, color = colors.mute, style = HearthTheme.type.caption, maxLines = lineLimit, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * The line of a message with the words searched for darker and heavier than the rest. A place that is not in the
 * line is passed over.
 */
private fun emphasised(match: DrawerSearchMatch, strong: SpanStyle): AnnotatedString = buildAnnotatedString {
    append(match.snippet)
    for (range in match.emphasis) {
        if (!range.isEmpty() && range.first >= 0 && range.last < match.snippet.length) addStyle(strong, range.first, range.last + 1)
    }
}
