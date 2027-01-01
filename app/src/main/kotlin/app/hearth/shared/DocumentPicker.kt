package app.hearth.shared

import android.content.ActivityNotFoundException
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import app.hearth.integrations.AttachmentLoader
import app.hearth.integrations.ProjectFileLoader
import kotlinx.coroutines.launch

/**
 * The phone's picker for the files whose text can be read ([AttachmentLoader.DOCUMENT_TYPES]), as something to
 * call. What is picked is read off the main thread and handed to [onRead]. A phone with no app to pick files with
 * calls [onUnavailable] instead of stopping the app.
 */
@Composable
fun rememberDocumentPicker(
    attachments: AttachmentLoader,
    onRead: (AttachmentLoader.Documents) -> Unit,
    onUnavailable: () -> Unit,
): () -> Unit {
    val scope = rememberCoroutineScope()
    return rememberFilePicker(AttachmentLoader.DOCUMENT_TYPES, { scope.launch { onRead(attachments.documents(it)) } }, onUnavailable)
}

/**
 * The phone's picker for a project's reference files ([ProjectFileLoader.FILE_TYPES]), as something to call. The
 * addresses of what is picked are handed to [onPicked] and nothing is read here: a book takes a while to read, and
 * what reads it must outlive this screen being drawn again, as when the phone is turned.
 */
@Composable
fun rememberProjectFilePicker(onPicked: (List<String>) -> Unit, onUnavailable: () -> Unit): () -> Unit =
    rememberFilePicker(ProjectFileLoader.FILE_TYPES, onPicked, onUnavailable)

/** A picker for files of the given kinds, whose addresses are handed to [onPicked]. */
@Composable
private fun rememberFilePicker(types: Array<String>, onPicked: (List<String>) -> Unit, onUnavailable: () -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onPicked(uris.map(Uri::toString))
    }
    return {
        try {
            launcher.launch(types)
        } catch (failure: ActivityNotFoundException) {
            Log.w(TAG, "No app can pick a file: ${failure.javaClass.simpleName}")
            onUnavailable()
        }
    }
}

private const val TAG = "DocumentPicker"
