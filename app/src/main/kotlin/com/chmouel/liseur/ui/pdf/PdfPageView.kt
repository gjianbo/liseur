// FORK(gjianbo/liseur): page surface for the native PDF reader.
package com.chmouel.liseur.ui.pdf

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.content.PdfPageGotoLinkContent
import android.graphics.pdf.content.PdfPageLinkContent
import android.graphics.pdf.content.PdfPageTextContent
import android.graphics.pdf.models.selection.SelectionBoundary
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import com.chmouel.liseur.data.markdown.MdLanguage
import com.chmouel.liseur.data.pdf.PdfAnnotationEntity
import com.chmouel.liseur.data.pdf.PdfAnnotationRepository
import com.chmouel.liseur.data.pdf.PdfRectsCodec
import com.chmouel.liseur.data.settings.PdfCropInsets
import com.chmouel.liseur.data.settings.PdfCropMode
import com.chmouel.liseur.data.settings.PdfTone
import com.chmouel.liseur.data.settings.PdfZoom
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Renders one PDF page at a time into a viewport-sized bitmap and owns zoom,
 * pan, page-turn gestures, text selection handles, annotations and links.
 *
 * All renderer access is posted to [PdfDocumentSession]; this view's own state
 * lives on the UI thread.
 */
class PdfPageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    interface Listener {
        fun onPageRequested(page: Int)
        fun onPageRendered(page: Int, offsetFraction: Float)
        fun onViewportMoved(page: Int, offsetFraction: Float)
        fun onPageError()
        fun onSelectionChanged(state: PdfSelectionState?)
        fun onAnnotationTapped(id: Long)
        fun onExternalLink(uri: String)
        fun onToggleChrome()
        fun onSelectionUnavailable(noText: Boolean)
    }

    data class PagePart(val page: Int, val text: String, val rects: List<FloatArray>)

    data class PdfSelectionState(
        val page: Int,
        val parts: List<PagePart>,
        val top: Float,
        val bottom: Float,
        val existing: PdfAnnotationEntity?,
        val revision: Int,
        val autoLookup: Boolean,
    ) {
        val text = parts.joinToString("\n") { it.text }
        val start get() = parts.first()
    }

    private data class GotoLink(val rects: List<RectF>, val page: Int)
    private data class UriLink(val rects: List<RectF>, val uri: String)
    private data class PageInfo(
        val width: Float,
        val height: Float,
        val gotos: List<GotoLink>,
        val uris: List<UriLink>,
        val language: String?,
        val hasText: Boolean,
        val crop: PdfCropRect? = null,
        val cropComputed: Boolean = false,
    )

    var listener: Listener? = null

    var filterMode: Int = 0
        set(value) {
            if (field == value) return
            field = value
            if (value == PdfTone.SMART) {
                if (preview == null && pageReady) scheduleRender(0)
            } else {
                recyclePreview()
            }
            invalidate()
        }

    var annotations: List<PdfAnnotationEntity> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    /** Match rectangles in page points for the current page. */
    var searchMatches: List<RectF> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    private var session: PdfDocumentSession? = null
    private var pageCount = 0
    private var pageIndex = 0
    private var pageW = 0f
    private var pageH = 0f
    private var pageReady = false
    private var pageFailed = false
    private var pageToken = 0
    private var jumpTop: Float? = null
    private var jumpPoint: Float? = null
    private var pendingOffset = 0f
    private var applyPendingOffset = false

    // Margin crop: automatic by default; the kept region is centred when it is smaller than the view.
    var cropMode: Int = PdfCropMode.AUTO
        set(value) {
            val next = PdfCropMode.valid(value)
            if (field == next) return
            field = next
            cropSettingsChanged()
        }

    var cropInsets: PdfCropInsets = PdfCropInsets.ZERO
        set(value) {
            val next = value.sanitized()
            if (field == next) return
            field = next
            cropSettingsChanged()
        }

    private var activeCrop: PdfCropRect = PdfCropRect.FULL
    private val autoCrops = HashMap<Int, PdfCropRect?>()
    private val autoCropPending = HashSet<Int>()

    /** Page zoom from settings: a page opens at this zoom and pinch adjusts from it. */
    var pageZoom: Float = PdfZoom.DEFAULT
        set(value) {
            val next = PdfZoom.valid(value)
            if (field == next) return
            field = next
            if (pageReady && width > 0 && height > 0) {
                val keep = PointF(viewToPageX(width * 0.5f), viewToPageY(height * 0.5f))
                zoom = next
                layoutForPage(anchor = keep)
                invalidate()
                scheduleRender(0)
            } else {
                zoom = next
            }
        }

    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f

    private data class Preview(val bitmap: Bitmap, val images: Path)
    private var preview: Preview? = null
    private var bitmap: Bitmap? = null
    private var bitmapPage = -1
    private var bitmapScale = 0f
    private var bitmapLeftPt = 0f
    private var bitmapTopPt = 0f
    private var bitmapCropLeftPt = 0f
    private var bitmapCropTopPt = 0f
    private var renderToken = 0

    private var gotos: List<GotoLink> = emptyList()
    private var uris: List<UriLink> = emptyList()
    var pageLanguage: String? = null
        private set
    private var pageHasText = false

    // Selection (page coordinates in points).
    private val selecting = androidx.compose.runtime.mutableStateOf(false)
    val hasSelection: Boolean get() = selecting.value
    private var selectionActive = false
    private var selectionRects: List<RectF> = emptyList()
    private var selectionText = ""
    private var selectionStartPoint: PointF? = null
    private var selectionStopPoint: PointF? = null
    private var draggingHandle = 0
    @Volatile private var selectToken = 0
    private var selectedMark: PdfAnnotationEntity? = null
    private var pendingSelection = false
    private var longPress: PointF? = null
    private var dragged = false
    private var automatic = false
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var extending = false
    private var extendSwipe = false
    private var preceding: List<PagePart> = emptyList()

    private var flinging = false
    private val scroller = OverScroller(context)
    private val handleRadiusPx = 12f * resources.displayMetrics.density
    private val handleTouchPx = 28f * resources.displayMetrics.density

    private val bitmapPaint = Paint().apply {
        isFilterBitmap = true
        isAntiAlias = true
    }
    private val overlayPaint = Paint().apply { isAntiAlias = true }
    private val handlePaint = Paint().apply {
        isAntiAlias = true
        color = Color.rgb(0x2B, 0x74, 0xD6)
    }
    private val handleInnerPaint = Paint().apply {
        isAntiAlias = true
        color = Color.WHITE
    }
    private var lastFocusX = 0f
    private var lastFocusY = 0f

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                cancelFling()
                lastFocusX = detector.focusX
                lastFocusY = detector.focusY
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (!pageReady) return false
                val focusX = detector.focusX
                val focusY = detector.focusY
                val next = (zoom * detector.scaleFactor).coerceIn(1f, 5f)
                val factor = next / zoom
                if (factor != 1f) {
                    panX = focusX - (focusX - panX) * factor
                    panY = focusY - (focusY - panY) * factor
                    zoom = next
                }
                panX += focusX - lastFocusX
                panY += focusY - lastFocusY
                lastFocusX = focusX
                lastFocusY = focusY
                clampPan()
                invalidate()
                scheduleRender(160)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                scheduleRender(40)
            }
        },
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                cancelFling()
                extendSwipe = false
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (!pageReady) return false
                if (extending && zoom <= 1.005f && e1 != null) {
                    val distance = e1.x - e2.x
                    extendSwipe = distance > width * 0.25f && distance > abs(e2.y - e1.y) * 1.5f
                }
                panX -= dx
                panY -= dy
                clampPan()
                invalidate()
                scheduleRender(140)
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (!pageReady && !pageFailed) return false
                if ((pageFailed || zoom <= 1.005f) && abs(vx) > abs(vy) * 1.5f && abs(vx) > 900f) {
                    when {
                        extending && vx < 0f -> continueOnNextPage()
                        vx < 0f -> goToPage(pageIndex + 1)
                        else -> goToPage(pageIndex - 1)
                    }
                    return true
                }
                if (pageReady && zoom > 1.005f) {
                    val minX = minOf(0, (width - displayWidth()).toInt())
                    val maxX = maxOf(0, (width - displayWidth()).toInt())
                    val minY = minOf(0, (height - displayHeight()).toInt())
                    val maxY = maxOf(0, (height - displayHeight()).toInt())
                    scroller.fling(panX.toInt(), panY.toInt(), vx.toInt(), vy.toInt(), minX, maxX, minY, maxY)
                    flinging = true
                    postInvalidateOnAnimation()
                    return true
                }
                return false
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                handleTap(e.x, e.y)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!pageReady) return false
                toggleZoom(e.x, e.y)
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (!pageReady) return
                if (extending && !pendingSelection) {
                    extending = false
                    dragSelectionHandle(2, e.x, e.y)
                } else if (!selectionActive) beginSelection(e.x, e.y)
            }
        },
    )

    // ---- public API ----

    fun attach(documentSession: PdfDocumentSession, startPage: Int, startOffset: Float = 0f) {
        if (session !== documentSession) {
            autoCrops.clear()
            autoCropPending.clear()
            activeCrop = PdfCropRect.FULL
        }
        session = documentSession
        pageCount = documentSession.pageCount
        goToPage(startPage.coerceIn(0, maxOf(0, pageCount - 1)), startOffset)
    }

    fun currentPage(): Int = pageIndex

    fun pageCount(): Int = pageCount

    fun currentOffsetFraction(): Float {
        if (pageH <= 0f || pageW <= 0f || scale() <= 0f) return 0f
        return (viewToPageY(0f) / pageH).coerceIn(0f, 1f)
    }

    /** Forget the detected box of the current page and run the detection again. */
    fun redetectCrop() {
        if (!pageReady) return
        autoCrops.remove(pageIndex)
        requestAutoCrop(pageIndex)
    }

    fun goToPage(target: Int, offset: Float? = null, topFraction: Float? = null, topPoint: Float? = null) {
        val s = session ?: return
        if (target !in 0 until pageCount) return
        val hadSelection = hasSelection
        clearSelectionInternal()
        if (hadSelection) listener?.onSelectionChanged(null)
        cancelFling()
        draggingHandle = 0
        zoom = pageZoom
        panX = 0f
        panY = 0f
        recyclePreview()
        jumpTop = topFraction
        jumpPoint = topPoint
        pageIndex = target
        pageReady = false
        pageHasText = false
        gotos = emptyList()
        uris = emptyList()
        pendingOffset = (offset ?: 0f).coerceIn(0f, 1f)
        applyPendingOffset = offset != null
        val token = ++pageToken
        ++renderToken
        pageFailed = false
        listener?.onPageRequested(target)
        invalidate()
        val needCrop = cropMode != PdfCropMode.OFF && !autoCrops.containsKey(target)
        s.postTask { renderer ->
            val info = runCatching { readPageInfo(renderer, target, needCrop) }.getOrNull()
            post {
                if (token != pageToken) return@post
                if (info == null) showPageError() else applyPageInfo(target, info)
            }
        }
    }

    private fun showPageError() {
        pageFailed = true
        pageReady = false
        cancelFling()
        clearSelection()
        listener?.onPageError()
        invalidate()
    }

    fun clearSelection() {
        if (!hasSelection) return
        clearSelectionInternal()
        listener?.onSelectionChanged(null)
        invalidate()
    }

    fun isCurrent(state: PdfSelectionState) =
        state.page == pageIndex && state.revision == selectToken && selectionActive &&
            !pendingSelection && draggingHandle == 0 && longPress == null

    fun extendSelection() {
        extending = true
        listener?.onSelectionChanged(null)
    }

    /** Carry only complete fragments. The PDF store continues to own one mark per page. */
    @SuppressLint("NewApi") // Extension starts from a live text selection.
    private fun continueOnNextPage() {
        val s = session ?: return
        val index = pageIndex
        if (!selectionActive || index + 1 >= pageCount || pendingSelection) return
        val start = selectionStartPoint ?: return
        val token = ++selectToken
        pendingSelection = true
        s.postTask { renderer ->
            val span = runCatching {
                val rest = renderer.openPage(index).use { page ->
                    val last = pageEdge(page, first = false) ?: return@use null
                    page.selectContent(
                        SelectionBoundary(Point(start.x.toInt(), start.y.toInt())),
                        SelectionBoundary(Point((last.right - 1).toInt(), last.centerY().toInt())),
                    )?.selectedTextContents
                }
                val next = renderer.openPage(index + 1).use { page -> pageEdge(page, first = true) }
                if (rest.isNullOrEmpty() || textOf(rest).isBlank() || next == null) null else rest to next
            }.getOrNull()
            post {
                if (token != selectToken || index != pageIndex) return@post
                pendingSelection = false
                if (span == null) {
                    extending = false
                    emitSelectionState()
                    listener?.onSelectionUnavailable(false)
                    return@post
                }
                setSelectionFromContents(span.first)
                if (!selectionActive) return@post
                val parts = preceding + PagePart(index, selectionText, selectedRectFractions())
                goToPage(index + 1)
                preceding = parts
                selecting.value = true
                extending = true
                selectionStartPoint = PointF(span.second.left + 0.5f, span.second.centerY())
            }
        }
    }

    @SuppressLint("NewApi") // API 35 or S extension 13
    private fun pageEdge(page: PdfPage, first: Boolean): RectF? {
        val content = page.textContents.filter { it.text.isNotBlank() }
        val block = (if (first) content.firstOrNull() else content.lastOrNull()) ?: return null
        val bounds = block.bounds.filterNot { it.isEmpty }
        if (bounds.isNotEmpty()) return if (first) bounds.first() else bounds.last()
        // Some engines expose unpositioned page text, but searchable glyphs.
        val lines = block.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val tokens = if (first) lines else lines.asReversed()
        for (line in tokens.take(4)) {
            val fragment = if (first) line.take(8) else line.takeLast(8)
            val hits = page.searchText(fragment)
            val edge = if (first) hits.firstOrNull()?.bounds?.firstOrNull() else hits.lastOrNull()?.bounds?.lastOrNull()
            if (edge != null) return edge
        }
        return null
    }

    /** Selection rectangles normalized to the page (0..1) for storage. */
    fun selectedRectFractions(): List<FloatArray> {
        if (pageW <= 0f || pageH <= 0f) return emptyList()
        return selectionRects.map { r ->
            floatArrayOf(
                (r.left / pageW).coerceIn(0f, 1f),
                (r.top / pageH).coerceIn(0f, 1f),
                (r.right / pageW).coerceIn(0f, 1f),
                (r.bottom / pageH).coerceIn(0f, 1f),
            )
        }
    }

    fun goToNextPage(): Boolean {
        if (pageIndex + 1 >= pageCount) return false
        goToPage(pageIndex + 1)
        return true
    }

    fun goToPreviousPage(): Boolean {
        if (pageIndex <= 0) return false
        goToPage(pageIndex - 1)
        return true
    }

    fun jumpToPage(page: Int) {
        goToPage(page)
    }

    // ---- page loading ----

    private fun readPageInfo(renderer: PdfPages, index: Int, detectCrop: Boolean): PageInfo {
        val page = renderer.openPage(index)
        try {
            // Some platform versions return a 0 × 0 page for a broken page-tree entry.
            check(page.width > 0 && page.height > 0)
            val width = page.width.toFloat()
            val height = page.height.toFloat()
            val crop = if (detectCrop) runCatching { detectCrop(page) }.getOrNull() else null
            if (supportsPdfSearch()) {
                return readTextAndLinks(page, width, height).copy(crop = crop, cropComputed = detectCrop)
            }
            return PageInfo(width, height, emptyList(), emptyList(), null, false, crop, detectCrop)
        } finally {
            runCatching { page.close() }
        }
    }

    @SuppressLint("NewApi") // API 35 or S extension 13, gated by supportsPdfSearch
    private fun readTextAndLinks(page: PdfPage, width: Float, height: Float): PageInfo {
        val contents = runCatching { page.textContents }.getOrDefault(emptyList())
        val language = MdLanguage.guess(contents.take(32).joinToString(" ") { it.text.take(256) })
        val gotoList = runCatching {
            page.gotoLinks.mapNotNull { link: PdfPageGotoLinkContent ->
                val destination = link.destination
                GotoLink(link.bounds.map { RectF(it) }, destination.pageNumber)
            }
        }.getOrDefault(emptyList())
        val uriList = runCatching {
            page.linkContents.map { link: PdfPageLinkContent ->
                UriLink(link.bounds.map { RectF(it) }, link.uri.toString())
            }
        }.getOrDefault(emptyList())
        return PageInfo(width, height, gotoList, uriList, language, contents.any { it.text.isNotBlank() })
    }

    private fun applyPageInfo(index: Int, info: PageInfo) {
        if (index != pageIndex) return
        pageW = info.width
        pageH = info.height
        gotos = info.gotos
        uris = info.uris
        pageHasText = info.hasText
        pageLanguage = info.language
        if (info.cropComputed) autoCrops[index] = info.crop
        activeCrop = pdfCropFor(cropMode, autoCrops[index], cropInsets)
        pageReady = true
        zoom = pageZoom
        if (width > 0) {
            layoutForPage()
        } else {
            panX = 0f
            panY = 0f
        }
        invalidate()
        scheduleRender(0)
        requestAutoCrop(index)
    }

    private fun cropLeftPt(): Float = activeCrop.left * pageW

    private fun cropTopPt(): Float = activeCrop.top * pageH

    /**
     * Lay the kept region out at the current zoom. Without [anchor] it follows
     * the requested jump/offset (both page fractions); with [anchor] it keeps
     * that page point at the centre of the view, so a crop change does not
     * throw the reader out of the passage.
     */
    private fun layoutForPage(anchor: PointF? = null) {
        val w = width.toFloat().coerceAtLeast(1f)
        val viewH = height.toFloat().coerceAtLeast(1f)
        val sc = scale()
        if (sc <= 0f) return
        if (anchor != null) {
            panX = w * 0.5f - (anchor.x - cropLeftPt()) * sc
            panY = viewH * 0.5f - (anchor.y - cropTopPt()) * sc
            jumpTop = null
            jumpPoint = null
            applyPendingOffset = false
            clampPan()
            return
        }
        panX = 0f
        val jumpPageTop = when {
            jumpTop != null -> jumpTop!! * pageH
            jumpPoint != null -> jumpPoint
            else -> null
        }
        val pageTop = when {
            jumpPageTop != null -> jumpPageTop
            applyPendingOffset -> pendingOffset * pageH
            else -> 0f
        }
        val contentTop = pageTop - cropTopPt()
        panY = if (jumpPageTop != null) viewH * 0.2f - contentTop * sc else -contentTop * sc
        jumpTop = null
        jumpPoint = null
        applyPendingOffset = false
        clampPan()
    }

    private fun fitScale(): Float {
        val cropW = activeCrop.width * pageW
        return if (cropW > 0f && width > 0) width / cropW else 1f
    }

    private fun scale(): Float = fitScale() * zoom

    private fun displayWidth(): Float = activeCrop.width * pageW * scale()

    private fun displayHeight(): Float = activeCrop.height * pageH * scale()

    private fun clampPan() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || pageW <= 0f) return
        panX = pdfCenterPan(panX, displayWidth(), w)
        panY = pdfCenterPan(panY, displayHeight(), h)
        if (pageReady && bitmapPage == pageIndex) listener?.onViewportMoved(pageIndex, currentOffsetFraction())
        if (selectionActive) emitSelectionState()
    }

    // ---- margin crop ----

    private fun cropSettingsChanged() {
        if (!pageReady) return
        applyCrop(pdfCropFor(cropMode, autoCrops[pageIndex], cropInsets))
        requestAutoCrop(pageIndex)
    }

    private fun applyCrop(next: PdfCropRect) {
        if (next == activeCrop) return
        if (!pageReady || width <= 0 || height <= 0 || pageW <= 0f) {
            activeCrop = next
            return
        }
        val keep = PointF(viewToPageX(width * 0.5f), viewToPageY(height * 0.5f))
        cancelFling()
        activeCrop = next
        layoutForPage(anchor = keep)
        invalidate()
        scheduleRender(0)
    }

    /** Detect the ink box on the renderer thread, once per page; null means "leave whole". */
    private fun requestAutoCrop(index: Int) {
        if (cropMode == PdfCropMode.OFF) return
        if (autoCrops.containsKey(index) || index in autoCropPending) return
        val s = session ?: return
        autoCropPending.add(index)
        s.postTask { renderer ->
            val rect = runCatching { detectPageCrop(renderer, index) }.getOrNull()
            post {
                if (session !== s) return@post
                autoCropPending.remove(index)
                autoCrops[index] = rect
                if (index == pageIndex && pageReady) {
                    applyCrop(pdfCropFor(cropMode, rect, cropInsets))
                }
            }
        }
    }

    private fun detectPageCrop(renderer: PdfPages, index: Int): PdfCropRect? {
        val page = renderer.openPage(index)
        try {
            return detectCrop(page)
        } finally {
            runCatching { page.close() }
        }
    }

    private fun detectCrop(page: PdfPage): PdfCropRect? {
        val pw = page.width
        val ph = page.height
        if (pw <= 0 || ph <= 0) return null
        val factor = 240f / maxOf(pw, ph)
        val w = (pw * factor).roundToInt().coerceAtLeast(8)
        val h = (ph * factor).roundToInt().coerceAtLeast(8)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, Matrix().apply { setScale(w / pw.toFloat(), h / ph.toFloat()) })
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            return detectCropRect(pixels, w, h)
        } finally {
            bitmap.recycle()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (pageReady) {
            if (oldw <= 0 || applyPendingOffset || jumpTop != null || jumpPoint != null) {
                layoutForPage()
            } else {
                panX = pdfPanAfterResize(panX, oldw, w)
                panY = pdfPanAfterResize(panY, oldw, w)
                clampPan()
            }
            scheduleRender(0)
        }
    }

    // ---- rendering ----

    private var renderCallback: Runnable? = null

    private fun scheduleRender(delayMs: Long) {
        val s = session ?: return
        if (!pageReady || width <= 0 || height <= 0) return
        renderCallback?.let { removeCallbacks(it) }
        val runnable = Runnable { renderViewport(s) }
        renderCallback = runnable
        postDelayed(runnable, delayMs)
    }

    private fun makePreview(page: PdfPage): Preview {
        val factor = 720f / maxOf(page.width, page.height)
        val w = (page.width * factor).toInt().coerceAtLeast(1)
        val h = (page.height * factor).toInt().coerceAtLeast(1)
        val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        small.eraseColor(Color.WHITE)
        page.render(small, null, Matrix().apply { setScale(w.toFloat() / page.width, h.toFloat() / page.height) })
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        val mask = Path()
        for (r in protectedPdfRegions(pixels, w, h)) {
            mask.addRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), Path.Direction.CW)
        }
        return Preview(small, mask)
    }

    private fun renderViewport(s: PdfDocumentSession) {
        if (!pageReady || width <= 0 || height <= 0) return
        val token = ++renderToken
        val index = pageIndex
        val sc = scale()
        val px = panX
        val py = panY
        val leftPt = -px / sc
        val topPt = -py / sc
        val cropLeft = cropLeftPt()
        val cropTop = cropTopPt()
        val viewW = width
        val viewH = height
        val needsPreview = preview == null && filterMode == PdfTone.SMART
        s.postTask { renderer ->
            var small: Preview? = null
            var allocated: Bitmap? = null
            val rendered = runCatching {
                renderer.openPage(index).use { page ->
                    if (needsPreview) small = runCatching { makePreview(page) }.getOrNull()
                    val result = Bitmap.createBitmap(viewW, viewH, Bitmap.Config.ARGB_8888)
                    allocated = result
                    result.eraseColor(Color.WHITE)
                    val matrix = Matrix().apply {
                        postScale(sc, sc)
                        postTranslate(px, py)
                        preTranslate(-cropLeft, -cropTop)
                    }
                    page.render(result, Rect(0, 0, viewW, viewH), matrix)
                    result
                }
            }.getOrNull()
            if (rendered == null) {
                allocated?.recycle()
                small?.bitmap?.recycle()
            }
            post {
                if (token != renderToken || index != pageIndex) {
                    rendered?.recycle()
                    small?.bitmap?.recycle()
                } else if (rendered == null) {
                    showPageError()
                } else {
                    val old = bitmap
                    if (small != null) {
                        if (filterMode == PdfTone.SMART) {
                            recyclePreview()
                            preview = small
                        } else {
                            small.bitmap.recycle()
                        }
                    }
                    bitmap = rendered
                    bitmapPage = index
                    bitmapScale = sc
                    bitmapLeftPt = leftPt
                    bitmapTopPt = topPt
                    bitmapCropLeftPt = cropLeft
                    bitmapCropTopPt = cropTop
                    invalidate()
                    old?.recycle()
                    listener?.onPageRendered(index, currentOffsetFraction())
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(
            when (filterMode) {
                PdfTone.NIGHT -> Color.BLACK
                PdfTone.SMART -> Color.rgb(31, 31, 31)
                PdfTone.SEPIA -> Color.rgb(246, 239, 223)
                else -> Color.WHITE
            },
        )
        if (!pageReady) return
        val small = preview
        val page = drawBounds
        page.set(panX, panY, panX + displayWidth(), panY + displayHeight())
        val current = bitmap
        canvas.save()
        canvas.clipRect(page)
        fun drawPage(filter: ColorFilter?) {
            bitmapPaint.colorFilter = filter
            if (small != null) {
                previewSrc.set(
                    (activeCrop.left * small.bitmap.width).roundToInt(),
                    (activeCrop.top * small.bitmap.height).roundToInt(),
                    (activeCrop.right * small.bitmap.width).roundToInt(),
                    (activeCrop.bottom * small.bitmap.height).roundToInt(),
                )
                canvas.drawBitmap(small.bitmap, previewSrc, page, bitmapPaint)
            }
            if (current != null && bitmapPage == pageIndex && bitmapScale > 0f) {
                val sc = scale()
                // The bitmap keeps the crop origin of the render that produced
                // it; after a crop change it is still reachable, just clipped.
                val dx = pageToViewX(bitmapCropLeftPt + bitmapLeftPt)
                val dy = pageToViewY(bitmapCropTopPt + bitmapTopPt)
                bitmapBounds.set(dx, dy, dx + current.width * sc / bitmapScale, dy + current.height * sc / bitmapScale)
                canvas.drawBitmap(current, null, bitmapBounds, bitmapPaint)
            }
        }
        drawPage(filterFor(filterMode))
        if (filterMode == PdfTone.SMART && small != null && !small.images.isEmpty) {
            val sc = scale()
            imageTransform.setScale(
                pageW * sc / small.bitmap.width,
                pageH * sc / small.bitmap.height,
            )
            imageTransform.postTranslate(panX - cropLeftPt() * sc, panY - cropTopPt() * sc)
            small.images.transform(imageTransform, imageClip)
            canvas.clipPath(imageClip)
            drawPage(dimFilter)
        }
        canvas.restore()
        canvas.save()
        canvas.clipRect(drawBounds)
        drawAnnotations(canvas)
        drawSearchMatches(canvas)
        drawSelectionRects(canvas)
        canvas.restore()
        drawSelectionHandles(canvas)
    }

    private val nightFilter: ColorFilter = ColorMatrixColorFilter(
        ColorMatrix(
            floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )

    private val imageClip = Path()
    private val imageTransform = Matrix()
    private val drawBounds = RectF()
    private val bitmapBounds = RectF()
    private val previewSrc = Rect()
    private val dimFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(0.8f, 0.8f, 0.8f, 1f) })
    // Reverse luminance only, preserving the hue of isolated strokes such as
    // syntax highlighting. Neutral paper maps to #1f1f1f, ink to #cecece.
    private val smartFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        0.64f, -1.20f, -0.126f, 0f, 206f,
        -0.36f, -0.20f, -0.126f, 0f, 206f,
        -0.36f, -1.20f, 0.874f, 0f, 206f,
        0f, 0f, 0f, 1f, 0f,
    )))
    private val sepiaFilter = paperFilter(61, 50, 41, 246, 239, 223)

    private fun paperFilter(r: Int, g: Int, b: Int, pr: Int, pg: Int, pb: Int): ColorFilter {
        val matrix = ColorMatrix().apply { setSaturation(0f) }
        val range = ColorMatrix().apply { setScale((pr - r) / 255f, (pg - g) / 255f, (pb - b) / 255f, 1f) }
        range.array[4] = r.toFloat()
        range.array[9] = g.toFloat()
        range.array[14] = b.toFloat()
        matrix.postConcat(range)
        return ColorMatrixColorFilter(matrix)
    }

    private fun filterFor(mode: Int): ColorFilter? = when (mode) {
        PdfTone.NIGHT -> nightFilter
        PdfTone.SEPIA -> sepiaFilter
        PdfTone.SMART -> smartFilter
        else -> null
    }

    private fun pageToViewX(x: Float): Float = panX + (x - cropLeftPt()) * scale()

    private fun pageToViewY(y: Float): Float = panY + (y - cropTopPt()) * scale()

    private fun viewToPageX(x: Float): Float = (x - panX) / scale() + cropLeftPt()

    private fun viewToPageY(y: Float): Float = (y - panY) / scale() + cropTopPt()

    private fun drawAnnotations(canvas: Canvas) {
        if (scale() <= 0f) return
        for (annotation in annotations) {
            if (annotation.page != pageIndex) continue
            val base = if (annotation.color != 0) annotation.color else DEFAULT_HIGHLIGHT
            overlayPaint.style = Paint.Style.FILL
            overlayPaint.color = Color.argb(92, Color.red(base), Color.green(base), Color.blue(base))
            val rects = PdfRectsCodec.decode(annotation.rectsJson)
            for (r in rects) {
                canvas.drawRect(
                    pageToViewX(r[0] * pageW),
                    pageToViewY(r[1] * pageH),
                    pageToViewX(r[2] * pageW),
                    pageToViewY(r[3] * pageH),
                    overlayPaint,
                )
            }
            if (annotation.kind == PdfAnnotationRepository.KIND_NOTE && rects.isNotEmpty()) {
                overlayPaint.style = Paint.Style.FILL
                overlayPaint.color = base
                val first = rects.first()
                val cx = pageToViewX(first[2] * pageW)
                val cy = pageToViewY(first[1] * pageH)
                canvas.drawCircle(cx, cy, 5f * resources.displayMetrics.density, overlayPaint)
            }
        }
    }

    private fun drawSearchMatches(canvas: Canvas) {
        if (searchMatches.isEmpty()) return
        val sc = scale()
        overlayPaint.style = Paint.Style.FILL
        overlayPaint.color = Color.argb(96, 0xFF, 0xE0, 0x00)
        for (r in searchMatches) {
            canvas.drawRect(pageToViewX(r.left), pageToViewY(r.top), pageToViewX(r.right), pageToViewY(r.bottom), overlayPaint)
        }
        if (sc < 0f) return
    }

    private fun drawSelectionRects(canvas: Canvas) {
        if (!selectionActive || selectedMark != null) return
        overlayPaint.style = Paint.Style.FILL
        overlayPaint.color = Color.argb(90, 0x33, 0x99, 0xFF)
        for (r in selectionRects) {
            canvas.drawRect(pageToViewX(r.left), pageToViewY(r.top), pageToViewX(r.right), pageToViewY(r.bottom), overlayPaint)
        }
    }

    private fun drawSelectionHandles(canvas: Canvas) {
        if (!selectionActive || selectedMark != null) return
        selectionStartPoint?.takeIf { preceding.isEmpty() }?.let { drawHandle(canvas, pageToViewX(it.x), pageToViewY(it.y)) }
        selectionStopPoint?.let { drawHandle(canvas, pageToViewX(it.x), pageToViewY(it.y)) }
    }

    private fun drawHandle(canvas: Canvas, x: Float, y: Float) {
        canvas.drawCircle(x, y, handleRadiusPx, handlePaint)
        canvas.drawCircle(x, y, handleRadiusPx * 0.45f, handleInnerPaint)
    }

    // ---- gestures ----

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (pageFailed) {
            gestureDetector.onTouchEvent(event)
            return true
        }
        if (!pageReady) return true
        val press = longPress
        if (press != null || draggingHandle != 0) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    if (press != null) {
                        if (abs(event.x - press.x) > touchSlop || abs(event.y - press.y) > touchSlop) dragged = true
                    } else if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                        dragged = true
                    }
                    if (dragged) {
                        automatic = false
                        val origin = press?.let { PointF(viewToPageX(it.x), viewToPageY(it.y)) }
                        dragSelectionHandle(draggingHandle, event.x, event.y, origin)
                    }
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        if (press != null) gestureDetector.onTouchEvent(event)
                        draggingHandle = 0
                        longPress = null
                        if (!pendingSelection) emitSelectionState()
                    }
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> clearSelection()
            }
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && selectionActive && !extending) {
            val hit = hitHandle(event.x, event.y)
            if (hit != 0) {
                draggingHandle = hit
                dragged = false
                automatic = false
                listener?.onSelectionChanged(null)
                cancelFling()
                return true
            }
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        // A slow swipe may have no fling at all. A fast one already has a pending request.
        if (event.actionMasked == MotionEvent.ACTION_UP && extending && extendSwipe && !pendingSelection) {
            continueOnNextPage()
        }
        return true
    }

    private fun hitHandle(x: Float, y: Float): Int {
        val start = selectionStartPoint ?: return 0
        val stop = selectionStopPoint ?: return 0
        val sx = pageToViewX(start.x)
        val sy = pageToViewY(start.y)
        val ex = pageToViewX(stop.x)
        val ey = pageToViewY(stop.y)
        val dStart = Math.hypot((x - sx).toDouble(), (y - sy).toDouble())
        val dStop = Math.hypot((x - ex).toDouble(), (y - ey).toDouble())
        return when {
            preceding.isEmpty() && dStart <= handleTouchPx && dStart <= dStop -> 1
            dStop <= handleTouchPx -> 2
            else -> 0
        }
    }

    private fun handleTap(x: Float, y: Float) {
        if (pageFailed) {
            handlePageTap(x)
            return
        }
        if (extending) {
            if (pendingSelection) return
            extending = false
            dragSelectionHandle(2, x, y)
            return
        }
        if (selectionActive || pendingSelection) {
            clearSelection()
            return
        }
        val px = viewToPageX(x)
        val py = viewToPageY(y)
        val dw = displayWidth()
        val dh = displayHeight()
        // Existing annotations first: normalized rects.
        for (annotation in annotations) {
            if (annotation.page != pageIndex) continue
            for (r in PdfRectsCodec.decode(annotation.rectsJson)) {
                if (px >= r[0] * pageW && px <= r[2] * pageW && py >= r[1] * pageH && py <= r[3] * pageH) {
                    if (annotation.kind == PdfAnnotationRepository.KIND_NOTE) {
                        listener?.onAnnotationTapped(annotation.id)
                    } else {
                        selecting.value = true
                        selectedMark = annotation
                        selectionActive = true
                        selectionText = annotation.selectedText
                        selectionRects = PdfRectsCodec.decode(annotation.rectsJson).map {
                            RectF(it[0] * pageW, it[1] * pageH, it[2] * pageW, it[3] * pageH)
                        }
                        selectToken++
                        emitSelectionState()
                    }
                    return
                }
            }
        }
        for (link in gotos) {
            for (r in link.rects) if (r.contains(px, py)) {
                if (link.page in 0 until pageCount) goToPage(link.page)
                return
            }
        }
        for (link in uris) {
            for (r in link.rects) if (r.contains(px, py)) {
                listener?.onExternalLink(link.uri)
                return
            }
        }
        if (dw <= 0f || dh <= 0f) return
        if (zoom <= 1.005f) handlePageTap(x) else listener?.onToggleChrome()
    }

    private fun handlePageTap(x: Float) {
        when {
            x < width * 0.3f -> goToPreviousPage()
            x > width * 0.7f -> goToNextPage()
            else -> listener?.onToggleChrome()
        }
    }

    private fun toggleZoom(focusX: Float, focusY: Float) {
        val baseline = pageZoom
        val next = if (zoom > baseline + 0.005f) baseline else (baseline * 2f).coerceAtMost(5f)
        val factor = next / zoom
        panX = focusX - (focusX - panX) * factor
        panY = focusY - (focusY - panY) * factor
        zoom = next
        clampPan()
        invalidate()
        scheduleRender(30)
    }

    private fun cancelFling() {
        if (!scroller.isFinished) scroller.abortAnimation()
        flinging = false
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            panX = scroller.currX.toFloat()
            panY = scroller.currY.toFloat()
            clampPan()
            invalidate()
            postInvalidateOnAnimation()
        } else if (flinging) {
            flinging = false
            scheduleRender(0)
        }
    }

    // ---- text selection ----

    private fun beginSelection(x: Float, y: Float) {
        if (!supportsPdfSearch() || !pageHasText) {
            listener?.onSelectionUnavailable(true)
            return
        }
        val s = session ?: return
        selecting.value = true
        longPress = PointF(x, y)
        dragged = false
        automatic = true
        pendingSelection = true
        val px = viewToPageX(x)
        val py = viewToPageY(y)
        val token = ++selectToken
        val index = pageIndex
        s.postTask { renderer ->
            if (token != selectToken) return@postTask
            val selected = selectAt(renderer, index, px, py)
            post {
                if (token == selectToken && index == pageIndex) {
                    pendingSelection = false
                    applySelection(selected)
                }
            }
        }
    }

    @SuppressLint("NewApi") // API 35 or S extension 13, gated by supportsPdfSearch
    private fun selectAt(renderer: PdfPages, index: Int, px: Float, py: Float): List<PdfPageTextContent>? {
        val page = runCatching { renderer.openPage(index) }.getOrNull() ?: return null
        try {
            fun wordAt(x: Float, y: Float): List<PdfPageTextContent>? {
                val point = SelectionBoundary(Point(x.toInt(), y.toInt()))
                val result = runCatching { page.selectContent(point, point)?.selectedTextContents }.getOrNull()
                return result?.takeIf { textOf(it).isNotBlank() && it.any { part ->
                    part.bounds.any { rect -> distanceTo(rect, px, py) <= 12f }
                } }
            }
            wordAt(px, py)?.let { return refineWord(page, it, px, py) }
            // Snap to a nearby line, never replace a missed word with a whole paragraph.
            val bounds = runCatching { page.textContents.flatMap { it.bounds } }.getOrNull() ?: return null
            val line = bounds.minByOrNull { distanceTo(it, px, py) } ?: return null
            if (distanceTo(line, px, py) > 12f) return null
            val x = px.coerceIn(line.left, line.right)
            val y = py.coerceIn(line.top, line.bottom)
            wordAt(x, y)?.let { return refineWord(page, it, x, y) }
            val start = SelectionBoundary(Point((x - 2).toInt(), y.toInt()))
            val end = SelectionBoundary(Point((x + 2).toInt(), y.toInt()))
            return runCatching { page.selectContent(start, end)?.selectedTextContents }.getOrNull()
        } finally {
            runCatching { page.close() }
        }
    }

    /** Some PDFs treat a line of unspaced Chinese as one word. Use ICU for
     * candidates, but only accept a real match at the finger, never an
     * estimated rectangle based on character widths. */
    @SuppressLint("NewApi") // API 35 or S extension 13
    private fun refineWord(
        page: PdfPage,
        parts: List<PdfPageTextContent>,
        x: Float,
        y: Float,
    ): List<PdfPageTextContent> {
        val text = textOf(parts)
        if (text.length !in 2..512 || text.none { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }) {
            return parts
        }
        val rects = parts.flatMap { it.bounds }
        val line = rects.minByOrNull { distanceTo(it, x, y) } ?: return parts
        val width = rects.sumOf { it.width().toDouble() }
        if (width <= 0) return parts
        val before = rects.takeWhile { it !== line }.sumOf { it.width().toDouble() }
        val at = ((before + x - line.left) / width * text.length).toInt().coerceIn(text.indices)
        val words = android.icu.text.BreakIterator.getWordInstance(java.util.Locale.CHINESE)
        words.setText(text)
        val candidates = mutableListOf<IntRange>()
        var start = words.first()
        var end = words.next()
        while (end != android.icu.text.BreakIterator.DONE) {
            if (text.substring(start, end).any(Char::isLetterOrDigit)) candidates.add(start until end)
            start = end
            end = words.next()
        }
        val near = candidates.sortedBy { abs(at - at.coerceIn(it)) }.take(5)
        for (range in near) {
            val word = text.substring(range)
            if (word == text) return parts
            val match = runCatching { page.searchText(word) }.getOrNull()?.firstOrNull { hit ->
                hit.bounds.any { it.contains(x, y) }
            } ?: continue
            return listOf(PdfPageTextContent(word, match.bounds))
        }
        return parts
    }

    private fun distanceTo(rect: RectF, x: Float, y: Float): Float {
        val dx = when {
            x < rect.left -> rect.left - x
            x > rect.right -> x - rect.right
            else -> 0f
        }
        val dy = when {
            y < rect.top -> rect.top - y
            y > rect.bottom -> y - rect.bottom
            else -> 0f
        }
        return kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
    }

    private fun applySelection(contents: List<PdfPageTextContent>?) {
        if (contents == null || textOf(contents).isBlank()) {
            clearSelectionInternal()
            listener?.onSelectionChanged(null)
            listener?.onSelectionUnavailable(false)
            invalidate()
            return
        }
        setSelectionFromContents(contents)
        emitSelectionState()
        invalidate()
    }

    @SuppressLint("NewApi") // API 35 or S extension 13
    private fun setSelectionFromContents(contents: List<PdfPageTextContent>) {
        val rects = ArrayList<RectF>()
        for (content in contents) for (r in content.bounds) if (r.width() > 0f && r.height() > 0f) rects.add(RectF(r))
        rects.sortWith(compareBy<RectF> { it.top }.thenBy { it.left })
        if (rects.isEmpty()) {
            clearSelectionInternal()
            listener?.onSelectionChanged(null)
            listener?.onSelectionUnavailable(false)
            return
        }
        selectionRects = rects
        selectionText = textOf(contents)
        selectionStartPoint = PointF(rects.first().left + 0.5f, rects.first().centerY())
        selectionStopPoint = PointF(rects.last().right - 0.5f, rects.last().centerY())
        selectionActive = true
    }

    private fun emitSelectionState() {
        if (pendingSelection || longPress != null || draggingHandle != 0 || extending) return
        val visible = selectionRects.filter {
            pageToViewY(it.bottom) > 0 && pageToViewY(it.top) < height &&
                pageToViewX(it.right) > 0 && pageToViewX(it.left) < width
        }
        val state = if (visible.isEmpty()) null else PdfSelectionState(
            pageIndex, preceding + PagePart(pageIndex, selectionText, selectedRectFractions()),
            pageToViewY(visible.minOf { it.top }), pageToViewY(visible.maxOf { it.bottom }),
            selectedMark, selectToken, automatic,
        )
        automatic = false
        listener?.onSelectionChanged(state)
    }

    private fun clearSelectionInternal() {
        selecting.value = false
        selectionActive = false
        longPress = null
        draggingHandle = 0
        selectedMark = null
        preceding = emptyList()
        pendingSelection = false
        automatic = false
        extending = false
        selectionRects = emptyList()
        selectionText = ""
        selectionStartPoint = null
        selectionStopPoint = null
        selectToken++
    }

    private fun dragSelectionHandle(handle: Int, x: Float, y: Float, origin: PointF? = null) {
        if (!supportsPdfSearch()) return
        val s = session ?: return
        val px = viewToPageX(x)
        val py = viewToPageY(y)
        val start = origin ?: if (handle == 1) PointF(px, py) else (selectionStartPoint ?: return)
        val stop = if (origin != null || handle == 2) PointF(px, py) else (selectionStopPoint ?: return)
        val token = ++selectToken
        val index = pageIndex
        pendingSelection = true
        s.postTask { renderer ->
            if (token != selectToken) return@postTask
            val selected = dragSelectAt(renderer, index, start, stop)
            post {
                if (token == selectToken && index == pageIndex) {
                    pendingSelection = false
                    if (selected.isNullOrEmpty() && selectionActive) emitSelectionState() else applySelection(selected)
                }
            }
        }
    }

    @SuppressLint("NewApi") // API 35 or S extension 13, gated by supportsPdfSearch
    private fun dragSelectAt(renderer: PdfPages, index: Int, start: PointF, stop: PointF): List<PdfPageTextContent>? {
        val page = runCatching { renderer.openPage(index) }.getOrNull() ?: return null
        return try {
            val startBoundary = SelectionBoundary(Point(start.x.toInt(), start.y.toInt()))
            val stopBoundary = SelectionBoundary(Point(stop.x.toInt(), stop.y.toInt()))
            runCatching { page.selectContent(startBoundary, stopBoundary)?.selectedTextContents ?: emptyList() }.getOrNull()
        } finally {
            runCatching { page.close() }
        }
    }

    @SuppressLint("NewApi") // API 35 or S extension 13
    private fun textOf(contents: List<PdfPageTextContent>): String =
        contents.joinToString("\n") { it.text.trimEnd('\r', '\n') }.trimEnd('\r', '\n')

    private fun cleanup() {
        renderCallback?.let { removeCallbacks(it) }
        renderToken++
        pageToken++
        selectToken++
        val old = bitmap
        bitmap = null
        recyclePreview()
        old?.recycle()
        scroller.abortAnimation()
    }

    private fun recyclePreview() {
        preview?.bitmap?.let { if (!it.isRecycled) it.recycle() }
        preview = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cleanup()
    }

    companion object {
        const val DEFAULT_HIGHLIGHT = 0xFFFFD54F.toInt()
    }
}
