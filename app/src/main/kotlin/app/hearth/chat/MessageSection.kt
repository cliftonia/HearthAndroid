package app.hearth.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import app.hearth.R
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.ChatModel
import app.hearth.domain.MemoryOutcome
import app.hearth.domain.Message
import app.hearth.domain.MessageRole
import app.hearth.domain.ResearchStepKind
import app.hearth.domain.VersionPlace
import app.hearth.integrations.PictureLibrary

/** What is happening to the reply still being written, and what may be done with a finished one. */
data class MessageViewConfiguration(
    val message: Message,
    val isStreaming: Boolean = false,
    val searchingFor: String? = null,
    /** What the picture server is doing while this reply is on its way. */
    val pictureWork: PictureWorkKind? = null,
    /** How many jobs the picture server has before this one, while the picture waits its turn. */
    val pictureJobsAhead: Int? = null,
    /** What research is doing while this reply, a report, is on its way. */
    val researchStep: ResearchStepKind? = null,
    val hasSearchFailed: Boolean = false,
    val memoryNotice: MemoryNotice? = null,
    val canRetry: Boolean = false,
    /** Whether this reply is being read aloud. */
    val isSpeaking: Boolean = false,
    /** Whether there is a speech server to read replies with. */
    val canSpeak: Boolean = false,
    /** Whether a sent message may be put back in the composer. */
    val canEdit: Boolean = false,
    /** Where the message stands among the versions of the chat that editing left at this point; `null` when it is the only one. */
    val threadVersion: VersionPlace? = null,
    /** Whether another of those versions may be shown at this moment. */
    val canSwitchThreadVersion: Boolean = true,
    /** What asking another model for this reply needs; `null` when it cannot be asked for, and the menu is left out. */
    val anotherModel: AnotherModelViewConfiguration? = null,
    /** Whether two versions of the reply can be set beside each other. */
    val canCompare: Boolean = false,
)

/**
 * What the reader may do with a message. [onVersion] shows the version of a reply at the given place, and
 * [onCanvas] opens the piece of work at the given place among the reply's pieces in the canvas. [onThreadVersion]
 * shows the version of the chat the given number of places on, [onAskModel] asks another model for the reply,
 * [onCompare] sets two of its versions beside each other, and [onBookmark] bookmarks the message or takes its
 * bookmark away.
 */
class MessageActions(
    val onRetry: () -> Unit,
    val onSpeak: () -> Unit,
    val onEdit: () -> Unit,
    val onVersion: (Int) -> Unit,
    val onCanvas: (Int) -> Unit,
    val onThreadVersion: (Int) -> Unit = {},
    val onAskModel: (ChatModel) -> Unit = {},
    val onCompare: () -> Unit = {},
    val onBookmark: () -> Unit = {},
)

/**
 * One message of the conversation. The user's is a bubble at the right; a reply runs the full width, with its
 * thinking, sources and notices above and below the text. A reply that is a picture shows the picture, with a note
 * on how it was made in place of the text.
 */
@Composable
fun MessageSection(configuration: MessageViewConfiguration, actions: MessageActions, pictures: PictureLibrary, modifier: Modifier = Modifier) {
    val message = configuration.message
    // Each message is a group of its own to a screen reader, which hears first who it is from.
    val speaker = stringResource(if (message.role == MessageRole.USER) R.string.message_from_user else R.string.message_from_hearth)
    val group = modifier.semantics {
        isTraversalGroup = true
        contentDescription = speaker
    }
    if (message.role == MessageRole.USER) UserMessage(configuration, actions, group) else ReplyMessage(configuration, actions, pictures, group)
}

/** A reply: its thinking and what it is doing, then what it says or shows, then its sources, notes and actions. */
@Composable
private fun ReplyMessage(configuration: MessageViewConfiguration, actions: MessageActions, pictures: PictureLibrary, modifier: Modifier) {
    val message = configuration.message
    // Listed under the reply and again behind the button beside its actions, so they are numbered once.
    val sources = remember(message.sources) { SourceViewConfiguration.list(message.sources) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(HearthTheme.spacing.l)) {
        if (message.thinking.isNotEmpty()) ThinkingDisclosure(message, isThinking = configuration.isStreaming && message.text.isEmpty())
        configuration.searchingFor?.let { Activity(stringResource(R.string.message_searching, it)) }
        // Once the reply is written, a line stays to say the web was searched for it.
        if (sources.isNotEmpty() && !message.isResearch && !configuration.isStreaming) ReplySearchedLine(sources)
        ReplyContent(configuration, pictures, actions.onCanvas)
        ReplyNotes(configuration, sources)
        // While the reply streams its actions are laid out unseen, untouchable and unheard, so that the text
        // does not move when they appear.
        if (message.text.isNotEmpty()) {
            ReplyFooter(
                configuration,
                actions,
                sources,
                if (configuration.isStreaming) Modifier.alpha(0f).clearAndSetSemantics { }.blockingTouches() else Modifier,
            )
        }
    }
}

/** What the reply says or shows: its picture, its text, or while neither has come, a line saying what is being done. */
@Composable
private fun ReplyContent(configuration: MessageViewConfiguration, pictures: PictureLibrary, onCanvas: (Int) -> Unit) {
    val message = configuration.message
    val picture = message.images.firstOrNull()
    val pictureWork = configuration.pictureWork
    val researchStep = configuration.researchStep
    if (picture != null) {
        PictureSection(picture, pictures)
        // Under a picture the text is only a note on how it was made.
        if (message.text.isNotEmpty()) Text(message.text, color = HearthTheme.colors.mute, style = HearthTheme.type.footnote)
    } else if (message.text.isNotEmpty()) {
        ReplyBodySection(message.text, configuration.isStreaming, onCanvas)
    } else if (configuration.isStreaming && pictureWork != null) {
        Activity(pictureStatus(pictureWork, configuration.pictureJobsAhead))
    } else if (configuration.isStreaming && researchStep != null) {
        // The steps of research show until the report itself begins to arrive.
        Activity(researchStatus(researchStep))
    } else if (configuration.isStreaming && configuration.searchingFor == null && message.thinking.isEmpty()) {
        Activity(stringResource(R.string.message_writing))
    }
}

/** What stands under the reply: the pages it drew on, and a quiet note of a search that failed or a memory that changed. */
@Composable
private fun ReplyNotes(configuration: MessageViewConfiguration, sources: List<SourceViewConfiguration>) {
    // A report lists its sources in full once it is finished, when their numbers are settled; an ordinary reply
    // that searched the web lists its first few pages, and the button beside its actions opens them all.
    if (sources.isNotEmpty() && !configuration.isStreaming) {
        if (configuration.message.isResearch) ResearchSourcesSection(sources) else ReplySourcesSection(sources)
    }
    // The passages of the project's files it cited, once it is finished and they are known.
    val files = configuration.message.documentSources
    if (files.isNotEmpty() && !configuration.isStreaming) ReplyFilesSection(files)
    if (configuration.hasSearchFailed) Notice(stringResource(R.string.notice_search_failed))
    configuration.memoryNotice?.let { notice -> memoryNoticeText(notice)?.let { Notice(it, isAnnounced = notice !is MemoryNotice.Changed) } }
}

/** What the picture server is doing, in the user's language: other work first while [jobsAhead] is known, then this picture. */
@Composable
private fun pictureStatus(work: PictureWorkKind, jobsAhead: Int?): String =
    if (jobsAhead != null) {
        pluralStringResource(R.plurals.picture_waiting, jobsAhead, jobsAhead)
    } else {
        stringResource(
            when (work) {
                PictureWorkKind.CREATE -> R.string.picture_creating
                PictureWorkKind.CHANGE -> R.string.picture_changing
                PictureWorkKind.ENLARGE -> R.string.picture_enlarging
            },
        )
    }

/** The line shown in place of a report while it is on its way: which step research has reached. */
@Composable
private fun researchStatus(step: ResearchStepKind): String = when (step) {
    ResearchStepKind.Planning -> stringResource(R.string.research_planning)
    is ResearchStepKind.Searching -> stringResource(R.string.research_searching, step.number, step.total)
    is ResearchStepKind.Reading -> stringResource(R.string.research_reading, step.number, step.total)
    is ResearchStepKind.TakingNotes -> stringResource(R.string.research_taking_notes, step.number, step.total)
    ResearchStepKind.Checking -> stringResource(R.string.research_checking)
    ResearchStepKind.Writing -> stringResource(R.string.research_writing)
}

/** What to say about a change to memory. A refusal is the model's business and is not shown. */
@Composable
private fun memoryNoticeText(notice: MemoryNotice): String? = when (notice) {
    is MemoryNotice.Changed -> when (val outcome = notice.outcome) {
        is MemoryOutcome.Saved -> stringResource(R.string.memory_notice_saved, outcome.memory.text)
        is MemoryOutcome.Updated -> stringResource(R.string.memory_notice_updated, outcome.memory.text)
        is MemoryOutcome.Deleted -> stringResource(R.string.memory_notice_forgotten, outcome.memory.text)
        is MemoryOutcome.Refused -> null
    }
    MemoryNotice.Learning -> stringResource(R.string.memory_learning)
    is MemoryNotice.Learned -> pluralStringResource(R.plurals.memory_learned, notice.count, notice.count)
    MemoryNotice.NothingLearned -> stringResource(R.string.memory_nothing_learned)
}

/** The model's reasoning, folded away under a line saying how long it took. */
@Composable
private fun ThinkingDisclosure(message: Message, isThinking: Boolean) {
    var isOpen by rememberSaveable(message.id.raw) { mutableStateOf(false) }
    val seconds = message.thinkingSeconds
    val title = when {
        isThinking -> stringResource(R.string.message_thinking)
        seconds == null || seconds < 1 -> stringResource(R.string.message_thought_briefly)
        else -> pluralStringResource(R.plurals.message_thought, seconds, seconds)
    }
    val toggleLabel = stringResource(if (isOpen) R.string.message_hide_thinking else R.string.message_show_thinking)
    Column(verticalArrangement = Arrangement.spacedBy(HearthTheme.spacing.m)) {
        Row(
            Modifier
                .clip(HearthTheme.shapes.control)
                .clickable(onClickLabel = toggleLabel, role = Role.Button) { isOpen = !isOpen }
                .padding(vertical = HearthTheme.spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.xs),
        ) {
            Text(title, color = HearthTheme.colors.mute, style = HearthTheme.type.callout)
            Icon(
                if (isOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                null,
                tint = HearthTheme.colors.mute,
                modifier = Modifier.size(HearthTheme.sizes.iconS),
            )
        }
        AnimatedVisibility(isOpen) {
            Text(
                message.thinking.trim(),
                color = HearthTheme.colors.mute,
                style = HearthTheme.type.calloutSnug,
                modifier = Modifier
                    .border(HearthTheme.strokes.hairline, HearthTheme.colors.line, HearthTheme.shapes.tile)
                    .padding(HearthTheme.spacing.xl),
            )
        }
    }
}

/** A line saying what the reply is doing while there is nothing of it to read yet. */
@Composable
private fun Activity(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.l)) {
        CircularProgressIndicator(
            Modifier.size(HearthTheme.sizes.progress).clearAndSetSemantics { },
            color = HearthTheme.colors.pine,
            strokeWidth = HearthTheme.strokes.progress,
        )
        Text(
            text,
            color = HearthTheme.colors.mute,
            style = HearthTheme.type.callout,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            // Each step is announced as it changes, without interrupting.
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/**
 * A quiet note under a reply: a search that failed, a memory that changed. One that is [isAnnounced] is read out as
 * it appears, as what came of learning from the chat is, since the user asked for it from a menu elsewhere.
 */
@Composable
private fun Notice(text: String, isAnnounced: Boolean = false) {
    Text(
        text,
        color = HearthTheme.colors.mute,
        style = HearthTheme.type.footnoteSnug,
        modifier = Modifier
            .background(HearthTheme.colors.pineSoft, HearthTheme.shapes.inset)
            .padding(horizontal = HearthTheme.spacing.xl, vertical = HearthTheme.spacing.m)
            .then(if (isAnnounced) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
    )
}

/** Lets no touch through to what is under it. */
private fun Modifier.blockingTouches(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}
