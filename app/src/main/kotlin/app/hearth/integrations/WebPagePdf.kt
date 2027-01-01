package app.hearth.integrations

import android.content.Context
import android.content.res.Configuration
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrintResults
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import app.hearth.domain.CanvasRequestDecisionKind
import app.hearth.domain.CanvasWebPolicy
import java.io.ByteArrayInputStream
import java.io.File
import java.io.OutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Prints a web page as a PDF, sheet by sheet, without showing it.
 *
 * The page is loaded into a web view that is never on screen, runs no script, reaches no network and no file, goes
 * nowhere and keeps nothing. The web view's own printing then lays it out on paper and writes the sheets, as it
 * would for the system's print dialog, so the text stays text and the page's own rules for paper hold. The page is
 * light on paper whatever the phone is set to, and the web view is made for a light screen besides.
 */
internal object WebPagePdf {
    /** How long a page may take to load before the PDF is given up as one that could not be made. */
    const val LOAD_LIMIT_MILLISECONDS = 30_000L

    /** How long the loaded page may take to be laid out and written, so that nothing waits on a web view that never answers. */
    private const val PRINT_LIMIT_MILLISECONDS = 60_000L

    /** The name the print is given. It is the same for every chat, so nothing of a chat is in it. */
    private const val PRINT_NAME = "Hearth"

    /** The blank edge left around each sheet, in thousandths of an inch: two thirds of an inch. */
    private const val MARGIN_MILS = 667

    /**
     * How finely the sheets are said to be printed: a dot to a point. The text and lines of a PDF are sharp at any
     * size, so nothing is lost by it, and it is the one answer every web view reads alike. Some take the blank edge
     * in dots for one in points: asked for 300 dots to the inch they leave an edge four times too wide, and asked
     * for 600 an edge wider than the sheet, and then never answer at all.
     */
    private const val DOTS_PER_INCH = 72

    /**
     * @param html The whole page. It is loaded with no address of its own, so it can reach nothing relative to one.
     * @param workFolder Where the sheets are written before they are handed on. It is made if it is not there.
     * @param into What the PDF is written to. The PDF is never held whole in memory.
     */
    suspend fun write(context: Context, html: String, paper: PaperKind, workFolder: File, into: OutputStream) = withContext(Dispatchers.Main) {
        val file = withContext(Dispatchers.IO) {
            workFolder.mkdirs()
            File.createTempFile("print", ".pdf", workFolder)
        }
        val webView = try {
            lockedDown(WebView(lightContext(context)))
        } catch (failure: RuntimeException) {
            // A phone whose web view is missing, switched off or being updated cannot make one.
            withContext(Dispatchers.IO) { file.delete() }
            throw PagePrintException("the phone has no web view: ${failure.javaClass.simpleName}")
        }
        try {
            val load = PageLoad()
            webView.webViewClient = Client(load)
            load.finish(LOAD_LIMIT_MILLISECONDS) { webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null) }
            withTimeoutOrNull(PRINT_LIMIT_MILLISECONDS) { writeSheets(webView, paper, file) } ?: throw PagePrintException("it was not written in time")
            withContext(Dispatchers.IO) {
                if (file.length() == 0L) throw PagePrintException("nothing was written")
                file.inputStream().use { it.copyTo(into) }
            }
        } finally {
            webView.destroy()
            withContext(NonCancellable + Dispatchers.IO) { file.delete() }
        }
    }

    /** Lays the loaded page out on paper and writes its sheets to a file of the app's own. */
    private suspend fun writeSheets(webView: WebView, paper: PaperKind, file: File) {
        val adapter = webView.createPrintDocumentAdapter(PRINT_NAME)
        val signal = CancellationSignal()
        adapter.onStart()
        try {
            await(signal, "it was not laid out") { PrintResults.layout(adapter, attributes(paper), signal, it) }
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
            try {
                await(signal, "it was not written") { PrintResults.write(adapter, descriptor, signal, it) }
            } finally {
                // Closed however the writing ended: answered, given up, out of time, or refused as it was asked.
                runCatching { descriptor.close() }
            }
        } finally {
            adapter.onFinish()
        }
    }

    /**
     * Waits for one answer from the web view's printing, and fails with [step] if the answer is that it went wrong.
     * Giving the work up tells the web view to stop, and ends the wait at once.
     */
    private suspend fun await(signal: CancellationSignal, step: String, ask: ((Boolean) -> Unit) -> Unit) {
        val isDone = suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { signal.cancel() }
            ask { if (continuation.isActive) continuation.resume(it) }
        }
        if (!isDone) throw PagePrintException(step)
    }

    /** The sheet the page is laid out on: upright, with a blank edge all round. */
    private fun attributes(paper: PaperKind): PrintAttributes = PrintAttributes.Builder()
        .setMediaSize(if (paper == PaperKind.A4) PrintAttributes.MediaSize.ISO_A4 else PrintAttributes.MediaSize.NA_LETTER)
        .setResolution(PrintAttributes.Resolution("pdf", "pdf", DOTS_PER_INCH, DOTS_PER_INCH))
        .setMinMargins(PrintAttributes.Margins(MARGIN_MILS, MARGIN_MILS, MARGIN_MILS, MARGIN_MILS))
        .build()

    /** The same context as for a phone set to its light theme, so that a page that follows the reader's theme is light. */
    private fun lightContext(context: Context): Context {
        val light = Configuration(context.resources.configuration)
        light.uiMode = (light.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_NO
        return context.createConfigurationContext(light)
    }

    /**
     * Sets a new web view up so that the page in it can do nothing but be laid out: no script, nothing from the
     * network (refused by the setting and again by the answer to each request), nothing from the phone's files or
     * from another app, nothing kept, and no navigation.
     */
    private fun lockedDown(view: WebView): WebView {
        view.settings.apply {
            javaScriptEnabled = false
            javaScriptCanOpenWindowsAutomatically = false
            blockNetworkLoads = true
            blockNetworkImage = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            allowFileAccess = false
            allowContentAccess = false
            domStorageEnabled = false
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) WebSettingsCompat.setAlgorithmicDarkeningAllowed(this, false)
        }
        view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        view.setDownloadListener { _, _, _, _, _ -> }
        return view
    }

    /** Tells the wait how the load went, refuses every request that is not the page's own content, and lets the page go nowhere. */
    private class Client(private val load: PageLoad) : WebViewClient() {
        private val policy = CanvasWebPolicy()

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            when (policy.requestDecision(request.url?.toString())) {
                CanvasRequestDecisionKind.ALLOW -> null
                CanvasRequestDecisionKind.BLOCK -> WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }

        /** The page is loaded by the app and by nothing else: a link, a redirect or a refresh written into it is refused. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

        @Deprecated("Asked of older web views, which are answered the same way.")
        override fun shouldOverrideUrlLoading(view: WebView, url: String?): Boolean = true

        override fun onPageFinished(view: WebView, url: String?) = load.finished()

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) load.failed()
        }

        /** A web view whose page has crashed or been killed is done with; the app carries on without it. */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            load.failed()
            return true
        }
    }
}
