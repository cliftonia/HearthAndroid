package app.hearth.domain

/** What the canvas decides about something its page asks to load. */
enum class CanvasRequestDecisionKind { ALLOW, BLOCK }

/** What the canvas decides about a navigation its page asks for. */
enum class CanvasNavigationDecisionKind { ALLOW, CANCEL }

/**
 * What a page shown in the canvas may do. The page was written by a model, so it is untrusted: it may run its
 * own scripts, and nothing else.
 *
 * - It is loaded from a string with [BASE_ADDRESS] as its address, so it has no origin and no files to reach.
 * - Nothing is fetched over the network: [requestDecision] blocks every request but one that carries its own
 *   content, and the rules in [contentSecurityPolicy], which the page is given before anything of its own, refuse
 *   every connection a script can open, a socket included.
 * - It goes nowhere: [navigationDecision] cancels every navigation but the page's own. A tapped link therefore
 *   opens nothing, here or in the browser.
 * - It is given no window, camera, microphone, place or file: the constants below.
 * - It is given no peer connection, in its own window or any frame's, and no frame it cannot reach: [startScript],
 *   and no shadow root made from its markup, where a frame could be hidden from that script: [document].
 *
 * The web view that enforces this is `CanvasWebPreview` in the app; the decisions are here so that they can be
 * tested.
 */
class CanvasWebPolicy {
    /**
     * Whether something the page asks to load may be loaded. Only what carries its own content (`data:`) or is
     * the empty page itself (`about:`) may; everything else is a way to the network, or to a file, and is
     * answered with nothing.
     */
    fun requestDecision(address: String?): CanvasRequestDecisionKind =
        if (scheme(address) in LOCAL_SCHEMES) CanvasRequestDecisionKind.ALLOW else CanvasRequestDecisionKind.BLOCK

    /**
     * Whether a navigation may go ahead. A page loaded from a string lives at `about:blank`, and so do the
     * frames it writes itself and the places within it that its own links jump to. Those are allowed; anything
     * with any other address is a way out of the page and is cancelled, whether a tap or a script asked for it.
     */
    fun navigationDecision(address: String?): CanvasNavigationDecisionKind =
        if (scheme(address) == "about") CanvasNavigationDecisionKind.ALLOW else CanvasNavigationDecisionKind.CANCEL

    /**
     * The rules the page is held to by the web view's own engine, whatever its scripts do, and the frames it
     * makes with it: scripts, styles, pictures and sounds only from the page itself, no connection of any kind
     * (`fetch`, a request, a beacon, a socket), no form sent anywhere, no other base address, no plug-in, and
     * no peer connection.
     */
    val contentSecurityPolicy: String
        get() = listOf(
            "default-src 'unsafe-inline' 'unsafe-eval' data: blob:",
            "connect-src data: blob:",
            "object-src 'none'",
            "form-action 'none'",
            "base-uri 'none'",
            "webrtc 'block'",
        ).joinToString("; ")

    /**
     * Run before the page's own scripts: takes away the one way to reach the network that is not a request, a
     * peer connection, and has a beacon say truthfully that it was not sent, where the engine would take it, say
     * that it had, and then drop it.
     *
     * Taking them out of the page's own window is not enough. A frame the page makes starts with an empty
     * document of its own, with peer connections of its own, which no script run at the start of a document
     * reaches (measured on the emulator), so the page could take one from there. So the script does the same
     * to every frame the moment it is made or reached, before the page can use it: everything a script makes
     * a frame or reaches its window with (putting elements or markup into the page, `document.write`, a
     * frame's `contentWindow`, and the like) seals every frame in the page as it does so, frames within frames
     * included, and puts the same script into each. A frame that the parser puts in the page is sealed before
     * the next script runs, by a watch on the document's changes, and one whose loading runs the page's code at
     * once, by listening ahead of the page.
     *
     * It fails closed. A frame it cannot reach cannot be sealed, and the only frame in a page that cannot be
     * reached is one with a `sandbox` that keeps it apart, so a sandbox is never given: it is taken off a frame
     * before the frame is put in the page, and setting one is ignored. A frame it still cannot reach is taken out
     * of the page. Markup that would make a shadow root (`setHTMLUnsafe`, `Document.parseHTMLUnsafe` and a
     * `DOMParser` asked to include shadow roots, where the engine has them) is read as plain markup, and
     * `document.write` and `writeln` do nothing, since they make one from markup as the parser does and a name split
     * across writes cannot be renamed reliably, so a frame cannot be hidden in one; the page's own markup has had the
     * same done in [document] ([CanvasShadowRootTransformer]). An
     * open shadow root the sweep comes across that no script asked for is swept and watched like one a script made,
     * and a frame in any shadow root is sealed when the sweep finds it or its window is asked for, since a frame
     * there is not among the page's frames by index. What it uses it takes before the page can change it.
     *
     * The web view also runs it at the start of every frame's document ([START_SCRIPT_ORIGIN_RULES]), where it
     * can.
     */
    val startScript: String
        get() = canvasStartScript

    /**
     * The document the web view is given for a piece: a page as it was written, a drawing centred in a page of
     * its own, each with the rules and the script above ahead of anything of its own and its declarative shadow
     * roots made inert ([CanvasShadowRootTransformer]). `null` for a kind that is not shown in a web view.
     */
    fun document(kind: CanvasKind, text: String): String? = when (kind) {
        CanvasKind.Html -> guarded(CanvasShadowRootTransformer.inert(text))
        CanvasKind.Svg -> listOf(
            "<!doctype html>",
            "<html>",
            "<head>",
            guard,
            "<meta charset=\"utf-8\">",
            "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">",
            "<style>",
            "html, body { height: 100%; margin: 0; background: #ffffff; }",
            "body { display: flex; align-items: center; justify-content: center; }",
            "svg { max-width: 100%; max-height: 100%; }",
            "</style>",
            "</head>",
            "<body>",
            CanvasShadowRootTransformer.inert(text),
            "</body>",
            "</html>",
        ).joinToString("\n")
        CanvasKind.Markdown, is CanvasKind.Code -> null
    }

    /** The rules and the script, as the first things in a page's head. */
    private val guard: String
        get() = "<meta http-equiv=\"Content-Security-Policy\" content=\"$contentSecurityPolicy\">" +
            "<meta http-equiv=\"x-dns-prefetch-control\" content=\"off\"><script>$startScript</script>"

    /**
     * The page with the guard put first. A page that opens by declaring what it is keeps that declaration
     * first, since anything before it would change how the page is laid out.
     */
    private fun guarded(page: String): String {
        val end = DOCTYPE.find(page.take(DOCTYPE_SEARCH_LENGTH))?.range?.last?.plus(1) ?: 0
        return page.substring(0, end) + guard + page.substring(end)
    }

    /** The scheme of an address, in small letters; `null` when it has none that can be read. */
    private fun scheme(address: String?): String? = address?.let(SCHEME::find)?.groupValues?.get(1)?.lowercase()

    companion object {
        /** The address a page is loaded at: no site, no file, nothing that gives it an origin. */
        const val BASE_ADDRESS = "about:blank"

        /** The documents the start script is also run at the start of, where the web view can: every one, whatever its origin. */
        val START_SCRIPT_ORIGIN_RULES = setOf("*")

        /** A page that asks for a new window, as `window.open` and a link with a target do, gets none. */
        const val ALLOWS_NEW_WINDOWS = false

        /** A page that asks for the camera, the microphone or anything else the phone guards is refused without the user being asked. */
        const val ALLOWS_PERMISSIONS = false

        /** A page that asks where the phone is is refused without the user being asked. */
        const val ALLOWS_GEOLOCATION = false

        /** A page that asks for a file of the user's is given none, and no picker is shown. */
        const val ALLOWS_FILE_CHOOSING = false

        /** A page that offers a download has it ignored. */
        const val ALLOWS_DOWNLOADS = false

        /** How much of a page is searched for the declaration it opens with. */
        private const val DOCTYPE_SEARCH_LENGTH = 4_000
        private val LOCAL_SCHEMES = setOf("data", "about")
        private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")
        private val DOCTYPE = Regex("^(?:\\s|\\uFEFF|<!--.*?-->)*<!doctype[^>]*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    }
}
