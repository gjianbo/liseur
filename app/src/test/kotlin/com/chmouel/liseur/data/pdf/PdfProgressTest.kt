package com.chmouel.liseur.data.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfProgressTest {
    @Test
    fun pageProgressMatchesTheScrubberAndReachesTheEndOfShortBooks() {
        assertEquals(0.0, pdfProgression(0, 0), 0.0)
        assertEquals(1.0, pdfProgression(0, 1), 0.0)
        assertEquals(0.0, pdfProgression(0, 3), 0.0)
        assertEquals(0.5, pdfProgression(1, 3), 0.0)
        for (count in listOf(2, 3, 13, 30, 65)) {
            assertEquals(1.0, pdfProgression(count - 1, count), 0.0)
        }
    }
}
