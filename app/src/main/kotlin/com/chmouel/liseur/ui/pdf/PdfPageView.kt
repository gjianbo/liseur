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
import android.graphics.Point
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.content.PdfPageGotoLinkContent
import android.graphics.pdf.content.PdfPageLinkContent
import android.graphics.pdf.content.PdfPageTextContent
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import androidx.annotation.RequiresApi
import com.chmouel.liseur.data.pdf.PdfAnnotationEntity
import com.chmouel.liseur.data.pdf.PdfAnnotationRepository
import com.chmouel.liseur.data.pdf.PdfRectsCodec
import kotlin.math.abs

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
        fun onPageError()
        fun onSelectionChanged(state: PdfSelectionState?)
        fun onAnnotationTapped(id: Long)
        fun onExternalLink(uri: String)
        fun onToggleChrome()
    }

    /** The floating action bar's anchor is in view pixels (top-left of the selection). */
    data class PdfSelectionState(val text: String, val anchorX: Float, val anchorY: Float)

    private data class GotoLink(val rects: List<RectF>, val page: Int)
    private data class UriLink(val rects: List<RectF>, val uri: String)
    private data class PageInfo(
        val width: Float,
        val height: Float,
        val gotos: List<GotoLink>,
        val uris: List<UriLink>,
        val hasText: Boolean,
    )

    var listener: Listener? = null

    var filterMode: Int = 0
        set(value) {
            field = value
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
    private var pendingOffset = 0f
    private var applyPendingOffset = false

    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f

    private var bitmap: Bitmap? = null
    private var bitmapPage = -1
    private var bitmapScale = 0f
    private var bitmapLeftPt = 0f
    private var bitmapTopPt = 0f
    private var renderToken = 0

    private var gotos: List<GotoLink> = emptyList()
    private var uris: List<UriLink> = emptyList()
    private var pageHasText = false

    // Selection (page coordinates in points).
    private var selectionActive = false
    private var selectionRects: List<RectF> = emptyList()
    private var selectionText = ""
    private var selectionStartPoint: PointF? = null
    private var selectionStopPoint: PointF? = null
    private var draggingHandle = 0
    private var selectToken = 0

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
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (!pageReady) return false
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
                    if (vx < 0f) goToPage(pageIndex + 1) else goToPage(pageIndex - 1)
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
                if (pageReady && !selectionActive) beginSelection(e.x, e.y)
            }
        },
    )

    // ---- public API ----

    fun attach(documentSession: PdfDocumentSession, startPage: Int, startOffset: Float = 0f) {
        session = documentSession
        pageCount = documentSession.pageCount
        goToPage(startPage.coerceIn(0, maxOf(0, pageCount - 1)), startOffset)
    }

    fun currentPage(): Int = pageIndex

    fun pageCount(): Int = pageCount

    fun currentOffsetFraction(): Float {
        val pageHeightPx = displayHeight()
        if (pageHeightPx <= 0f) return 0f
        return (-panY / pageHeightPx).coerceIn(0f, 1f)
    }

    fun goToPage(target: Int, offset: Float? = null) {
        val s = session ?: return
        if (target !in 0 until pageCount) return
        val hadSelection = selectionActive
        clearSelectionInternal()
        if (hadSelection) listener?.onSelectionChanged(null)
        cancelFling()
        draggingHandle = 0
        zoom = 1f
        panX = 0f
        panY = 0f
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
        s.postTask { renderer ->
            val info = runCatching { readPageInfo(renderer, target) }.getOrNull()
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
        if (!selectionActive) return
        clearSelectionInternal()
        listener?.onSelectionChanged(null)
        invalidate()
    }

    fun selectedText(): String = selectionText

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

    private fun readPageInfo(renderer: PdfRenderer, index: Int): PageInfo {
        val page = renderer.openPage(index)
        try {
            // Some platform versions return a 0 × 0 page for a broken page-tree entry.
            check(page.width > 0 && page.height > 0)
            val width = page.width.toFloat()
            val height = page.height.toFloat()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                val info = readTextAndLinks(page)
                return PageInfo(width, height, info.first, info.second, info.third)
            }
            return PageInfo(width, height, emptyList(), emptyList(), false)
        } finally {
            runCatching { page.close() }
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun readTextAndLinks(page: PdfRenderer.Page): Triple<List<GotoLink>, List<UriLink>, Boolean> {
        val hasText = runCatching { page.textContents.isNotEmpty() }.getOrDefault(false)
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
        return Triple(gotoList, uriList, hasText)
    }

    private fun applyPageInfo(index: Int, info: PageInfo) {
        if (index != pageIndex) return
        pageW = info.width
        pageH = info.height
        gotos = info.gotos
        uris = info.uris
        pageHasText = info.hasText
        pageReady = true
        zoom = 1f
        if (width > 0) {
            layoutForPage()
        } else {
            panX = 0f
            panY = 0f
        }
        invalidate()
        scheduleRender(0)
    }

    private fun layoutForPage() {
        val w = width.toFloat().coerceAtLeast(1f)
        val base = w / pageW
        val displayH = pageH * base
        panX = 0f
        panY = if (applyPendingOffset) -(pendingOffset * displayH) else 0f
        applyPendingOffset = false
        panY = panY.coerceIn(minOf(0f, height - displayH), 0f)
        clampPan()
    }

    private fun fitScale(): Float = if (pageW > 0f && width > 0) width / pageW else 1f

    private fun scale(): Float = fitScale() * zoom

    private fun displayWidth(): Float = pageW * scale()

    private fun displayHeight(): Float = pageH * scale()

    private fun clampPan() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || pageW <= 0f) return
        val dw = displayWidth()
        val dh = displayHeight()
        panX = if (dw <= w) (w - dw) / 2f else panX.coerceIn(w - dw, 0f)
        panY = if (dh <= h) 0f else panY.coerceIn(h - dh, 0f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (pageReady) {
            val fraction = if (applyPendingOffset) pendingOffset else currentOffsetFraction()
            applyPendingOffset = true
            pendingOffset = fraction
            layoutForPage()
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

    private fun renderViewport(s: PdfDocumentSession) {
        if (!pageReady || width <= 0 || height <= 0) return
        val token = ++renderToken
        val index = pageIndex
        val sc = scale()
        val px = panX
        val py = panY
        val leftPt = -px / sc
        val topPt = -py / sc
        val viewW = width
        val viewH = height
        val offset = currentOffsetFraction()
        s.postTask { renderer ->
            var allocated: Bitmap? = null
            val rendered = runCatching {
                renderer.openPage(index).use { page ->
                    val result = Bitmap.createBitmap(viewW, viewH, Bitmap.Config.ARGB_8888)
                    allocated = result
                    result.eraseColor(Color.WHITE)
                    val matrix = Matrix().apply {
                        postScale(sc, sc)
                        postTranslate(px, py)
                    }
                    page.render(result, Rect(0, 0, viewW, viewH), matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    result
                }
            }.getOrNull()
            if (rendered == null) allocated?.recycle()
            post {
                if (token != renderToken || index != pageIndex) {
                    rendered?.recycle()
                } else if (rendered == null) {
                    showPageError()
                } else {
                    val old = bitmap
                    bitmap = rendered
                    bitmapPage = index
                    bitmapScale = sc
                    bitmapLeftPt = leftPt
                    bitmapTopPt = topPt
                    invalidate()
                    old?.recycle()
                    listener?.onPageRendered(index, offset)
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(if (filterMode == 1) Color.BLACK else Color.WHITE)
        if (!pageReady) return
        val current = bitmap
        if (current != null && bitmapPage == pageIndex && bitmapScale > 0f) {
            val sc = scale()
            val dx = panX + bitmapLeftPt * sc
            val dy = panY + bitmapTopPt * sc
            val dst = RectF(dx, dy, dx + current.width * sc / bitmapScale, dy + current.height * sc / bitmapScale)
            bitmapPaint.colorFilter = filterFor(filterMode)
            canvas.drawBitmap(current, null, dst, bitmapPaint)
        }
        drawAnnotations(canvas)
        drawSearchMatches(canvas)
        drawSelection(canvas)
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

    private val sepiaFilter: ColorFilter = ColorMatrixColorFilter(
        ColorMatrix(
            floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )

    private fun filterFor(mode: Int): ColorFilter? =
        when (mode) {
            1 -> nightFilter
            2 -> sepiaFilter
            else -> null
        }

    private fun pageToViewX(x: Float): Float = panX + x * scale()

    private fun pageToViewY(y: Float): Float = panY + y * scale()

    private fun viewToPageX(x: Float): Float = (x - panX) / scale()

    private fun viewToPageY(y: Float): Float = (y - panY) / scale()

    private fun drawAnnotations(canvas: Canvas) {
        val sc = scale()
        val dw = displayWidth()
        val dh = displayHeight()
        for (annotation in annotations) {
            if (annotation.page != pageIndex) continue
            val base = if (annotation.color != 0) annotation.color else DEFAULT_HIGHLIGHT
            overlayPaint.style = Paint.Style.FILL
            overlayPaint.color = Color.argb(92, Color.red(base), Color.green(base), Color.blue(base))
            val rects = PdfRectsCodec.decode(annotation.rectsJson)
            for (r in rects) {
                canvas.drawRect(
                    panX + r[0] * dw,
                    panY + r[1] * dh,
                    panX + r[2] * dw,
                    panY + r[3] * dh,
                    overlayPaint,
                )
            }
            if (annotation.kind == PdfAnnotationRepository.KIND_NOTE && rects.isNotEmpty()) {
                overlayPaint.style = Paint.Style.FILL
                overlayPaint.color = base
                val first = rects.first()
                val cx = panX + first[2] * dw
                val cy = panY + first[1] * dh
                canvas.drawCircle(cx, cy, 5f * resources.displayMetrics.density, overlayPaint)
            }
        }
        if (sc <= 0f) return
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

    private fun drawSelection(canvas: Canvas) {
        if (!selectionActive) return
        overlayPaint.style = Paint.Style.FILL
        overlayPaint.color = Color.argb(90, 0x33, 0x99, 0xFF)
        for (r in selectionRects) {
            canvas.drawRect(pageToViewX(r.left), pageToViewY(r.top), pageToViewX(r.right), pageToViewY(r.bottom), overlayPaint)
        }
        selectionStartPoint?.let { drawHandle(canvas, pageToViewX(it.x), pageToViewY(it.y)) }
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
        if (draggingHandle != 0) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    dragSelectionHandle(draggingHandle, event.x, event.y)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    draggingHandle = 0
                }
            }
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && selectionActive) {
            val hit = hitHandle(event.x, event.y)
            if (hit != 0) {
                draggingHandle = hit
                cancelFling()
                return true
            }
        }
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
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
            dStart <= handleTouchPx && dStart <= dStop -> 1
            dStop <= handleTouchPx -> 2
            else -> 0
        }
    }

    private fun handleTap(x: Float, y: Float) {
        if (pageFailed) {
            handlePageTap(x)
            return
        }
        if (selectionActive) {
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
                    listener?.onAnnotationTapped(annotation.id)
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
        val next = if (zoom > 1.005f) 1f else 2f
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
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        if (!pageHasText) return
        val s = session ?: return
        val px = viewToPageX(x)
        val py = viewToPageY(y)
        val token = ++selectToken
        val index = pageIndex
        s.postTask { renderer ->
            val selected = selectAt(renderer, index, px, py)
            post {
                if (token == selectToken && index == pageIndex) {
                    applySelection(selected)
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun selectAt(renderer: PdfRenderer, index: Int, px: Float, py: Float): List<PdfPageTextContent>? {
        val page = runCatching { renderer.openPage(index) }.getOrNull() ?: return null
        try {
            val contents = runCatching { page.textContents }.getOrNull() ?: return null
            if (contents.isEmpty()) return null
            val point = SelectionBoundary(Point(px.toInt(), py.toInt()))
            var selected = runCatching { page.selectContent(point, point)?.selectedTextContents ?: emptyList() }.getOrNull().orEmpty()
            if (textOf(selected).isBlank()) {
                val block = contents.firstOrNull { c -> c.bounds.any { it.contains(px, py) } }
                if (block != null) {
                    val first = block.bounds.firstOrNull()
                    val last = block.bounds.lastOrNull()
                    if (first != null && last != null) {
                        val start = SelectionBoundary(Point((first.left + 1f).toInt(), first.centerY().toInt()))
                        val stop = SelectionBoundary(Point((last.right - 1f).toInt(), last.centerY().toInt()))
                        selected = runCatching { page.selectContent(start, stop)?.selectedTextContents ?: emptyList() }.getOrNull().orEmpty()
                    }
                }
            }
            return selected
        } finally {
            runCatching { page.close() }
        }
    }

    private fun applySelection(contents: List<PdfPageTextContent>?) {
        if (contents == null || textOf(contents).isBlank()) {
            clearSelectionInternal()
            listener?.onSelectionChanged(null)
            invalidate()
            return
        }
        setSelectionFromContents(contents)
        emitSelectionState()
        invalidate()
    }

    @SuppressLint("NewApi") // guarded by the API 35 checks at every call site
    private fun setSelectionFromContents(contents: List<PdfPageTextContent>) {
        val rects = ArrayList<RectF>()
        for (content in contents) for (r in content.bounds) if (r.width() > 0f && r.height() > 0f) rects.add(RectF(r))
        rects.sortWith(compareBy<RectF> { it.top }.thenBy { it.left })
        if (rects.isEmpty()) {
            clearSelectionInternal()
            return
        }
        selectionRects = rects
        selectionText = textOf(contents)
        selectionStartPoint = PointF(rects.first().left + 0.5f, rects.first().centerY())
        selectionStopPoint = PointF(rects.last().right - 0.5f, rects.last().centerY())
        selectionActive = true
    }

    private fun emitSelectionState() {
        val first = selectionRects.firstOrNull()
        if (first == null) {
            listener?.onSelectionChanged(null)
            return
        }
        listener?.onSelectionChanged(
            PdfSelectionState(selectionText, pageToViewX(first.left), pageToViewY(first.top)),
        )
    }

    private fun clearSelectionInternal() {
        selectionActive = false
        selectionRects = emptyList()
        selectionText = ""
        selectionStartPoint = null
        selectionStopPoint = null
        selectToken++
    }

    private fun dragSelectionHandle(handle: Int, x: Float, y: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        val s = session ?: return
        val px = viewToPageX(x)
        val py = viewToPageY(y)
        val start = if (handle == 1) PointF(px, py) else (selectionStartPoint ?: return)
        val stop = if (handle == 2) PointF(px, py) else (selectionStopPoint ?: return)
        val token = ++selectToken
        val index = pageIndex
        s.postTask { renderer ->
            val selected = dragSelectAt(renderer, index, start, stop)
            post {
                if (token == selectToken && index == pageIndex && selected != null && textOf(selected).isNotBlank()) {
                    setSelectionFromContents(selected)
                    emitSelectionState()
                    invalidate()
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun dragSelectAt(renderer: PdfRenderer, index: Int, start: PointF, stop: PointF): List<PdfPageTextContent>? {
        val page = runCatching { renderer.openPage(index) }.getOrNull() ?: return null
        return try {
            val startBoundary = SelectionBoundary(Point(start.x.toInt(), start.y.toInt()))
            val stopBoundary = SelectionBoundary(Point(stop.x.toInt(), stop.y.toInt()))
            runCatching { page.selectContent(startBoundary, stopBoundary)?.selectedTextContents ?: emptyList() }.getOrNull()
        } finally {
            runCatching { page.close() }
        }
    }

    @SuppressLint("NewApi") // guarded by the API 35 checks at every call site
    private fun textOf(contents: List<PdfPageTextContent>): String =
        contents.joinToString("\n") { it.text.trim() }.trim()

    private fun cleanup() {
        renderCallback?.let { removeCallbacks(it) }
        renderToken++
        pageToken++
        selectToken++
        val old = bitmap
        bitmap = null
        old?.recycle()
        scroller.abortAnimation()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cleanup()
    }

    companion object {
        const val DEFAULT_HIGHLIGHT = 0xFFFFD54F.toInt()
    }
}
