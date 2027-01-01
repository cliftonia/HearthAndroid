package app.hearth

import android.app.Application
import android.content.Intent
import app.hearth.domain.ChatModel
import app.hearth.domain.CloudUsageProvider

// A build that ships has no sample data: every hook below hands back exactly what it is given, and nothing can
// switch them. The debug build's version of this file fills the app with tidy examples for the README's pictures.

@Suppress("UNUSED_PARAMETER")
internal fun showcaseModels(application: Application, real: suspend (String) -> List<ChatModel>): suspend (String) -> List<ChatModel> = real

@Suppress("UNUSED_PARAMETER")
internal fun showcaseSync(application: Application, real: suspend () -> Int): suspend () -> Int = real

@Suppress("UNUSED_PARAMETER")
internal fun showcaseCloudUsage(application: Application, real: CloudUsageProvider): CloudUsageProvider = real

// A function, like the debug build's, which decides: the two source sets must offer the same thing.
@Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
internal fun showcaseAllowsCapture(application: Application): Boolean = false

// As above: the debug build's reads the intent.
@Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
internal fun showcaseRequested(intent: Intent?): Boolean = false

@Suppress("UNUSED_PARAMETER")
internal fun startShowcase(application: HearthApplication) = Unit
