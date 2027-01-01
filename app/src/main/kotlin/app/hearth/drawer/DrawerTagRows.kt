package app.hearth.drawer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalOffer as LocalOfferFilled
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HearthIconButton
import app.hearth.designsystem.HearthTheme
import app.hearth.designsystem.isLargeFont
import app.hearth.domain.Conversation
import app.hearth.domain.TagCount

// The tags above the chats: every tag in use under a heading that folds, and the row that says which tag's chats
// are listed.

/** What the list shows of tags: those listed, the one whose chats alone are listed, and those chats. */
internal class DrawerTagListing(
    val listed: List<TagCount>,
    /** The tag being looked at, as it is shown; `null` when every chat is listed. */
    val selected: String?,
    /** The chats the groups are made from: every chat, or those that carry [selected]. */
    val conversations: List<Conversation>,
)

/**
 * The tags to list and the chats they leave, worked out again when the chats, the words typed, the project or the
 * tag looked at change. A tag that no chat carries any longer lets go of the list, and the presenter is told.
 */
@Composable
internal fun rememberDrawerTags(presenter: DrawerPresenter, conversations: List<Conversation>, query: String, isProjectSelected: Boolean): DrawerTagListing {
    val chosen by presenter.selectedTag.collectAsStateWithLifecycle()
    val listing = remember(conversations, query, isProjectSelected, chosen) {
        val selected = presenter.resolvedTag()
        DrawerTagListing(presenter.listedTags(), selected, DrawerTags.chats(conversations, selected))
    }
    LaunchedEffect(listing.selected) { presenter.tagsChangedAction() }
    return listing
}

/**
 * The tags under their own heading, which folds as the projects' does and is left out while no chat carries a tag,
 * and beneath them, while one tag's chats are listed, the row that says so and lets the tag go. While searching, only
 * the tags whose names match are listed.
 */
internal fun LazyListScope.tagItems(listing: DrawerTagListing, presenter: DrawerPresenter, isFolded: Boolean, isSearching: Boolean) {
    if (listing.listed.isNotEmpty()) {
        item(key = "tags") {
            DrawerFoldingHeading(
                stringResource(R.string.tags_title),
                count = listing.listed.size,
                isFolded = isFolded,
                isSearching = isSearching,
                onToggle = { presenter.toggleFoldAction(DrawerFoldKind.TAGS) },
            )
        }
    }
    items(if (isFolded) emptyList() else listing.listed, key = { "tag:" + it.key }) { tag ->
        TagRow(tag, isSelected = tag.name == listing.selected) { presenter.selectTagAction(tag.name) }
    }
    // It heads the chats, so it shows whether or not the tags above it are folded away.
    listing.selected?.let { selected ->
        item(key = "tag filter") { TagFilterRow(selected, presenter::clearTagAction) }
    }
}

/**
 * One tag and how many chats carry it. A tap lists those chats alone; a tap on the tag whose chats are listed lists
 * every chat again.
 */
@Composable
private fun TagRow(tag: TagCount, isSelected: Boolean, onClick: () -> Unit) {
    val colors = HearthTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(HearthTheme.shapes.tile)
            .background(if (isSelected) colors.pineSoft else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            // The tag whose chats are listed is heard as the one chosen.
            .semantics { selected = isSelected }
            .heightIn(min = HearthTheme.sizes.touchTarget)
            .padding(horizontal = HearthTheme.spacing.l),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.m),
    ) {
        Icon(Icons.Outlined.LocalOffer, null, tint = colors.mute, modifier = Modifier.size(HearthTheme.sizes.iconS))
        // Large text is given a second line before the name is cut short.
        Text(
            tag.name,
            color = colors.ink,
            style = HearthTheme.type.listRow,
            maxLines = if (isLargeFont()) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        val chats = pluralStringResource(R.plurals.tags_chat_count, tag.count, tag.count)
        Text(tag.count.toString(), color = colors.mute, style = HearthTheme.type.footnote, modifier = Modifier.semantics { contentDescription = chats })
    }
}

/** The tag whose chats alone are listed, beside the button that lists every chat again. */
@Composable
private fun TagFilterRow(tag: String, onClear: () -> Unit) {
    val colors = HearthTheme.colors
    val spacing = HearthTheme.spacing
    Row(
        Modifier.fillMaxWidth().padding(start = spacing.l, top = spacing.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.m),
    ) {
        Icon(Icons.Filled.LocalOfferFilled, null, tint = colors.pine, modifier = Modifier.size(HearthTheme.sizes.iconS))
        Text(
            stringResource(R.string.tags_filter, tag),
            color = colors.ink,
            style = HearthTheme.type.title,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        HearthIconButton(Icons.Outlined.Close, stringResource(R.string.tags_clear_filter), onClick = onClear)
    }
}
