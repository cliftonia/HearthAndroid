package app.hearth.chat

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.hearth.R
import app.hearth.designsystem.HearthTheme
import app.hearth.domain.ReplyStatistics
import app.hearth.domain.ReplyStatisticsFormatter

/** What to show of a reply's figures, with its numbers written the way the user's region writes them. */
@Composable
internal fun replyStatisticsParts(statistics: ReplyStatistics?): ReplyStatisticsFormatter.Parts {
    val locale = LocalConfiguration.current.locales[0]
    return remember(statistics, locale) { ReplyStatisticsFormatter(locale).parts(statistics) }
}

/**
 * One quiet line saying how fast and how long a finished reply was: under the reply when asked for, and under each
 * model's name where two answers are compared.
 */
@Composable
internal fun ReplyStatisticsLine(parts: ReplyStatisticsFormatter.Parts, modifier: Modifier = Modifier) {
    val spoken = parts.spokenCaption()
    Text(
        parts.caption(),
        color = HearthTheme.colors.mute,
        style = HearthTheme.type.footnote,
        modifier = modifier.fillMaxWidth().semantics { contentDescription = spoken },
    )
}

/** The figures in a line, the known ones only: "42 tokens/s · 512 tokens · 1,204 in prompt · first word 0.8 s". */
@Composable
private fun ReplyStatisticsFormatter.Parts.caption(): String {
    val formatter = countFormatter()
    return listOfNotNull(
        tokensPerSecond?.let { stringResource(R.string.statistics_speed, it) },
        outputTokens?.let { pluralStringResource(R.plurals.statistics_tokens, it, formatter.count(it)) },
        promptTokens?.let { stringResource(R.string.statistics_prompt, formatter.count(it)) },
        firstWordSeconds?.let { stringResource(R.string.statistics_first_word, it) },
    ).joinToString(" · ")
}

/** The same figures as a sentence, with nothing shortened, for a screen reader. */
@Composable
private fun ReplyStatisticsFormatter.Parts.spokenCaption(): String {
    val formatter = countFormatter()
    return listOfNotNull(
        tokensPerSecond?.let { stringResource(R.string.statistics_speed_spoken, it) },
        outputTokens?.let { pluralStringResource(R.plurals.statistics_tokens_spoken, it, formatter.count(it)) },
        promptTokens?.let { pluralStringResource(R.plurals.statistics_prompt_spoken, it, formatter.count(it)) },
        firstWordSeconds?.let { stringResource(R.string.statistics_first_word_spoken, it) },
    ).joinToString(", ")
}

@Composable
private fun countFormatter(): ReplyStatisticsFormatter {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { ReplyStatisticsFormatter(locale) }
}
