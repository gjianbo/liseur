package com.chmouel.liseur.ui.pdf

import com.chmouel.liseur.data.settings.PdfTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfReadingTest {
    @Test fun textLayerUsesUpdatedAndroid12Through14OrNativeAndroid15() {
        assertTrue(!pdfTextSupported(30, 13))
        assertTrue(!pdfTextSupported(34, 12))
        assertTrue(pdfTextSupported(31, 13))
        assertTrue(pdfTextSupported(34, 14))
        assertTrue(pdfTextSupported(35, 0))
    }

    @Test fun followsAppUnlessOverridden() {
        assertEquals(PdfTone.SMART, PdfTone.resolve(PdfTone.FOLLOW_APP, dark = true))
        assertEquals(PdfTone.ORIGINAL, PdfTone.resolve(PdfTone.FOLLOW_APP, dark = false))
        assertEquals(PdfTone.ORIGINAL, PdfTone.resolve(PdfTone.ORIGINAL, dark = true))
        assertEquals(PdfTone.SMART, PdfTone.resolve(PdfTone.SMART, dark = false))
        assertEquals(PdfTone.SEPIA, PdfTone.resolve(PdfTone.SEPIA, dark = true))
    }

    @Test fun protectsColourAndDarkPagesButNotBlackTypeOnPaper() {
        val pixels = IntArray(48 * 32) { i ->
            when {
                i % 48 >= 16 -> 0xff3070a0.toInt()
                i % 4 == 0 -> 0xff000000.toInt()
                else -> 0xffffffff.toInt()
            }
        }
        val mask = protectedPdfRegions(pixels, 48, 32)
        for (y in 0 until 32) for (x in 0 until 48) {
            assertEquals(x >= 16, mask.any { x in it.left until it.right && y in it.top until it.bottom })
        }
        pixels.fill(0xff202020.toInt())
        assertEquals(listOf(PdfImageRun(0, 0, 48, 32)), protectedPdfRegions(pixels, 48, 32))
        pixels.fill(-1)
        // A single block of bright, saturated syntax must not keep the white paper around it.
        for (y in 0..15) for (x in 0..15) pixels[y * 48 + x] = 0xffee0022.toInt()
        assertTrue(protectedPdfRegions(pixels, 48, 32).isEmpty())
    }

    @Test fun keepsZoomedPageCoordinatesAndPlacesJumpBelowTopEdge() {
        assertEquals(-400f, pdfPanAfterResize(-400f, 1080, 1080), 0.01f)
        assertEquals(-800f, pdfPanAfterResize(-400f, 1080, 2160), 0.01f)
        assertEquals(0.65f, pdfJumpOffset(0.75f, 2000f, 1000), 0.001f)
        assertEquals(0f, pdfJumpOffset(0.04f, 2000f, 1000), 0.001f)
    }

    @Test fun placesMenuBelowFirstLineAndAboveLastLine() {
        assertTrue(pdfMenuY(5f, 45f, 60f, 1000f, 2f) > 105)
        assertTrue(pdfMenuY(800f, 855f, 60f, 1000f, 2f) + 128 < 860)
    }

    @Test fun shortChineseSelectionsDoNotFallBackToEnglish() {
        assertEquals("zh-Hans", pdfSelectionLanguage("模型", null))
        assertEquals("zh-Hans", pdfSelectionLanguage("机器学习", null))
        assertEquals("ja", pdfSelectionLanguage("日本", "ja"))
        assertEquals(null, pdfSelectionLanguage("code", "zh-Hans"))
    }
}
