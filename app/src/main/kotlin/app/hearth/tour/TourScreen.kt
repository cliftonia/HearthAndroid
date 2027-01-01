package app.hearth.tour

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hearth.R
import app.hearth.designsystem.HearthTheme

/** The widest a page's words grow. */
private val ReadingWidth = 480.dp

/** The side of the round patch a page's symbol stands on. */
private val SymbolSide = 72.dp

/** The dot before each point, and each dot of the page indicator. */
private val DotSide = 7.dp

/**
 * The welcome tour: a few pages on what the app can do, swiped or stepped through with Continue, with Skip always at
 * hand and Get started on the last page.
 *
 * It fills the window, over the chat or over the settings; on a wide window the words keep to a comfortable width.
 * Each page scrolls, so that nothing is lost at a large text size. The back button leaves it as Skip does.
 */
@Composable
internal fun TourScreen(presenter: TourPresenter) {
    val viewModel by presenter.viewModel.collectAsStateWithLifecycle()
    val pager = rememberPagerState(initialPage = viewModel.pageIndex) { viewModel.pages.size }
    // The buttons turn the page, sliding at the pace the phone's own animations are set to; a swipe is reported back.
    LaunchedEffect(viewModel.pageIndex) { if (pager.targetPage != viewModel.pageIndex) pager.animateScrollToPage(viewModel.pageIndex) }
    LaunchedEffect(pager.settledPage) { presenter.pageShownAction(pager.settledPage) }
    Dialog(onDismissRequest = presenter::finishAction, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(HearthTheme.colors.paper).windowInsetsPadding(WindowInsets.safeDrawing)) {
            TopBar(viewModel.isFirstPage, presenter)
            HorizontalPager(pager, Modifier.weight(1f)) { index -> TourPage(viewModel.pages[index]) }
            Footer(viewModel, presenter)
        }
    }
}

/** Back at the leading edge, from the second page on, the tour's name in the middle, and Skip at the trailing edge. */
@Composable
private fun TopBar(isFirstPage: Boolean, presenter: TourPresenter) {
    val spacing = HearthTheme.spacing
    Row(Modifier.fillMaxWidth().padding(horizontal = spacing.xl, vertical = spacing.m), verticalAlignment = Alignment.CenterVertically) {
        // Back keeps its room on the first page, so that the title stays in the middle, but cannot be found or used.
        TextButton(
            onClick = presenter::backAction,
            enabled = !isFirstPage,
            modifier = Modifier.alpha(if (isFirstPage) 0f else 1f).then(if (isFirstPage) Modifier.clearAndSetSemantics { } else Modifier),
        ) { Text(stringResource(R.string.tour_back), color = HearthTheme.colors.pine, style = HearthTheme.type.subhead) }
        Text(
            stringResource(R.string.tour_title),
            color = HearthTheme.colors.ink,
            style = HearthTheme.type.title,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        TextButton(onClick = presenter::finishAction) {
            Text(stringResource(R.string.tour_skip), color = HearthTheme.colors.pine, style = HearthTheme.type.subhead)
        }
    }
}

/** The page indicator, and the button that goes on: Continue, or Get started on the last page. */
@Composable
private fun Footer(viewModel: TourViewModel, presenter: TourPresenter) {
    val spacing = HearthTheme.spacing
    val colors = HearthTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(start = spacing.screen, end = spacing.screen, top = spacing.xl, bottom = spacing.screen),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.xxxl),
    ) {
        PageIndicator(viewModel.pageIndex, viewModel.pages.size)
        Button(
            onClick = presenter::continueAction,
            colors = ButtonDefaults.buttonColors(containerColor = colors.pine, contentColor = colors.onPine),
            modifier = Modifier.widthIn(max = ReadingWidth).fillMaxWidth().heightIn(min = HearthTheme.sizes.touchTarget),
        ) {
            Text(stringResource(if (viewModel.isLastPage) R.string.tour_get_started else R.string.tour_continue), style = HearthTheme.type.title)
        }
    }
}

/**
 * A dot for each page, the one being read in the brand colour. A screen reader hears it as "Page 2 of 6", and is
 * told so again as the page turns.
 */
@Composable
private fun PageIndicator(index: Int, count: Int) {
    val colors = HearthTheme.colors
    val position = stringResource(R.string.tour_page_position, index + 1, count)
    Row(
        Modifier.clearAndSetSemantics {
            contentDescription = position
            liveRegion = LiveRegionMode.Polite
        },
        horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.m),
    ) {
        repeat(count) { place -> Box(Modifier.size(DotSide).background(if (place == index) colors.pine else colors.line, CircleShape)) }
    }
}

/** One page: its symbol on a patch of the brand's soft colour, its heading, and its points. */
@Composable
private fun TourPage(page: TourPageViewConfiguration) {
    val spacing = HearthTheme.spacing
    val colors = HearthTheme.colors
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = ReadingWidth).fillMaxWidth().padding(spacing.screen),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.xxxl),
        ) {
            Box(Modifier.size(SymbolSide).background(colors.pineSoft, CircleShape), contentAlignment = Alignment.Center) {
                Icon(page.kind.icon, contentDescription = null, tint = colors.pine)
            }
            Text(
                stringResource(page.heading),
                color = colors.ink,
                style = HearthTheme.type.display,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = spacing.m).semantics { heading() },
            )
            page.points.forEach { TourPoint(stringResource(it)) }
        }
    }
}

/** One point of a page, behind a small dot. */
@Composable
private fun TourPoint(text: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(HearthTheme.spacing.xl)) {
        // Set down to the middle of the first line.
        Box(Modifier.padding(top = DotSide + 1.dp).size(DotSide).background(HearthTheme.colors.pine, CircleShape))
        Text(text, color = HearthTheme.colors.ink, style = HearthTheme.type.lead, modifier = Modifier.weight(1f))
    }
}

/** The symbol drawn above a page's heading. */
private val TourPageKind.icon: ImageVector
    get() = when (this) {
        TourPageKind.SERVER -> Icons.Outlined.Dns
        TourPageKind.ASKING -> Icons.AutoMirrored.Outlined.Chat
        TourPageKind.MEMORY -> Icons.Outlined.Lightbulb
        TourPageKind.ANSWERS -> Icons.Outlined.Compare
        TourPageKind.MORE -> Icons.Outlined.Language
        TourPageKind.DEVICES -> Icons.Outlined.Sync
    }
