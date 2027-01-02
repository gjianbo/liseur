// FORK(gjianbo/liseur): PDF margin crop — the detected content box and the centred layout helpers.
package com.chmouel.liseur.ui.pdf

import com.chmouel.liseur.data.settings.PdfCropInsets
import com.chmouel.liseur.data.settings.PdfCropMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** A kept region of a PDF page, normalised to 0..1 on each axis. */
data class PdfCropRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val isFull: Boolean get() = left <= 0f && top <= 0f && right >= 1f && bottom >= 1f

    companion object {
        val FULL = PdfCropRect(0f, 0f, 1f, 1f)
    }
}

/** Never keep less than this share of a page on either axis. */
internal const val PDF_CROP_MIN_SIDE = 0.1f
private const val PDF_CROP_PADDING = 0.012f
private const val PDF_CROP_COLOUR_TOLERANCE = 40
/** Below this much saved area the crop is not worth the jump. */
private const val PDF_CROP_MIN_SAVING = 0.03f
/** A running head or folio has to sit inside this share of the page edge. */
private const val PDF_CROP_MARGIN_BAND_EDGE = 0.07f

internal fun sanitizeCropRect(rect: PdfCropRect): PdfCropRect {
    val left = rect.left.finiteOr(0f).coerceIn(0f, 1f - PDF_CROP_MIN_SIDE)
    val right = rect.right.finiteOr(1f).coerceIn(left + PDF_CROP_MIN_SIDE, 1f)
    val top = rect.top.finiteOr(0f).coerceIn(0f, 1f - PDF_CROP_MIN_SIDE)
    val bottom = rect.bottom.finiteOr(1f).coerceIn(top + PDF_CROP_MIN_SIDE, 1f)
    return PdfCropRect(left, top, right, bottom)
}

/**
 * The crop actually used for a page. Automatic mode takes the detected box;
 * manual mode trims the reader's extra margins off that same box, so the
 * detected content stays the anchor when the sliders move.
 */
internal fun pdfCropFor(mode: Int, detected: PdfCropRect?, insets: PdfCropInsets): PdfCropRect {
    val choice = PdfCropMode.valid(mode)
    if (choice == PdfCropMode.OFF) return PdfCropRect.FULL
    val base = sanitizeCropRect(detected ?: PdfCropRect.FULL)
    if (choice != PdfCropMode.MANUAL) return base
    val extra = insets.sanitized()
    return sanitizeCropRect(
        PdfCropRect(
            left = base.left + extra.left,
            top = base.top + extra.top,
            right = base.right - extra.right,
            bottom = base.bottom - extra.bottom,
        ),
    )
}

/** Centre content shorter than the viewport; otherwise keep the pan inside the legal range. */
internal fun pdfCenterPan(pan: Float, content: Float, viewport: Float): Float =
    if (content <= viewport) (viewport - content) / 2f else pan.coerceIn(viewport - content, 0f)

/**
 * Find the ink box of a rendered page. The paper colour is the median of the
 * outer ring, so white, cream or tinted stock all work; a page whose ink runs
 * edge to edge (a full-bleed photo, a dark cover) yields null and is left whole.
 */
internal fun detectCropRect(pixels: IntArray, width: Int, height: Int): PdfCropRect? {
    if (width < 8 || height < 8 || pixels.size < width * height) return null

    val ring = IntArray(2 * width + 2 * (height - 2))
    var n = 0
    for (x in 0 until width) {
        ring[n++] = pixels[x]
        ring[n++] = pixels[(height - 1) * width + x]
    }
    for (y in 1 until height - 1) {
        ring[n++] = pixels[y * width]
        ring[n++] = pixels[y * width + width - 1]
    }
    val paperR = medianChannel(ring, n, 16)
    val paperG = medianChannel(ring, n, 8)
    val paperB = medianChannel(ring, n, 0)

    val rowInk = IntArray(height)
    for (y in 0 until height) {
        val base = y * width
        for (x in 0 until width) {
            if (isInk(pixels[base + x], paperR, paperG, paperB)) rowInk[y]++
        }
    }

    // Single speckles from a scanner do not count as ink; a line of type does.
    val rowMin = max(3, (width * 0.006f).roundToInt())
    val bands = rowBands(rowInk, rowMin)
    if (bands.isEmpty()) return null

    // A lone page number is a narrow band in the margin: it must not hold the
    // crop at the page edge. Drop such bands from both ends of the page.
    var firstBand = 0
    while (
        firstBand < bands.lastIndex &&
        bands[firstBand + 1].first - bands[firstBand].last >= height * 0.03f &&
        isTinyMarginBand(pixels, width, height, bands[firstBand], paperR, paperG, paperB)
    ) {
        firstBand++
    }
    var lastBand = bands.lastIndex
    while (
        lastBand > firstBand &&
        bands[lastBand].first - bands[lastBand - 1].last >= height * 0.03f &&
        isTinyMarginBand(pixels, width, height, bands[lastBand], paperR, paperG, paperB)
    ) {
        lastBand--
    }
    val top = bands[firstBand].first
    val bottom = bands[lastBand].last

    val colInk = IntArray(width)
    for (y in top..bottom) {
        val base = y * width
        for (x in 0 until width) {
            if (isInk(pixels[base + x], paperR, paperG, paperB)) colInk[x]++
        }
    }
    val colMin = max(3, (height * 0.006f).roundToInt())
    var left = 0
    while (left < width && colInk[left] < colMin) left++
    if (left >= width) return null
    var right = width - 1
    while (right > left && colInk[right] < colMin) right--

    val padX = width * PDF_CROP_PADDING
    val padY = height * PDF_CROP_PADDING
    val rect = PdfCropRect(
        left = ((left - padX) / width).coerceIn(0f, 1f),
        top = ((top - padY) / height).coerceIn(0f, 1f),
        right = ((right + 1 + padX) / width).coerceIn(0f, 1f),
        bottom = ((bottom + 1 + padY) / height).coerceIn(0f, 1f),
    )
    if (rect.isFull) return null
    if (1f - rect.width < PDF_CROP_MIN_SAVING && 1f - rect.height < PDF_CROP_MIN_SAVING) return null
    if (rect.width < PDF_CROP_MIN_SIDE || rect.height < PDF_CROP_MIN_SIDE) return null
    return rect
}

private fun medianChannel(ring: IntArray, count: Int, shift: Int): Int {
    val values = IntArray(count)
    for (i in 0 until count) values[i] = (ring[i] shr shift) and 0xFF
    values.sort()
    return values[(count - 1) / 2]
}

private fun isInk(pixel: Int, paperR: Int, paperG: Int, paperB: Int): Boolean {
    val r = (pixel shr 16) and 0xFF
    val g = (pixel shr 8) and 0xFF
    val b = pixel and 0xFF
    return abs(r - paperR) > PDF_CROP_COLOUR_TOLERANCE ||
        abs(g - paperG) > PDF_CROP_COLOUR_TOLERANCE ||
        abs(b - paperB) > PDF_CROP_COLOUR_TOLERANCE
}

private fun rowBands(rowInk: IntArray, rowMin: Int): List<IntRange> {
    val bands = ArrayList<IntRange>()
    var y = 0
    while (y < rowInk.size) {
        if (rowInk[y] < rowMin) {
            y++
            continue
        }
        var end = y
        while (end + 1 < rowInk.size && rowInk[end + 1] >= rowMin) end++
        bands.add(y..end)
        y = end + 1
    }
    return bands
}

/** A short, narrow band near a page end: a page number or running head, not body text. */
private fun isTinyMarginBand(
    pixels: IntArray,
    width: Int,
    height: Int,
    band: IntRange,
    paperR: Int,
    paperG: Int,
    paperB: Int,
): Boolean {
    val bandHeight = band.last - band.first + 1
    if (bandHeight > max(3, (height * 0.03f).roundToInt())) return false
    val nearEdge = band.first <= height * PDF_CROP_MARGIN_BAND_EDGE ||
        band.last >= height * (1f - PDF_CROP_MARGIN_BAND_EDGE)
    if (!nearEdge) return false
    var minX = width
    var maxX = -1
    for (y in band) {
        val base = y * width
        for (x in 0 until width) {
            if (isInk(pixels[base + x], paperR, paperG, paperB)) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
            }
        }
    }
    if (maxX < 0) return true
    return maxX - minX + 1 <= width * 0.35f
}

private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback
