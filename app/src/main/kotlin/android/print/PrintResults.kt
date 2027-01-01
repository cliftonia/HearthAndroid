package android.print

import android.os.CancellationSignal
import android.os.ParcelFileDescriptor

/**
 * Asks a print adapter to lay a document out and to write it, and says how each went.
 *
 * The answers to those two questions are given to callbacks that only code in this package can make, since the
 * system's print dialog is meant to be the one asking. This file is in the package for that reason alone, and holds
 * nothing else: the app prints a page to a file of its own without showing the dialog.
 */
object PrintResults {
    /** Lays the document out for the given paper. [onResult] is told whether it was. */
    fun layout(adapter: PrintDocumentAdapter, attributes: PrintAttributes, signal: CancellationSignal, onResult: (Boolean) -> Unit) {
        val callback = object : PrintDocumentAdapter.LayoutResultCallback() {
            override fun onLayoutFinished(info: PrintDocumentInfo?, changed: Boolean) = onResult(true)
            override fun onLayoutFailed(error: CharSequence?) = onResult(false)
            override fun onLayoutCancelled() = onResult(false)
        }
        adapter.onLayout(null, attributes, signal, callback, null)
    }

    /** Writes every sheet of the laid out document into [file]. [onResult] is told whether any sheet was written. */
    fun write(adapter: PrintDocumentAdapter, file: ParcelFileDescriptor, signal: CancellationSignal, onResult: (Boolean) -> Unit) {
        val callback = object : PrintDocumentAdapter.WriteResultCallback() {
            override fun onWriteFinished(pages: Array<out PageRange>?) = onResult(!pages.isNullOrEmpty())
            override fun onWriteFailed(error: CharSequence?) = onResult(false)
            override fun onWriteCancelled() = onResult(false)
        }
        adapter.onWrite(arrayOf(PageRange.ALL_PAGES), file, signal, callback)
    }
}
