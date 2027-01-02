package com.chmouel.liseur.ui.pdf

import com.chmouel.liseur.data.settings.PdfCropInsets
import com.chmouel.liseur.data.settings.PdfCropMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfCropTest {
    private fun page(w: Int, h: Int, paper: Int = -1) = IntArray(w * h) { paper }

    private fun fillRect(px: IntArray, w: Int, left: Int, top: Int, right: Int, bottom: Int, ink: Int) {
        for (y in top..bottom) for (x in left..right) px[y * w + x] = ink
    }

    @Test
    fun detectsTheInkBoxInsideWideMargins() {
        val w = 200
        val h = 300
        val px = page(w, h)
        fillRect(px, w, left = 30, top = 40, right = 169, bottom = 259, ink = 0xFF202020.toInt())
        val crop = detectCropRect(px, w, h)
        assertNotNull(crop)
        crop!!
        // 1.2% safety padding per edge.
        assertEquals(0.138f, crop.left, 0.01f)
        assertEquals(0.862f, crop.right, 0.01f)
        assertEquals(0.121f, crop.top, 0.01f)
        assertEquals(0.879f, crop.bottom, 0.01f)
    }

    @Test
    fun aLonePageNumberDoesNotHoldTheBottomMargin() {
        val w = 200
        val h = 300
        val px = page(w, h)
        fillRect(px, w, 30, 40, 169, 259, 0xFF202020.toInt())
        fillRect(px, w, 95, 286, 105, 292, 0xFF202020.toInt())
        val crop = detectCropRect(px, w, h)
        assertNotNull(crop)
        assertTrue("bottom should trim to the body block, got ${crop!!.bottom}", crop.bottom < 0.9f)
        assertTrue(crop.bottom in 0.84f..0.89f)
    }

    @Test
    fun aShortHeadingInsideTheBodyIsKept() {
        val w = 200
        val h = 300
        val px = page(w, h)
        fillRect(px, w, 80, 24, 119, 26, 0xFF202020.toInt())
        fillRect(px, w, 30, 60, 169, 259, 0xFF202020.toInt())
        val crop = detectCropRect(px, w, h)
        assertNotNull(crop)
        assertTrue("heading must stay in the crop, got top ${crop!!.top}", crop.top < 0.09f)
    }

    @Test
    fun creamPaperAndDarkInkStillCrop() {
        val w = 100
        val h = 140
        val paper = 0xFFF2ECDD.toInt()
        val px = page(w, h, paper)
        fillRect(px, w, 20, 20, 79, 119, 0xFF332211.toInt())
        val crop = detectCropRect(px, w, h)
        assertNotNull(crop)
        assertTrue(crop!!.left in 0.15f..0.25f)
        assertTrue(crop.top in 0.10f..0.20f)
        assertTrue(crop.right in 0.75f..0.88f)
        assertTrue(crop.bottom in 0.80f..0.92f)
    }

    @Test
    fun blankAndFullBleedPagesAreLeftWhole() {
        val w = 120
        val h = 160
        assertNull(detectCropRect(page(w, h), w, h))
        assertNull(detectCropRect(page(w, h, 0xFF101010.toInt()), w, h))
        // A dark cover with ink right up to the edges has nothing worth trimming.
        assertNull(detectCropRect(page(w, h, 0xFF1A1A1A.toInt()), w, h))
    }

    @Test
    fun isolatedSpecklesDoNotCountAsInk() {
        val w = 120
        val h = 160
        val px = page(w, h)
        px[0] = 0xFF000000.toInt()
        px[5 * w + 3] = 0xFF000000.toInt()
        px[2 * w + 10] = 0xFF000000.toInt()
        assertNull(detectCropRect(px, w, h))
    }

    @Test
    fun modeSelectsTheCropAndManualInsetsTrimTheDetectedBox() {
        val base = PdfCropRect(0.1f, 0.1f, 0.9f, 0.9f)
        val insets = PdfCropInsets(left = 0.05f, top = 0.02f, right = 0.05f, bottom = 0.02f)

        val auto = pdfCropFor(PdfCropMode.AUTO, base, insets)
        assertEquals(base, auto)

        val manual = pdfCropFor(PdfCropMode.MANUAL, base, insets)
        assertEquals(0.15f, manual.left, 1e-4f)
        assertEquals(0.12f, manual.top, 1e-4f)
        assertEquals(0.85f, manual.right, 1e-4f)
        assertEquals(0.88f, manual.bottom, 1e-4f)

        val off = pdfCropFor(PdfCropMode.OFF, base, insets)
        assertEquals(PdfCropRect.FULL, off)

        val autoWithoutDetection = pdfCropFor(PdfCropMode.AUTO, null, insets)
        assertEquals(PdfCropRect.FULL, autoWithoutDetection)
    }

    @Test
    fun manualInsetsAreCappedSoTheKeptRegionNeverCollapses() {
        val tight = pdfCropFor(
            PdfCropMode.MANUAL,
            PdfCropRect.FULL,
            PdfCropInsets(left = 0.95f, top = 0.95f, right = 0.95f, bottom = 0.95f),
        )
        assertEquals(0.2f, tight.left, 1e-4f)
        assertEquals(0.8f, tight.right, 1e-4f)
        assertTrue(tight.width >= PDF_CROP_MIN_SIDE - 1e-4f)
        assertTrue(tight.height >= PDF_CROP_MIN_SIDE - 1e-4f)
    }

    @Test
    fun cropRectsAreClampedAndNonFiniteValuesRecover() {
        val tidy = sanitizeCropRect(PdfCropRect(left = 0.96f, top = 0.96f, right = 0.98f, bottom = 0.98f))
        assertEquals(0.9f, tidy.left, 1e-4f)
        assertEquals(1f, tidy.right, 1e-4f)
        assertEquals(0.9f, tidy.top, 1e-4f)
        assertEquals(1f, tidy.bottom, 1e-4f)
        assertEquals(
            PdfCropRect.FULL,
            sanitizeCropRect(PdfCropRect(Float.NaN, Float.NaN, Float.NaN, Float.NaN)),
        )
    }

    @Test
    fun contentSmallerThanTheViewportIsCentred() {
        assertEquals(100f, pdfCenterPan(0f, 600f, 800f), 0.001f)
        assertEquals(70f, pdfCenterPan(-500f, 220f, 360f), 0.001f)
    }

    @Test
    fun contentTallerThanTheViewportKeepsLegalPanRange() {
        assertEquals(0f, pdfCenterPan(40f, 2000f, 800f), 0.001f)
        assertEquals(-1200f, pdfCenterPan(-5000f, 2000f, 800f), 0.001f)
        assertEquals(-500f, pdfCenterPan(-500f, 2000f, 800f), 0.001f)
    }
}
