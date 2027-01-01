package com.chmouel.liseur.ui.pdf

import kotlin.math.max
import kotlin.math.min

/** Analyse the same small page at every zoom. Runs are in preview pixels. */
internal data class PdfImageRun(val left: Int, val top: Int, val right: Int, val bottom: Int)

internal fun protectedPdfRegions(pixels: IntArray, width: Int, height: Int): List<PdfImageRun> {
    // Keep colour and continuous tones. Ordinary text has mostly paper with
    // sparse dark strokes. Dark originals must never become white pages.
    val tile = 16
    val columns = (width + tile - 1) / tile
    val rows = (height + tile - 1) / tile
    val protect = BooleanArray(columns * rows)
    var dark = 0
    for (row in 0 until rows) for (col in 0 until columns) {
        val bottom = min(height, (row + 1) * tile)
        val right = min(width, (col + 1) * tile)
        var colour = 0
        var mid = 0
        var ink = 0
        val count = (bottom - row * tile) * (right - col * tile)
        for (y in row * tile until bottom) for (x in col * tile until right) {
            val pixel = pixels[y * width + x]
            val r = pixel shr 16 and 255
            val g = pixel shr 8 and 255
            val b = pixel and 255
            if (max(r, max(g, b)) - min(r, min(g, b)) > 38) colour++
            val gray = (r + 2 * g + b) / 4
            if (gray < 100) ink++
            if (gray in 45..210) mid++
        }
        dark += ink
        protect[row * columns + col] = colour * 2 > count || mid * 4 > count * 3 || ink * 4 > count * 3
    }
    if (dark * 2 > pixels.size) return listOf(PdfImageRun(0, 0, width, height))
    // Do not cut light squares out of a bold heading or a coloured code token.
    val dense = protect.copyOf()
    for (row in 0 until rows) for (col in 0 until columns) {
        val i = row * columns + col
        if (!dense[i]) continue
        val horizontal = (col > 0 && dense[i - 1]) || (col + 1 < columns && dense[i + 1])
        val vertical = (row > 0 && dense[i - columns]) || (row + 1 < rows && dense[i + columns])
        protect[i] = (columns == 1 || horizontal) && (rows == 1 || vertical)
    }
    return buildList {
        for (row in 0 until rows) {
            var col = 0
            while (col < columns) {
                if (!protect[row * columns + col]) {
                    col++
                    continue
                }
                val start = col
                while (col < columns && protect[row * columns + col]) col++
                add(PdfImageRun(start * tile, row * tile, min(width, col * tile), min(height, (row + 1) * tile)))
            }
        }
    }
}

/** Preserve the top-left page point when bars, insets or rotation change the viewport. */
internal fun pdfPanAfterResize(pan: Float, oldWidth: Int, newWidth: Int): Float =
    if (oldWidth <= 0) pan else pan * newWidth / oldWidth

internal fun pdfJumpOffset(top: Float, pageHeight: Float, viewHeight: Int): Float =
    if (pageHeight <= 0f) 0f else (top - viewHeight * 0.2f / pageHeight).coerceIn(0f, 1f)

internal fun pdfMenuY(top: Float, bottom: Float, inset: Float, limit: Float, density: Float): Int {
    val height = 64f * density
    val gap = 14f * density
    val above = inset + top - height - gap
    val below = inset + bottom + gap
    val y = if (above >= inset) above else below
    return y.coerceIn(inset, maxOf(inset, limit - height)).toInt()
}
