package app.hearth.shared

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.net.toUri
import app.hearth.BuildConfig
import app.hearth.domain.ChatModel
import app.hearth.domain.Message
import app.hearth.domain.clipped

/** What is wrong with a reply that is reported. The name goes into the report, which the app's maker reads, in English. */
enum class ReplyReportReason(val reportName: String) {
    HARMFUL("Harmful or dangerous"),
    HATEFUL("Hateful or harassing"),
    SEXUAL("Sexual"),
    FALSE("False or misleading"),
    OTHER("Something else"),
}

/** The report of a reply, as the e-mail it is sent in: why, what the user adds, which model wrote it and what it said. */
internal fun replyReportText(reply: Message, reason: ReplyReportReason, note: String): String = listOfNotNull(
    "Reason: ${reason.reportName}",
    note.trim().takeIf { it.isNotEmpty() }?.let { "Note: $it" },
    reply.modelId?.let { "Model: ${ChatModel(it).displayName}" },
    "Reply:\n" + if (reply.isPicture) "(a picture)" else reply.text.clipped(MAXIMUM_REPORTED_LENGTH),
).joinToString("\n\n")

/**
 * Opens the user's own e-mail app with the report written out, for them to read and send. Nothing is sent by Hearth.
 * Says whether an e-mail app opened.
 */
fun reportReply(context: Context, reply: Message, reason: ReplyReportReason, note: String): Boolean {
    val email = Intent(Intent.ACTION_SENDTO, "mailto:".toUri())
        .putExtra(Intent.EXTRA_EMAIL, arrayOf(BuildConfig.REPORT_ADDRESS).filter { it.isNotEmpty() }.toTypedArray())
        .putExtra(Intent.EXTRA_SUBJECT, "Hearth: a reported reply")
        .putExtra(Intent.EXTRA_TEXT, replyReportText(reply, reason, note))
    return runCatching { context.startActivity(email) }
        .onFailure { Log.w("ReplyReport", "No e-mail app opened: ${it.javaClass.simpleName}") }
        .isSuccess
}

/** The most of a reply that goes into a report, in characters: enough to judge it by. */
private const val MAXIMUM_REPORTED_LENGTH = 8_000
