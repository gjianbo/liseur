package com.chmouel.liseur.ui.markdown

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.chmouel.liseur.data.markdown.MdAnchorRef
import com.chmouel.liseur.data.markdown.MdHtml
import com.chmouel.liseur.data.settings.ReaderTheme
import com.chmouel.liseur.reader.NightImageDim
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

internal data class MdPagePosition(
    val chapterId: String,
    val anchor: String,
    val fraction: Double,
    /** The words the position sits on, so it can be found after a re-render. */
    val ref: MdAnchorRef = MdAnchorRef(),
)

data class MdVisualMark(
    val anchor: String,
    val text: String,
    val tint: String?,
    /** The words the mark sits on; empty on marks made before it was stored. */
    val ref: MdAnchorRef = MdAnchorRef(),
    /**
     * When true, the mark must be found at its own anchor or quoted block: the
     * whole-chapter search fallback is never used. Synced-in marks carry it so
     * a mark whose passage moved is not painted over the same words elsewhere.
     */
    val exactOnly: Boolean = false,
)

/** [marks] as the page's range payload. Exact-only marks say so on the wire. */
internal fun mdRangesJson(marks: List<MdVisualMark>): String = JSONArray().apply {
    marks.forEach { mark ->
        val entry = JSONObject()
            .put("anchor", mark.anchor)
            .put("text", mark.text)
            .put("tint", mark.tint ?: "YELLOW")
        if (mark.exactOnly) entry.put("exact", true)
        // Sent only when the mark knows them: a row written before the
        // anchors existed must not be handed empty strings, or the page
        // would search for a quote that is not there instead of using the
        // offset it does have.
        mark.ref.selector?.let { entry.put("selector", it) }
        mark.ref.before?.let { entry.put("before", it) }
        mark.ref.after?.let { entry.put("after", it) }
        put(entry)
    }
}.toString().replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

/** The yellow highlight rule, with literal colours old WebViews can paint. */
internal fun mdHighlightCss(theme: ReaderTheme): String {
    val p = mdPalette(theme)
    return "::highlight(md-yellow) { background-color:${p.markBackground}; color:${p.markForeground}; }"
}

private data class MdPalette(
    val background: String,
    val foreground: String,
    val surface: String,
    val border: String,
    val link: String,
    val markBackground: String,
    val markForeground: String,
    val dark: Boolean,
)

private fun mdPalette(theme: ReaderTheme): MdPalette {
    val dark = theme.isDarkPage
    return MdPalette(
        background = cssHex(theme.background),
        foreground = cssHex(theme.foreground),
        surface = if (dark) cssHex(theme.background, lighten = 0.10f, towardWhite = true)
                  else cssHex(theme.background, darken = 0.05f),
        border = cssHex(theme.foreground, lighten = 0.75f, towardWhite = !dark),
        link = if (dark) "#8ab4f8" else "#4a90d9",
        markBackground = if (dark) "#7a5c1e" else "#ffe08a",
        markForeground = if (dark) "#f2e6c8" else cssHex(theme.foreground),
        dark = dark,
    )
}

private fun cssHex(
    color: Color,
    lighten: Float = 0f,
    darken: Float = 0f,
    towardWhite: Boolean = false,
): String {
    var r = (color.red * 255).toInt().coerceIn(0, 255)
    var g = (color.green * 255).toInt().coerceIn(0, 255)
    var b = (color.blue * 255).toInt().coerceIn(0, 255)
    if (lighten > 0f) {
        val t = if (towardWhite) 255 else 0
        r = (r + (t - r) * lighten).toInt().coerceIn(0, 255)
        g = (g + (t - g) * lighten).toInt().coerceIn(0, 255)
        b = (b + (t - b) * lighten).toInt().coerceIn(0, 255)
    }
    if (darken > 0f) {
        r = (r * (1 - darken)).toInt().coerceIn(0, 255)
        g = (g * (1 - darken)).toInt().coerceIn(0, 255)
        b = (b * (1 - darken)).toInt().coerceIn(0, 255)
    }
    return "#%02x%02x%02x".format(r, g, b)
}

internal class MdWebView(
    private val context: Context,
    private val onSelection: (text: String, anchor: String, ref: MdAnchorRef, x: Float, y: Float) -> Unit,
    private val onLink: (String) -> Unit,
    private val onPosition: (MdPagePosition) -> Unit,
    /** A tap on the text, not on a link and not clearing a selection: the reader toggles its bars. */
    private val onTap: () -> Unit,
    /** A picture was tapped: its source in the page, and its alternative text. */
    private val onImage: (src: String, alt: String) -> Unit,
    /** A sideways drag asked for the chapter beside this one; true is forwards. */
    private val onSwipe: (forward: Boolean) -> Unit,
    private val onRenderGone: () -> Unit,
) {
    val view = object : WebView(context) {
        override fun startActionMode(callback: ActionMode.Callback, type: Int): ActionMode? {
            if (type != ActionMode.TYPE_FLOATING) return super.startActionMode(callback, type)
            return super.startActionMode(object : ActionMode.Callback2() {
                override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                    val created = callback.onCreateActionMode(mode, menu)
                    menu.clear()
                    return created
                }
                override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                    callback.onPrepareActionMode(mode, menu)
                    menu.clear()
                    return true
                }
                override fun onActionItemClicked(mode: ActionMode, item: MenuItem) = false
                override fun onDestroyActionMode(mode: ActionMode) = callback.onDestroyActionMode(mode)
                override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
                    (callback as? ActionMode.Callback2)?.onGetContentRect(mode, view, outRect)
                }
            }, type)
        }
    }
    private var activeChapter: String? = null
    private var pageToken = ""
    private data class Document(
        val token: String,
        val html: ByteArray,
        val assets: File,
        val fonts: List<MdFontFace>,
    )
    @Volatile private var document: Document? = null

    init {
        @SuppressLint("SetJavaScriptEnabled")
        view.settings.javaScriptEnabled = true
        view.settings.allowFileAccess = false
        view.settings.allowContentAccess = false
        view.settings.setSupportMultipleWindows(false)
        view.settings.useWideViewPort = true
        // A technical book is full of diagrams and screenshots; being unable to
        // zoom into one is the difference between reading it and squinting at it.
        view.settings.setSupportZoom(true)
        view.settings.builtInZoomControls = true
        view.settings.displayZoomControls = false
        view.isLongClickable = true
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(web: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (request.isForMainFrame && request.hasGesture() && MdHtml.isExternal(url) &&
                    request.url.host != HOST
                ) {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                }
                return true
            }

            override fun shouldInterceptRequest(web: WebView, request: WebResourceRequest): WebResourceResponse {
                val uri = request.url
                if (uri.scheme != "https" || uri.host != HOST || uri.port != -1 || request.method != "GET") {
                    return blocked()
                }
                val path = uri.path.orEmpty()
                val page = document ?: return blocked()
                val bookPath = "/book/${page.token}/"
                if (request.isForMainFrame && path == bookPath + "index.html") {
                    return WebResourceResponse("text/html", "utf-8", page.html.inputStream())
                }
                if (request.isForMainFrame) return blocked()
                val encoding = if (path.endsWith(".js") || path.endsWith(".css")) "utf-8" else null
                val type = when (path.substringAfterLast('.').lowercase()) {
                    "js" -> "text/javascript"
                    "css" -> "text/css"
                    "woff2" -> "font/woff2"
                    "ttf" -> "font/ttf"
                    "otf" -> "font/otf"
                    "png" -> "image/png"
                    "jpg", "jpeg" -> "image/jpeg"
                    "gif" -> "image/gif"
                    "webp" -> "image/webp"
                    "svg" -> "image/svg+xml"
                    "bmp" -> "image/bmp"
                    else -> return blocked()
                }
                return runCatching {
                    val input = when {
                        path.startsWith("/renderer/") -> {
                            val name = path.removePrefix("/renderer/")
                            if (name !in rendererFiles && !fontName.matches(name)) return blocked()
                            context.assets.open("md/$name")
                        }
                        path.startsWith("/fonts/") -> {
                            val name = path.removePrefix("/fonts/")
                            if (!bundledFontName.matches(name)) return blocked()
                            context.assets.open("fonts/$name")
                        }
                        path.startsWith("/userfonts/") -> {
                            val face = page.fonts.firstOrNull { it.url == path } ?: return blocked()
                            val file = face.file ?: return blocked()
                            file.inputStream()
                        }
                        else -> {
                            val name = path.removePrefix(bookPath)
                            if (!path.startsWith(bookPath) || !imageName.matches(name)) return blocked()
                            val file = com.chmouel.liseur.data.markdown.MdImporter.contained(page.assets, name) ?: return blocked()
                            file.inputStream()
                        }
                    }
                    WebResourceResponse(type, encoding, input)
                }.getOrElse { blocked() }
            }

            override fun onRenderProcessGone(web: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                onRenderGone()
                return true
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(view, "MdReader", setOf(ORIGIN)) { _, message, origin, isMainFrame, _ ->
                if (!isMainFrame || origin.toString().trimEnd('/') != ORIGIN) return@addWebMessageListener
                val data = message.data ?: return@addWebMessageListener
                if (data.length > 80_000) return@addWebMessageListener
                val json = runCatching { JSONObject(data) }.getOrNull() ?: return@addWebMessageListener
                if (json.optString("token") != pageToken) return@addWebMessageListener
                when (json.optString("type")) {
                    "tap" -> onTap()
                    "image" -> onImage(json.optString("src"), json.optString("alt"))
                    "link" -> onLink(json.optString("target"))
                    "swipe" -> onSwipe(json.optBoolean("forward", true))
                    "relocation" -> announceRelocationNeeded()
                    "selection" -> onSelection(
                        json.optString("text"), json.optString("anchor"),
                        json.toAnchorRef(),
                        json.optDouble("x", 0.0).toFloat(), json.optDouble("y", 0.0).toFloat(),
                    )
                    "position" -> {
                        val chapter = activeChapter ?: return@addWebMessageListener
                        val fraction = json.optDouble("fraction", 0.0)
                        if (fraction.isFinite()) onPosition(
                            MdPagePosition(
                                chapter, json.optString("anchor"), fraction.coerceIn(0.0, 1.0),
                                json.toAnchorRef(),
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun blocked() = WebResourceResponse(
        "text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArray(0).inputStream(),
    )

    fun load(
        chapterId: String?,
        sanitizedHtml: String,
        assetDir: File,
        theme: ReaderTheme,
        typography: MdTypography,
        marks: List<String> = emptyList(),
        anchoredMarks: List<MdVisualMark> = emptyList(),
        jumpTo: String? = null,
        jumpAnchor: String? = null,
        autoSpeed: Int = 0,
        jumpRef: MdAnchorRef = MdAnchorRef(),
        /** Which occurrence of [jumpTo] to land on, 0 being the first. */
        jumpOccurrence: Int = 0,
        /** How much to dim images on the page; 1.0 leaves them alone. */
        imageDim: Float = 1f,
        /**
         * The sentence the voice is on, tinted once the page is laid out.
         *
         * The page is built before the narration knows it has one, and again
         * when the reader changes a font size mid-sentence: the tint is part
         * of the page, not of the jump, so it is handed over with it.
         */
        speak: MdAnchorRef? = null,
        /** Land only on the anchor or its quoted block; never search the whole chapter. */
        jumpExact: Boolean = false,
        resumeChapterFraction: Double? = null,
    ) {
        activeChapter = chapterId
        val nonce = UUID.randomUUID().toString()
        pageToken = nonce
        val css = buildCss(typography, theme, imageDim)
        // The WebView is painted the page colour before the document lands, or a
        // dark page flashes white on the way in.
        view.setBackgroundColor(AndroidColor.parseColor(mdPalette(theme).background))
        val page = buildString {
            append("<!doctype html><html><head><meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            append("<meta http-equiv=\"Content-Security-Policy\" content=\"")
            append("default-src 'none'; script-src 'nonce-$nonce'; style-src 'self' 'unsafe-inline'; ")
            append("img-src 'self' data:; font-src 'self'; base-uri 'none'; form-action 'none'\">")
            append("<link rel=\"stylesheet\" href=\"/renderer/katex.min.css\">")
            append("<link id=\"md-hl-theme\" rel=\"stylesheet\" href=\"/renderer/highlight-${if (theme.isDarkPage) "dark" else "light"}.min.css\">")
            for (script in rendererFiles.filter { it.endsWith(".js") }) {
                append("<script nonce=\"$nonce\" src=\"/renderer/$script\"></script>")
            }
            append("<style>").append(css).append("</style>")
            append("<style id=\"md-mark-rule\">").append(mdHighlightCss(theme)).append("</style>")
            append("</head><body><main id=\"md-content\">")
            append(sanitizedHtml)
            append("</main>")
            append("<script nonce=\"$nonce\">")
            append("window.MD_MARKS=").append(marksJson(marks)).append(';')
            append("window.MD_RANGES=").append(rangesJson(anchoredMarks)).append(';')
            append("window.MD_AUTO_SPEED=").append(autoSpeed).append(';')
            append("window.MD_SOURCE_LABEL=").append(quoted(context.getString(com.chmouel.liseur.R.string.about_source))).append(';')
            append("window.MD_TOKEN=").append(quoted(nonce)).append(';')
            if (!jumpTo.isNullOrBlank()) append("window.MD_SCROLL_PENDING=").append(quoted(jumpTo))
                .append(";window.MD_SCROLL_PENDING_AT=").append(jumpOccurrence).append(';')
            if (!jumpAnchor.isNullOrBlank()) {
                append("window.MD_JUMP=").append(quoted(jumpAnchor)).append(';')
                if (jumpExact) append("window.MD_JUMP_EXACT=true;")
            }
            append("window.MD_JUMP_REF=").append(refJson(jumpRef)).append(';')
            resumeChapterFraction?.takeIf { it in 0.0..1.0 }?.let {
                append("window.MD_RESUME_FRACTION=").append(it).append(';')
            }
            if (speak != null) append("window.MD_SPEAK_PENDING=").append(refJson(speak)).append(';')
            append("</script>")
            for (script in listOf(RENDER_JS, MARKS_JS, TYPOGRAPHY_JS, THEME_JS, LOCATION_JS)) {
                append(script.replace("<script>", "<script nonce=\"$nonce\">"))
            }
            append("</body></html>")
        }
        document = Document(nonce, page.toByteArray(Charsets.UTF_8), assetDir, typography.fontFaces)
        view.loadUrl("$ORIGIN/book/$nonce/index.html")
    }

    fun applyRanges(marks: List<MdVisualMark>) {
        view.evaluateJavascript("window.MD_RANGES=${rangesJson(marks)}; window.MD_APPLY_RANGES?.()", null)
    }

    fun jump(
        anchor: String,
        fallbackText: String? = null,
        ref: MdAnchorRef = MdAnchorRef(),
        exactOnly: Boolean = false,
    ) {
        if (exactOnly) {
            view.evaluateJavascript("window.MD_GO?.(${quoted(anchor)}, ${refJson(ref)}, true)") { value ->
                if (value?.trim() != "true") announceRelocationNeeded()
            }
            return
        }
        view.evaluateJavascript(
            "window.MD_GO?.(${quoted(anchor)}, ${refJson(ref)}) || window.MD_FIND?.(${quoted(fallbackText.orEmpty())})",
            null,
        )
    }

    /** A synced-in mark no longer sits where its quote says; tell the reader once. */
    private fun announceRelocationNeeded() {
        Toast.makeText(
            context,
            context.getString(com.chmouel.liseur.R.string.md_sync_relocate_hint),
            Toast.LENGTH_SHORT,
        ).show()
    }

    /** Tints the sentence being read aloud, or clears the tint when [ref] is null. */
    fun speak(ref: MdAnchorRef?) {
        val call = if (ref == null) {
            "window.MD_SPEAK_PENDING=null; window.MD_SPEAK_CLEAR?.()"
        } else {
            val json = refJson(ref)
            "window.MD_SPEAK_PENDING=$json; window.MD_SPEAK?.($json)"
        }
        view.evaluateJavascript(call, null)
    }

    fun findText(text: String, occurrence: Int = 0) =
        view.evaluateJavascript("window.MD_FIND?.(${quoted(text)}, $occurrence)", null)

    /** Whether the sentence [ref] names is on screen, answered on the main thread. */
    fun spokenVisible(ref: MdAnchorRef, onResult: (Boolean) -> Unit) {
        try {
            view.evaluateJavascript(
                "window.MD_SPEAK_VISIBLE ? window.MD_SPEAK_VISIBLE(${refJson(ref)}) : false",
            ) { value -> onResult(value?.trim() == "true") }
        } catch (_: Exception) {
            onResult(false)
        }
    }

    fun clearSelection() = view.evaluateJavascript("window.getSelection()?.removeAllRanges()", null)

    /** Moves the page to [fraction] of this chapter, 0..1. */
    fun scrollToFraction(fraction: Double) =
        view.evaluateJavascript("window.MD_SCROLL_TO?.(${fraction.coerceIn(0.0, 1.0)})", null)

    fun setAutoScroll(speed: Int) {
        view.evaluateJavascript("window.MD_AUTO_SPEED=$speed", null)
    }

    fun checkpoint() = view.evaluateJavascript("window.MD_REPORT?.()", null)

    private fun rangesJson(marks: List<MdVisualMark>): String = mdRangesJson(marks)

    /**
     * The words a page message carries, if it carries any.
     *
     * Absent keys and empty strings both mean "none": the page omits them when
     * the selection had no block around it, and a caller has no use for a
     * selector of `""`.
     */
    private fun JSONObject.toAnchorRef(): MdAnchorRef = MdAnchorRef(
        selector = optString("selector").takeIf { it.isNotBlank() },
        before = optString("before").takeIf { it.isNotEmpty() },
        highlight = optString("highlight").takeIf { it.isNotBlank() },
        after = optString("after").takeIf { it.isNotEmpty() },
    )

    /**
     * Applies [typography] to the chapter already on screen.
     *
     * Everything the sheet changes is a number the page reads through a CSS
     * custom property, so the new value can be set on the live document. A
     * reload would have shown the change too — and put the reader back at the
     * top of the chapter, which is not what "make the text bigger" should cost.
     * The scroll offset is held across the reflow, since the text below the
     * reader grows or shrinks under them.
     */
    fun applyTypography(typography: MdTypography) {
        val json = typographyJson(typography)
        view.evaluateJavascript(
            "if (window.MD_APPLY_TYPE) { window.MD_APPLY_TYPE($json) }" +
                " else { window.MD_TYPE_PENDING = $json }",
            null,
        )
    }

    /** [typography] as a JSON object literal, for the script above. */
    private fun typographyJson(t: MdTypography): String {
        val fields = buildList {
            add("\"font\":${t.fontPx}")
            add("\"line\":${t.lineHeight}")
            add("\"x\":${t.padHorizontalDp}")
            add("\"bottom\":${t.padBottomDp}")
            add("\"align\":\"${t.textAlign}\"")
            t.fontWeight?.let { add("\"weight\":$it") }
            t.letterSpacingEm?.let { add("\"letter\":$it") }
            t.wordSpacingEm?.let { add("\"word\":$it") }
            t.paragraphSpacingEm?.let { add("\"para\":$it") }
            t.hyphens?.let { add("\"hyphens\":\"$it\"") }
            add("\"indent\":\"${if (t.paragraphIndent) "2em" else "0"}\"")
            add("\"pre\":\"${if (t.wrapCode) "pre-wrap" else "pre"}\"")
            add("\"h1\":\"${if (t.hideChapterTitle) "none" else "block"}\"")
            add("\"family\":${JSONObject.quote(fontFamilyCss(t))}")
        }
        return fields.joinToString(separator = ",", prefix = "{", postfix = "}")
    }

    /**
     * Paints [marks] over the chapter already on screen, without reloading it.
     *
     * Reloading the HTML to show one new highlight reset the reader to the top
     * of the chapter: a chapter is a single page here, so there is no "current
     * position" a reload could keep. The text itself has not changed — only the
     * decoration over it — so the marks go into the live document, and the
     * script holds the scroll offset across the DOM edits.
     *
     * Safe to call with the same set twice, and safe to call while the page is
     * still parsing: the script queues the request and paints once it can.
     */
    fun applyMarks(marks: List<String>) {
        val json = marksJson(marks)
        view.evaluateJavascript(
            // Queued rather than dropped when the page is still parsing: the
            // script picks MD_MARKS_PENDING up as it finishes and paints that
            // instead of the set the page was loaded with.
            "if (window.MD_APPLY_MARKS) { window.MD_APPLY_MARKS($json) }" +
                " else { window.MD_MARKS_PENDING = $json }",
            null,
        )
    }

    /**
     * Scrolls the chapter to the passage [phrase], if it is still there.
     *
     * A mark is stored as a hash of its text plus the text itself, so opening one
     * from the notebook is a search for that text on the page. It is the same
     * matching the highlights use, which is why a mark that cannot be painted
     * cannot be scrolled to either — the two would otherwise disagree about what
     * is on the page.
     *
     * Queued like the others when the page has not parsed yet.
     */
    fun scrollToText(phrase: String) {
        val quoted = quoted(phrase)
        view.evaluateJavascript(
            "if (window.MD_SCROLL_TO_TEXT) { window.MD_SCROLL_TO_TEXT($quoted) }" +
                " else { window.MD_SCROLL_PENDING = $quoted }",
            null,
        )
    }

    /** [marks] as a JSON array literal, for either entry point above. */
    private fun marksJson(marks: List<String>): String =
        marks.joinToString(separator = ",", prefix = "[", postfix = "]") { quoted(it) }

    private fun quoted(text: String): String = JSONObject.quote(text).escapeScript()

    /**
     * A stored anchor as the page wants it, or the literal `null`.
     *
     * `null` rather than `{}`: the page tests it for truthiness, and an empty
     * object would send it looking for a quote of nothing.
     */
    private fun refJson(ref: MdAnchorRef): String {
        if (ref.isBlank) return "null"
        val json = JSONObject()
        ref.selector?.let { json.put("selector", it) }
        json.put("before", ref.before.orEmpty())
        json.put("highlight", ref.highlight.orEmpty())
        json.put("after", ref.after.orEmpty())
        return json.toString().escapeScript()
    }

    private fun String.escapeScript(): String =
        replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

    /**
     * Repaints the page in [theme], without reloading it.
     *
     * The page colours are custom properties and the yellow highlight rule is
     * rewritten alongside them: a chapter is a single page, so reloading to
     * change the paper put the reader back at its top.
     */
    fun applyTheme(theme: ReaderTheme) {
        val p = mdPalette(theme)
        view.setBackgroundColor(AndroidColor.parseColor(p.background))
        val json = buildString {
            append("{")
            append("\"bg\":\"${p.background}\",")
            append("\"fg\":\"${p.foreground}\",")
            append("\"surface\":\"${p.surface}\",")
            append("\"border\":\"${p.border}\",")
            append("\"link\":\"${p.link}\",")
            append("\"markBg\":\"${p.markBackground}\",")
            append("\"markFg\":\"${p.markForeground}\",")
            append("\"markRule\":\"${mdHighlightCss(theme)}\",")
            append("\"dark\":${p.dark}")
            append("}")
        }
        view.evaluateJavascript(
            "if (window.MD_APPLY_THEME) { window.MD_APPLY_THEME($json) }" +
                " else { window.MD_THEME_PENDING = $json }",
            null,
        )
    }

    /** Applies a new image dim factor without reloading the page. */
    fun applyImageDim(factor: Float) {
        view.evaluateJavascript(
            "document.documentElement.style.setProperty('--md-image-dim', '${imageDimCss(factor)}')",
            null,
        )
    }

    /** How the image dim arrives in the page: a CSS filter, or none. */
    private fun imageDimCss(factor: Float): String {
        val clamped = factor.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
        return if (clamped >= NightImageDim.FULL_BRIGHTNESS_EPSILON) "none"
        else "brightness(${"%.2f".format(java.util.Locale.ROOT, clamped)})"
    }

    /** The CSS `font-family` value for the face the reader chose. */
    private fun fontFamilyCss(t: MdTypography): String =
        t.fontFamily?.let { "\"$it\", -webkit-system-font, sans-serif" } ?: "-webkit-system-font, sans-serif"

    private fun buildCss(t: MdTypography, theme: ReaderTheme, imageDim: Float = 1f): String {
        val p = mdPalette(theme)
        val faces = t.fontFaces.joinToString("\n") { face ->
            "@font-face { font-family: '${face.family}'; src: url('${face.url}'); " +
                "font-style: ${if (face.italic) "italic" else "normal"}; " +
                "font-weight: ${face.weightMin} ${face.weightMax}; }"
        }
        // Every value the appearance sheet can change is a custom property, so
        // applyTypography() and applyTheme() can rewrite it on the live document.
        // The defaults here are the ones the page is first drawn with.
        val vars = buildString {
            append("--md-bg:${p.background};")
            append("--md-fg:${p.foreground};")
            append("--md-surface:${p.surface};")
            append("--md-border:${p.border};")
            append("--md-link:${p.link};")
            append("--md-mark-bg:${p.markBackground};")
            append("--md-mark-fg:${p.markForeground};")
            append("--md-font:${t.fontPx}px;")
            append("--md-line:${t.lineHeight};")
            append("--md-pad-x:${t.padHorizontalDp}px;")
            append("--md-pad-bottom:${t.padBottomDp}px;")
            append("--md-align:${t.textAlign};")
            append("--md-weight:${t.fontWeight ?: 400};")
            append("--md-letter:${t.letterSpacingEm ?: 0.0}em;")
            append("--md-word:${t.wordSpacingEm ?: 0.0}em;")
            append("--md-para:${t.paragraphSpacingEm ?: 0.0}em;")
            append("--md-hyphens:${t.hyphens ?: "manual"};")
            // 2 em is one full-width character pair: the indent Chinese prose
            // opens with, and nothing a Western paragraph would want.
            append("--md-indent:${if (t.paragraphIndent) "2em" else "0"};")
            append("--md-pre-wrap:${if (t.wrapCode) "pre-wrap" else "pre"};")
            append("--md-h1:${if (t.hideChapterTitle) "none" else "block"};")
            append("--md-font-family:${fontFamilyCss(t)};")
            append("--md-image-dim:${imageDimCss(imageDim)};")
        }
        return """
        $faces
        :root { color-scheme: ${if (p.dark) "dark" else "light"}; $vars }
        body {
            margin: 0 var(--md-pad-x) var(--md-pad-bottom);
            font-size: var(--md-font); line-height: var(--md-line);
            text-align: var(--md-align); font-weight: var(--md-weight);
            letter-spacing: var(--md-letter); word-spacing: var(--md-word);
            hyphens: var(--md-hyphens);
            font-family: var(--md-font-family);
            background:var(--md-bg); color:var(--md-fg);
            word-break: break-word;
        }
        /* Only the page's own paragraphs: a quoted block and a list item keep
           their own shape, and indenting inside them reads as a mistake. */
        #md-content > p { text-indent: var(--md-indent); }
        #md-content > h1:first-child { display: var(--md-h1, block); }
        p { margin: 0 0 var(--md-para); }
        h1,h2,h3,h4 { line-height:1.3; margin:1.2em 0 .6em; }
        pre {
            background:var(--md-surface);
            padding:12px; border-radius:8px; overflow-x:auto;
            white-space:var(--md-pre-wrap); overflow-wrap:anywhere;
            font-family: ui-monospace, monospace; font-size:calc(var(--md-font) - 2px);
        }
        code { font-family: ui-monospace, monospace; }
        :not(pre) > code {
            background:var(--md-surface);
            padding:1px 4px; border-radius:4px;
        }
        table { border-collapse: collapse; width:100%; margin:1em 0; }
        th,td { border:1px solid var(--md-border); padding:6px 8px; }
        .math-block { display:block; overflow-x:auto; }
        ::highlight(md-green) { background-color:#bde8ad; color:#182111; }
        ::highlight(md-blue) { background-color:#b6dbf9; color:#142539; }
        ::highlight(md-pink) { background-color:#ffc9e3; color:#3e122f; }
        ::highlight(md-purple) { background-color:#dbc8fa; color:#241141; }
        ::highlight(md-orange) { background-color:#ffd4a0; color:#392210; }
        /* The sentence being read: a tint that reads on both themes, and an
           underline so it is not mistaken for a mark the reader made. */
        ::highlight(md-speech) { background-color:rgba(120,160,255,.32); text-decoration:underline; }
        img { max-width:100%; height:auto; }
        img:not(svg img), video:not(svg video), svg:not(svg svg) { filter: var(--md-image-dim, none); }
        a { color:var(--md-link); }
        .mermaid { text-align:center; margin:1em 0; overflow-x:auto; }
        /* A diagram is drawn at its own size and scrolled, never squeezed to the
           width of a phone: the text inside it shrinks faster than the picture. */
        .mermaid svg { max-width:none !important; }
        mark.md-mark {
            background:var(--md-mark-bg); color:var(--md-mark-fg);
            padding:1px 0; border-radius:2px;
        }
        """.trimIndent()
    }

    companion object {
        private const val HOST = "md-reader.invalid"
        private const val ORIGIN = "https://$HOST"
        private val rendererFiles = setOf("mermaid.min.js", "katex.min.js", "highlight.min.js",
            "katex.min.css", "highlight-light.min.css", "highlight-dark.min.css")
        private val fontName = Regex("fonts/KaTeX_[A-Za-z0-9-]+[.]woff2")
        private val bundledFontName = Regex("(Literata|Literata-Italic|Vollkorn|Vollkorn-Italic|AtkinsonHyperlegible-Regular|AtkinsonHyperlegible-Italic|AtkinsonHyperlegible-Bold|Inter|Inter-Italic)[.]ttf")
        private val imageName = Regex("[a-fA-F0-9]{12,64}[.](png|jpe?g|gif|svg|webp|bmp)", RegexOption.IGNORE_CASE)

        private const val RENDER_JS = """
            <script>
            window.MD_RENDERED = (async function () {
                document.querySelectorAll('.math-block, .math-inline').forEach(function (el) {
                    if (window.katex) katex.render(el.textContent, el, {
                        displayMode: el.classList.contains('math-block'), throwOnError: false, trust: false
                    });
                });
                if (window.hljs) document.querySelectorAll('pre code:not(.language-mermaid)').forEach(function (el) {
                    if (Array.from(el.classList).some(function (name) {
                        return name.indexOf('language-') === 0 && hljs.getLanguage(name.substring(9));
                    })) hljs.highlightElement(el);
                });
                if (!window.mermaid) return;
                mermaid.initialize({ startOnLoad: false, securityLevel: 'strict', htmlLabels: true, suppressErrorRendering: true });
                var diagrams = Array.from(document.querySelectorAll('.mermaid, pre > code.language-mermaid'));
                for (var index = 0; index < diagrams.length; index++) {
                    var source = diagrams[index];
                    try {
                        var result = await mermaid.render('md-diagram-' + index, source.textContent);
                        var diagram = document.createElement('div');
                        diagram.className = 'mermaid';
                        diagram.innerHTML = result.svg;
                        // Draw it at the size it was laid out for rather than the width of
                        // a phone, and let the reader scroll a wide one sideways: text
                        // inside a diagram shrinks faster than the picture does.
                        var drawn = diagram.querySelector('svg');
                        if (drawn && drawn.viewBox && drawn.viewBox.baseVal && drawn.viewBox.baseVal.width > 0) {
                            drawn.style.width = drawn.viewBox.baseVal.width + 'px';
                            drawn.style.height = 'auto';
                            drawn.style.maxWidth = 'none';
                        }
                        var original = source.matches('code') ? source.parentElement : source;
                        var sourceDetails = document.createElement('details');
                        var sourceLabel = document.createElement('summary');
                        sourceLabel.textContent = window.MD_SOURCE_LABEL || 'Source code';
                        sourceDetails.appendChild(sourceLabel);
                        original.before(diagram, sourceDetails);
                        sourceDetails.appendChild(original);
                        original.classList.remove('mermaid');
                    } catch (error) {
                        // Keep an unsupported diagram readable and selectable.
                    }
                }
            })();
            </script>
        """

        /**
         * Draws saved highlights over the text, and can do it again in place.
         *
         * `window.MD_APPLY_MARKS` unwraps whatever is painted before painting
         * again, so calling it twice is the same as calling it once — which is
         * what lets the same function serve the first render and every later
         * edit. The scroll offset is held across the DOM edits because
         * replacing text nodes reflows the page, and a highlight added while
         * reading must not move the reader.
         *
         * A call that arrives before this script has parsed leaves its phrases
         * in `MD_MARKS_PENDING`; the page then paints them instead of the set
         * it was loaded with.
         */
        private const val MARKS_JS = """
            <script>
            (function () {
                function unwrap() {
                    var marks = document.querySelectorAll('mark.md-mark');
                    if (!marks.length) return;
                    marks.forEach(function (m) {
                        var parent = m.parentNode;
                        while (m.firstChild) parent.insertBefore(m.firstChild, m);
                        parent.removeChild(m);
                    });
                    document.body.normalize();
                }
                function paint(phrases) {
                    phrases.forEach(function (phrase) {
                        if (!phrase || phrase.length < 2) return;
                        var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
                        var nodes = [], n;
                        while ((n = walker.nextNode())) nodes.push(n);
                        nodes.forEach(function (node) {
                            // Scripts and stylesheets are text nodes in the body
                            // too. Wrapping a phrase inside one would rewrite the
                            // page's own code, so only rendered text is painted.
                            var parent = node.parentElement;
                            if (!parent) return;
                            if (parent.closest('script, style, noscript, mark.md-mark')) return;
                            var text = node.nodeValue;
                            var idx = text.indexOf(phrase);
                            if (idx < 0) return;
                            var mark = document.createElement('mark');
                            mark.className = 'md-mark';
                            var before = document.createTextNode(text.slice(0, idx));
                            var hit = document.createTextNode(phrase);
                            var after = document.createTextNode(text.slice(idx + phrase.length));
                            mark.appendChild(hit);
                            node.parentNode.insertBefore(before, node);
                            node.parentNode.insertBefore(mark, node);
                            node.parentNode.insertBefore(after, node);
                            node.parentNode.removeChild(node);
                        });
                    });
                }
                window.MD_APPLY_MARKS = function (phrases) {
                    var y = window.scrollY;
                    unwrap();
                    paint(phrases || []);
                    window.scrollTo(0, y);
                };
                /**
                 * Brings a passage into view, centred, without reloading.
                 *
                 * The mark is painted first so the reader can see what they
                 * jumped to: a page that scrolled to a paragraph and left it
                 * looking like every other paragraph reads as a bug.
                 */
                window.MD_SCROLL_TO_TEXT = function (phrase) {
                    if (!phrase) return false;
                    var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
                    var n;
                    while ((n = walker.nextNode())) {
                        var parent = n.parentElement;
                        if (!parent) continue;
                        if (parent.closest('script, style, noscript')) continue;
                        var idx = n.nodeValue.indexOf(phrase);
                        if (idx < 0) continue;
                        var rect = null;
                        try {
                            var range = document.createRange();
                            range.setStart(n, idx);
                            range.setEnd(n, idx + phrase.length);
                            rect = range.getBoundingClientRect();
                        } catch (e) {
                            rect = null;
                        }
                        // Text inside a collapsed <details>, a display:none block
                        // or a not-yet-laid-out page measures as an empty box at
                        // the origin. Scrolling to that would jump the reader to
                        // the top of the chapter, which is worse than not moving:
                        // fall back to the paragraph, and give up if that is
                        // empty too.
                        if (!rect || (!rect.height && !rect.width)) {
                            rect = parent.getBoundingClientRect();
                        }
                        if (!rect || (!rect.height && !rect.width)) continue;
                        var target = window.scrollY + rect.top - (window.innerHeight - rect.height) / 2;
                        window.scrollTo(0, Math.max(0, target));
                        return true;
                    }
                    return false;
                };
                window.MD_MARKS_READY = true;
                var pending = window.MD_MARKS_PENDING;
                window.MD_MARKS_PENDING = null;
                window.MD_APPLY_MARKS(pending || window.MD_MARKS || []);
                var jump = window.MD_SCROLL_PENDING;
                window.MD_SCROLL_PENDING = null;
                if (jump) {
                    // A jump measured before the page has been laid out lands
                    // nowhere: rect.top is zero for everything still unflowed.
                    // One frame later the text has a place to scroll to.
                    requestAnimationFrame(function () { window.MD_SCROLL_TO_TEXT(jump); });
                }
            })();
            </script>
        """

        /**
         * Rewrites the page's sizing without touching its content.
         *
         * Every value the appearance sheet changes is a custom property, so
         * setting it here re-lays out the text the reader is already looking
         * at. The scroll offset is held across that reflow: making the text
         * larger moves everything below the reader, and a jump to the top
         * would lose their place just as a reload did.
         */
        private const val TYPOGRAPHY_JS = """
            <script>
            (function () {
                function set(name, value) {
                    document.documentElement.style.setProperty(name, value);
                }
                window.MD_APPLY_TYPE = function (t) {
                    var y = window.scrollY;
                    set('--md-font', t.font + 'px');
                    set('--md-line', String(t.line));
                    set('--md-pad-x', t.x + 'px');
                    set('--md-pad-bottom', t.bottom + 'px');
                    set('--md-align', t.align);
                    set('--md-weight', t.weight ? String(t.weight) : '400');
                    set('--md-letter', (t.letter || 0) + 'em');
                    set('--md-word', (t.word || 0) + 'em');
                    set('--md-para', (t.para || 0) + 'em');
                    set('--md-hyphens', t.hyphens || 'manual');
                    set('--md-indent', t.indent || '0');
                    set('--md-pre-wrap', t.pre || 'pre');
                    set('--md-h1', t.h1 || 'block');
                    set('--md-font-family', t.family);
                    window.scrollTo(0, y);
                };
                var pending = window.MD_TYPE_PENDING;
                window.MD_TYPE_PENDING = null;
                if (pending) window.MD_APPLY_TYPE(pending);
            })();
            </script>
        """

        /**
         * Repaints the page in another theme without touching its content.
         *
         * The page colours are custom properties; the yellow highlight rule is
         * literal so older WebViews paint it. The scroll offset is held across
         * the repaint so a reader who picks a dark page at midnight keeps the
         * paragraph they were on. `color-scheme` travels with them, or the form
         * controls and scrollbars inside a chapter would stay on the old side
         * of the divide.
         */
        private const val THEME_JS = """
            <script>
            (function () {
                function paint(t) {
                    var s = document.documentElement.style;
                    s.setProperty('--md-bg', t.bg);
                    s.setProperty('--md-fg', t.fg);
                    s.setProperty('--md-surface', t.surface);
                    s.setProperty('--md-border', t.border);
                    s.setProperty('--md-link', t.link);
                    s.setProperty('--md-mark-bg', t.markBg);
                    s.setProperty('--md-mark-fg', t.markFg);
                    var mark = document.getElementById('md-mark-rule');
                    if (mark && t.markRule) mark.textContent = t.markRule;
                    s.colorScheme = t.dark ? 'dark' : 'light';
                    var hl = document.getElementById('md-hl-theme');
                    if (hl) hl.href = '/renderer/highlight-' + (t.dark ? 'dark' : 'light') + '.min.css';
                }
                window.MD_APPLY_THEME = function (t) {
                    var y = window.scrollY;
                    paint(t);
                    window.scrollTo(0, y);
                };
                var pending = window.MD_THEME_PENDING;
                window.MD_THEME_PENDING = null;
                if (pending) window.MD_APPLY_THEME(pending);
            })();
            </script>
        """

        internal const val LOCATION_JS = """
            <script>
            (function () {
                var root = document.getElementById('md-content');
                function send(data) {
                    if (!window.MdReader) return;
                    data.token = window.MD_TOKEN;
                    window.MdReader.postMessage(JSON.stringify(data));
                }
                function textNodes() {
                    var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
                    var nodes = [], node;
                    while ((node = walker.nextNode())) {
                        if (!node.parentElement.closest('.katex-mathml, svg style, svg defs')) nodes.push(node);
                    }
                    return nodes;
                }
                function blocks() {
                    return Array.from(root.querySelectorAll('h1,h2,h3,h4,h5,h6,p,li,pre,table,details,.mermaid,.math-block'))
                        .filter(function (el) { return !el.closest('svg'); });
                }
                /*
                 * Where a mark sits, in words.
                 *
                 * The anchor is a character offset into this rendered chapter,
                 * and a re-render moves it. The block plus the words on either
                 * side of the passage is what finds it again afterwards, and it
                 * is the same four things the EPUB reader keeps
                 * (ExactLocatorAnchor, reader/progress). See ADR 83.
                 */
                var BLOCK_TAGS = {h1:1,h2:1,h3:1,h4:1,h5:1,h6:1,p:1,li:1,pre:1,table:1,details:1};
                function isBlock(el) {
                    if (!el || el.nodeType !== 1) return false;
                    return BLOCK_TAGS[el.localName] === 1 ||
                        el.classList.contains('mermaid') || el.classList.contains('math-block');
                }
                function escapeSelector(value) {
                    return window.CSS && CSS.escape
                        ? CSS.escape(value)
                        : value.replace(/[^a-zA-Z0-9_-]/g, function (ch) { return '\\' + ch; });
                }
                // A block's address, built the way the EPUB reader builds one:
                // an id when it is unique, otherwise a positional chain. The
                // chain survives a re-render because the Markdown renderer emits
                // the same elements in the same order for the same source.
                function selectorOf(element) {
                    if (element.id) {
                        var byId = '#' + escapeSelector(element.id);
                        if (document.querySelectorAll(byId).length === 1) return byId;
                    }
                    var parts = [], current = element;
                    while (current && current !== document.body) {
                        var part = current.localName;
                        if (!part) break;
                        var index = 1, sibling = current;
                        while ((sibling = sibling.previousElementSibling)) {
                            if (sibling.localName === current.localName) index++;
                        }
                        parts.unshift(part + ':nth-of-type(' + index + ')');
                        current = current.parentElement;
                    }
                    return 'body' + (parts.length ? ' > ' + parts.join(' > ') : '');
                }
                function blockOf(node) {
                    var element = node && node.nodeType === 1 ? node : (node ? node.parentElement : null);
                    while (element && element !== root && !isBlock(element)) element = element.parentElement;
                    return element && element !== root ? element : null;
                }
                // The block a selection starts in, and the words around it. A
                // selection that runs across blocks keeps only the start block's
                // context; the offset then misses and the quote is not found, so
                // the reader falls back to searching for the passage itself.
                function contextOf(range) {
                    var block = blockOf(range.startContainer);
                    if (!block) return null;
                    var before = document.createRange();
                    before.selectNodeContents(block);
                    before.setEnd(range.startContainer, range.startOffset);
                    var after = document.createRange();
                    after.selectNodeContents(block);
                    after.setStart(range.endContainer, range.endOffset);
                    return {
                        selector: selectorOf(block),
                        before: Array.from(before.toString()).slice(-32).join(''),
                        highlight: Array.from(range.toString()).slice(0, 64).join(''),
                        after: Array.from(after.toString()).slice(0, 32).join('')
                    };
                }
                // The same for a place in a block, at [fraction] down it. A
                // position has no selection to quote, so it quotes the words
                // that sit there.
                function contextAt(block, fraction) {
                    var cps = Array.from(block.textContent || '');
                    if (!cps.length) return null;
                    var at = Math.max(0, Math.min(cps.length - 1, Math.round(cps.length * fraction)));
                    var start = Math.max(0, at - 16), end = Math.min(cps.length, start + 64);
                    return {
                        selector: selectorOf(block),
                        before: cps.slice(Math.max(0, start - 32), start).join(''),
                        highlight: cps.slice(start, end).join(''),
                        after: cps.slice(end, end + 32).join('')
                    };
                }
                function rangeAt(anchor) {
                    var match = /^r:(\d+):(\d+)$/.exec(anchor);
                    if (!match) return null;
                    var start = Number(match[1]), end = Number(match[2]), cursor = 0, range = null;
                    if (start >= end) return null;
                    for (var node of textNodes()) {
                        var next = cursor + node.length;
                        if (!range && start < next) {
                            range = document.createRange();
                            range.setStart(node, start - cursor);
                        }
                        if (range && end <= next) {
                            range.setEnd(node, end - cursor);
                            return range;
                        }
                        cursor = next;
                    }
                    return null;
                }
                function squash(text) { return (text || '').replace(/\s+/g, ''); }
                function nearby(text) {
                    var needle = squash(text).toLocaleLowerCase();
                    if (!needle) return null;
                    var raw = '', nodes = textNodes();
                    for (var node of nodes) raw += node.nodeValue;
                    var haystack = [], index = [];
                    for (var i = 0; i < raw.length; i++) {
                        var ch = raw.charAt(i);
                        if (/\s/.test(ch)) continue;
                        haystack.push(ch.toLocaleLowerCase());
                        index.push(i);
                    }
                    var at = haystack.join('').indexOf(needle);
                    if (at < 0) return null;
                    return rangeAt('r:' + index[at] + ':' + (index[at + needle.length - 1] + 1));
                }
                /*
                 * The nth time [text] appears in the chapter, 0 being the first.
                 *
                 * A word usually appears more than once, and a search result list
                 * that names the second one has to arrive at the second one.
                 * Stepping by one character rather than by the word's length keeps
                 * this counting the same way the search itself counts, overlaps
                 * and all.
                 */
                function nearbyAt(text, occurrence) {
                    if (!text) return null;
                    var raw = '', nodes = textNodes();
                    for (var node of nodes) raw += node.nodeValue;
                    var haystack = raw.toLocaleLowerCase(), needle = text.toLocaleLowerCase();
                    var index = -1, from = 0;
                    for (var i = 0; i <= (occurrence || 0); i++) {
                        index = haystack.indexOf(needle, from);
                        if (index < 0) return null;
                        from = index + 1;
                    }
                    return rangeAt('r:' + index + ':' + (index + text.length));
                }
                /*
                 * Finds a passage by the words around it, inside its block.
                 *
                 * The same three steps the EPUB reader takes
                 * (ExactLocatorAnchor.verificationScript): query the block,
                 * indexOf the quote, then map the character offset back onto
                 * text nodes. It returns a Range rather than a yes/no because a
                 * highlight has to be painted and a position scrolled to, which
                 * a boolean cannot do — that is why this is written here instead
                 * of calling upstream's verify(). See ADR 83.
                 */
                function rangeIn(block, startOffset, endOffset) {
                    var walker = document.createTreeWalker(block, NodeFilter.SHOW_TEXT);
                    var node, consumed = 0, startNode = null, endNode = null;
                    var startIn = 0, endIn = 0;
                    while ((node = walker.nextNode())) {
                        var next = consumed + node.data.length;
                        if (!startNode && startOffset >= consumed && startOffset <= next) {
                            startNode = node;
                            startIn = startOffset - consumed;
                        }
                        if (startNode && endOffset >= consumed && endOffset <= next) {
                            endNode = node;
                            endIn = endOffset - consumed;
                            break;
                        }
                        consumed = next;
                    }
                    if (!startNode || !endNode) return null;
                    var range = document.createRange();
                    range.setStart(startNode, startIn);
                    range.setEnd(endNode, endIn);
                    return range;
                }
                function quoteAt(selector, before, highlight, after) {
                    if (!selector || !highlight) return null;
                    var block = null;
                    try { block = document.querySelector(selector); } catch (e) { return null; }
                    if (!block) return null;
                    var text = block.textContent || '';
                    var start = -1, length = highlight.length;
                    // The context first: a passage that appears twice in one
                    // block is only told apart by the words beside it.
                    var at = text.indexOf((before || '') + highlight + (after || ''));
                    if (at >= 0) {
                        start = at + (before || '').length;
                    } else {
                        // The block's own text may have changed slightly, so the
                        // words before and after no longer join up. The passage
                        // alone is still worth a try; `nearby` is the last resort.
                        start = text.indexOf(highlight);
                        if (start < 0) return null;
                    }
                    return rangeIn(block, start, start + length);
                }
                /*
                 * The range a mark stands for, in order of how sure each answer is.
                 *
                 * The offset is tried first but has to prove itself: after a
                 * re-render it still resolves — to whatever text now happens to
                 * sit there — so a range that does not read as the stored passage
                 * is a miss, not an answer. That check is the whole reason the
                 * quote is worth storing.
                 */
                function rangeFor(anchor, selector, before, highlight, after, exactOnly) {
                    var range = rangeAt(anchor);
                    if (range) {
                        var seen = squash(range.toString());
                        if (!highlight || seen === squash(highlight)) return range;
                    }
                    if (selector && highlight) {
                        var quoted = quoteAt(selector, before, highlight, after);
                        if (quoted) return quoted;
                    }
                    // A synced-in mark has to sit where its own anchor or quoted
                    // block says: searching the whole chapter would paint it
                    // over the same words somewhere else.
                    return exactOnly ? null : nearby(highlight);
                }
                function reveal(rect) {
                    if (!rect || (!rect.height && !rect.width)) return false;
                    window.scrollTo(0, window.scrollY + rect.top - 20);
                    return true;
                }
                window.MD_FIND = function (text, occurrence) {
                    var range = nearbyAt(text, occurrence);
                    return range ? reveal(range.getBoundingClientRect()) : false;
                };
                window.MD_GO = function (anchor, ref, exactOnly) {
                    // The words first when there are any: they survive the
                    // re-render that moves every offset in the chapter. A mark
                    // made before they were stored has none, and falls through
                    // to exactly the old behaviour.
                    function byQuote() {
                        return ref && ref.selector && ref.highlight
                            ? quoteAt(ref.selector, ref.before, ref.highlight, ref.after)
                            : null;
                    }
                    if (anchor.indexOf('h:') === 0) {
                        var heading;
                        try { heading = document.getElementById(decodeURIComponent(anchor.slice(2))); } catch (e) {}
                        return heading ? reveal(heading.getBoundingClientRect()) : false;
                    }
                    if (anchor.indexOf('b:') === 0) {
                        var quoted = byQuote();
                        if (quoted) return reveal(quoted.getBoundingClientRect());
                        if (exactOnly) return false;
                        var parts = anchor.split(':'), block = blocks()[Number(parts[1])];
                        if (!block) return false;
                        var rect = block.getBoundingClientRect();
                        window.scrollTo(0, window.scrollY + rect.top + rect.height * Number(parts[2]));
                        return true;
                    }
                    var range = rangeFor(
                        anchor,
                        ref && ref.selector, ref && ref.before, ref && ref.highlight, ref && ref.after,
                        !!exactOnly
                    );
                    if (!range) return false;
                    var element = range.startContainer.parentElement;
                    while (element) {
                        if (element.tagName === 'DETAILS') element.open = true;
                        element = element.parentElement;
                    }
                    return reveal(range.getBoundingClientRect());
                };
                var colors = ['yellow','green','blue','pink','purple','orange'];
                window.MD_APPLY_RANGES = function () {
                    if (!window.Highlight || !window.CSS || !CSS.highlights) return;
                    var highlights = {};
                    colors.forEach(function (color) { highlights[color] = new Highlight(); });
                    (window.MD_RANGES || []).forEach(function (mark) {
                        // Offset, then the words, then a search of the whole
                        // chapter. A mark made before the words were stored has
                        // no selector and starts at the last one, as it always
                        // did.
                        var range = rangeFor(mark.anchor, mark.selector, mark.before, mark.text, mark.after, !!mark.exact);
                        if (range) (highlights[mark.tint.toLowerCase()] || highlights.yellow).add(range);
                    });
                    colors.forEach(function (color) { CSS.highlights.set('md-' + color, highlights[color]); });
                };
                window.MD_SPEAK = function (ref) {
                    if (!window.Highlight || !window.CSS || !CSS.highlights) return false;
                    var range = ref ? rangeFor('', ref.selector, ref.before, ref.highlight, ref.after) : null;
                    if (!range) { CSS.highlights.delete('md-speech'); return false; }
                    var spoken = new Highlight();
                    spoken.add(range);
                    CSS.highlights.set('md-speech', spoken);
                    return true;
                };
                window.MD_SPEAK_CLEAR = function () {
                    if (window.CSS && CSS.highlights) CSS.highlights.delete('md-speech');
                };
                window.MD_SPEAK_VISIBLE = function (ref) {
                    if (!ref) return false;
                    var range = rangeFor('', ref.selector, ref.before, ref.highlight, ref.after);
                    if (!range) return false;
                    try {
                        var rects = range.getClientRects();
                        for (var i = 0; i < rects.length; i++) {
                            var rect = rects[i];
                            if (rect.width > 0 && rect.height > 0 && rect.bottom > 0 &&
                                rect.top < window.innerHeight && rect.right > 0 &&
                                rect.left < window.innerWidth) return true;
                        }
                    } catch (e) {}
                    return false;
                };
                document.addEventListener('selectionchange', function () {
                    var selection = window.getSelection();
                    if (!selection || selection.isCollapsed || !selection.rangeCount) {
                        send({type:'selection',text:''});
                        return;
                    }
                    var range = selection.getRangeAt(0);
                    if (!root.contains(range.commonAncestorContainer)) return;
                    var start, end, offset = 0;
                    for (var node of textNodes()) {
                        if (range.intersectsNode(node)) {
                            if (start === undefined) start = offset + (range.startContainer === node ? range.startOffset : 0);
                            end = offset + (range.endContainer === node ? range.endOffset : node.length);
                        }
                        offset += node.length;
                    }
                    var rect = range.getBoundingClientRect();
                    if (start !== undefined) {
                        var message = {
                            type:'selection',text:selection.toString().slice(0, 20000),
                            anchor:'r:' + start + ':' + end,
                            x:rect.left + rect.width / 2,y:rect.bottom
                        };
                        var context = contextOf(range);
                        if (context) {
                            message.selector = context.selector;
                            message.before = context.before;
                            message.highlight = context.highlight;
                            message.after = context.after;
                        }
                        send(message);
                    }
                });
                root.addEventListener('click', function (event) {
                    // A picture opens full screen, the way the EPUB reader's do; it is
                    // checked first because a caption often wraps the image in a link.
                    var picture = event.target.closest('img');
                    if (picture) {
                        event.preventDefault();
                        send({type:'image', src: picture.getAttribute('src') || '', alt: picture.getAttribute('alt') || ''});
                        return;
                    }
                    var link = event.target.closest('a[href]');
                    if (!link) {
                        // A tap on the text shows or hides the bars, the way the EPUB
                        // reader does. A tap that only cleared a selection is not one.
                        if (!String(window.getSelection()).trim()) send({type:'tap'});
                        return;
                    }
                    var href = link.getAttribute('href');
                    if (href.indexOf('md://') === 0) {
                        event.preventDefault();
                        send({type:'link',target:href.slice(5)});
                    } else if (href.indexOf('#') === 0) {
                        event.preventDefault();
                        window.MD_GO('h:' + href.slice(1));
                    }
                });
                /*
                 * A sideways drag asks for the chapter beside this one.
                 *
                 * The page is one long scrolling document, so up and down
                 * belongs to the scroll and only a clearly sideways drag is
                 * taken. A finger laid on a code block, a table or a diagram
                 * is moving that thing sideways and not the book, and a drag
                 * while a selection is up is finishing that selection. What
                 * is sent is only the direction: the chapter it lands on, and
                 * how it gets there, are the reader's business.
                 */
                // CSS pixels, and the page is drawn at width=device-width, so
                // these are the dp the rest of the reader thinks in. The window
                // is wide because a slow, deliberate swipe is still a swipe;
                // what a drag that took its time usually was is a long press
                // that started selecting, and a selection says so either end.
                var SWIPE_MIN = 56, SWIPE_SLOP = 56, SWIPE_MS = 1500;
                var swipeFrom = null;
                function selecting() {
                    var selection = window.getSelection();
                    return !!(selection && !selection.isCollapsed);
                }
                document.addEventListener('touchstart', function (event) {
                    swipeFrom = null;
                    if (event.touches.length !== 1) return;
                    if (selecting()) return;
                    var target = event.target;
                    if (target && target.closest && target.closest('pre,table,.math-block,.mermaid')) return;
                    var touch = event.touches[0];
                    swipeFrom = {x: touch.clientX, y: touch.clientY, at: Date.now()};
                }, {passive: true});
                document.addEventListener('touchcancel', function () { swipeFrom = null; }, {passive: true});
                document.addEventListener('touchend', function (event) {
                    var began = swipeFrom;
                    swipeFrom = null;
                    if (!began || event.changedTouches.length !== 1) return;
                    if (Date.now() - began.at > SWIPE_MS) return;
                    if (selecting()) return;
                    var touch = event.changedTouches[0];
                    var dx = touch.clientX - began.x, dy = touch.clientY - began.y;
                    if (Math.abs(dx) < SWIPE_MIN || Math.abs(dy) > SWIPE_SLOP) return;
                    if (Math.abs(dx) < Math.abs(dy) * 1.5) return;
                    send({type: 'swipe', forward: dx < 0});
                }, {passive: true});
                window.MD_SCROLL_TO = function (fraction) {
                    var max = document.documentElement.scrollHeight - window.innerHeight;
                    if (max > 0) window.scrollTo(0, Math.max(0, Math.min(1, fraction)) * max);
                };
                var ready = false;
                window.MD_REPORT = function () {
                    if (!ready) return;
                    var candidates = blocks(), index = candidates.findIndex(function (el) {
                        return el.getBoundingClientRect().bottom > 1;
                    });
                    var block = candidates[index] || root;
                    var rect = block.getBoundingClientRect();
                    var offset = rect.height > 0 ? Math.max(0, Math.min(1, -rect.top / rect.height)) : 0;
                    var max = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
                    var message = {
                        type:'position',anchor:'b:' + Math.max(index,0) + ':' + offset.toFixed(6),
                        fraction: max > 0 ? Math.min(1, window.scrollY / max) : 0
                    };
                    // Where the reader is, in words, so a re-rendered chapter
                    // still opens here. No block means the position is the top
                    // of the chapter, which the offset already says.
                    var context = block === root ? null : contextAt(block, offset);
                    if (context) {
                        message.selector = context.selector;
                        message.before = context.before;
                        message.highlight = context.highlight;
                        message.after = context.after;
                    }
                    send(message);
                };
                var scrollTimer = 0;
                window.addEventListener('scroll', function () {
                    clearTimeout(scrollTimer);
                    scrollTimer = setTimeout(window.MD_REPORT, 180);
                }, {passive:true});
                root.addEventListener('pointerdown', function () { window.MD_AUTO_SPEED = 0; }, {passive:true});
                var last = 0, remainder = 0;
                function auto(time) {
                    if (window.MD_AUTO_SPEED && last) {
                        remainder += Math.min(50,time-last) * window.MD_AUTO_SPEED / 1000;
                        var delta = Math.floor(remainder);
                        if (delta > 0) {
                            window.scrollBy(0,delta);
                            remainder -= delta;
                        }
                    }
                    last = time;
                    requestAnimationFrame(auto);
                }
                requestAnimationFrame(auto);
                Promise.resolve(window.MD_RENDERED).catch(function () {}).then(function () {
                    window.MD_APPLY_RANGES();
                    requestAnimationFrame(function () {
                        if (window.MD_JUMP) {
                            var landed = window.MD_GO(window.MD_JUMP, window.MD_JUMP_REF, !!window.MD_JUMP_EXACT);
                            if (!landed) {
                                if (window.MD_JUMP_EXACT) {
                                    window.MdReader.postMessage(JSON.stringify({
                                        token: window.MD_TOKEN, type: 'relocation'
                                    }));
                                } else if (typeof window.MD_RESUME_FRACTION === 'number') {
                                    window.MD_SCROLL_TO(window.MD_RESUME_FRACTION);
                                } else {
                                    window.MD_FIND(window.MD_SCROLL_PENDING, window.MD_SCROLL_PENDING_AT);
                                }
                            }
                        } else if (typeof window.MD_RESUME_FRACTION === 'number') {
                            window.MD_SCROLL_TO(window.MD_RESUME_FRACTION);
                        }
                        // The voice may have moved on before the page was
                        // laid out; what was handed over is the last thing it
                        // said, so this is the sentence to tint.
                        if (window.MD_SPEAK_PENDING) window.MD_SPEAK(window.MD_SPEAK_PENDING);
                        ready = true;
                        window.MD_REPORT();
                    });
                });
            })();
            </script>
        """
    }
}

/** Suspends until the page says whether [ref] is on screen. */
internal suspend fun MdWebView.spokenVisibleAwait(ref: MdAnchorRef): Boolean =
    suspendCancellableCoroutine { cont -> spokenVisible(ref) { if (cont.isActive) cont.resume(it) } }
