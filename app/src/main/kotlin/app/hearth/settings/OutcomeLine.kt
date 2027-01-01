package app.hearth.settings

import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.hearth.designsystem.HearthTheme
import app.hearth.shared.Outcome

/**
 * How something asked for from a page ended, said beneath its row and announced as it appears: quietly when it went
 * well, as a problem when it did not. Nothing is drawn at rest, nor while it is being done, which the row's own
 * spinner says.
 */
@Composable
internal fun <S, F> OutcomeLine(outcome: Outcome<S, F>, succeeded: @Composable (S) -> String, failed: @Composable (F) -> String) {
    when (outcome) {
        Outcome.Idle, Outcome.Checking -> Unit
        is Outcome.Succeeded -> Text(
            succeeded(outcome.value),
            color = HearthTheme.colors.mute,
            style = HearthTheme.type.footnoteSnug,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        is Outcome.Failed -> ProblemLine(failed(outcome.reason))
    }
}

/** The spinner at the end of a row whose work is being done. It says nothing itself: the row's own state does. */
@Composable
internal fun RowSpinner(isShown: Boolean) {
    if (isShown) CircularProgressIndicator(Modifier.size(HearthTheme.sizes.iconS), color = HearthTheme.colors.pine, strokeWidth = 2.dp)
}
