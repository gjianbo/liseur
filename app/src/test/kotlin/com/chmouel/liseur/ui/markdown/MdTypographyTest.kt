package com.chmouel.liseur.ui.markdown

import com.chmouel.liseur.data.settings.ReaderFont
import com.chmouel.liseur.data.settings.ReaderFontWeight
import com.chmouel.liseur.data.settings.ReadingFont
import com.chmouel.liseur.data.settings.ReaderPrefs
import com.chmouel.liseur.data.settings.ReaderTextAlign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The conversion from Readium's preferences to what the page's stylesheet wants.
 *
 * The bug this guards is not subtle: `ReaderPrefs.fontSize` is a multiplier
 * (0.6–2.5), and reading it as a pixel count meant `toInt()` produced 0–2 for
 * every possible setting, which a clamp then raised to 12. Every Markdown book
 * was drawn at the smallest size the reader allowed, whatever the reader had
 * chosen.
 */
class MdTypographyTest {

    private fun type(prefs: ReaderPrefs) = MdTypography.of(prefs)

    @Test
    fun aFontSizeIsAMultiplierNotAPixelCount() {
        val default = type(ReaderPrefs())
        assertEquals(MdTypography.BASE_FONT_PX * ReaderPrefs.DEFAULT_FONT_SIZE, default.fontPx, 0.001)
        // Above the base size, which reading 1.34 as pixels never was.
        assert(default.fontPx > MdTypography.BASE_FONT_PX)

        val bigger = type(ReaderPrefs(fontSize = 2.0))
        assertEquals(2.0 * MdTypography.BASE_FONT_PX, bigger.fontPx, 0.001)
    }

    @Test
    fun theSmallestSizeStillDrawsText() {
        val smallest = type(ReaderPrefs(fontSize = ReaderPrefs.MIN_FONT_SIZE))
        assertEquals(ReaderPrefs.MIN_FONT_SIZE * MdTypography.BASE_FONT_PX, smallest.fontPx, 0.001)
        assert(smallest.fontPx > 0)
    }

    @Test
    fun pageMarginsAreAMultipleOfTheSideMargin() {
        assertEquals(MdTypography.DEFAULT_HORIZONTAL_DP, type(ReaderPrefs()).padHorizontalDp, 0.001)
        // 0.0 is a real choice — the sheet offers it — and means no margin.
        assertEquals(0.0, type(ReaderPrefs(pageMargins = 0.0)).padHorizontalDp, 0.001)
        assertEquals(
            MdTypography.DEFAULT_HORIZONTAL_DP * 2.0,
            type(ReaderPrefs(pageMargins = 2.0)).padHorizontalDp,
            0.001,
        )
    }

    @Test
    fun verticalMarginsAreDpAlready() {
        assertEquals(MdTypography.DEFAULT_VERTICAL_DP, type(ReaderPrefs()).padTopDp, 0.001)
        assertEquals(32.0, type(ReaderPrefs(topMargin = 32.0)).padTopDp, 0.001)
        assertEquals(0.0, type(ReaderPrefs(bottomMargin = 0.0)).padBottomDp, 0.001)
    }

    @Test
    fun lineHeightFallsBackToWhatThePageUsedBefore() {
        assertEquals(MdTypography.DEFAULT_LINE_HEIGHT, type(ReaderPrefs()).lineHeight, 0.001)
        assertEquals(1.2, type(ReaderPrefs(lineHeight = 1.2)).lineHeight, 0.001)
    }

    @Test
    fun justificationIsTheOnlyAlignmentThatChangesTheText() {
        assertEquals("start", type(ReaderPrefs(textAlign = ReaderTextAlign.DEFAULT)).textAlign)
        assertEquals("start", type(ReaderPrefs(textAlign = ReaderTextAlign.RAGGED)).textAlign)
        assertEquals("justify", type(ReaderPrefs(textAlign = ReaderTextAlign.JUSTIFIED)).textAlign)
    }

    @Test
    fun anUnsetFontWeightLeavesTheBooksOwnWeight() {
        assertNull(type(ReaderPrefs(fontWeight = ReaderFontWeight.DEFAULT)).fontWeight)
        assertEquals(300, type(ReaderPrefs(fontWeight = ReaderFontWeight.LIGHT)).fontWeight)
        assertEquals(400, type(ReaderPrefs(fontWeight = ReaderFontWeight.NORMAL)).fontWeight)
        assertEquals(700, type(ReaderPrefs(fontWeight = ReaderFontWeight.BOLD)).fontWeight)
    }

    @Test
    fun letterSpacingIsHalvedTheWayReadiumHalvesIt() {
        assertEquals(0.1, type(ReaderPrefs(letterSpacing = 0.2)).letterSpacingEm!!, 0.0001)
    }

    @Test
    fun theFontIsTheOneTheEpubReaderWrites() {
        assertEquals("Literata", type(ReaderPrefs()).fontFamily)
        assertEquals("Inter", type(ReaderPrefs(font = ReadingFont.Bundled(ReaderFont.INTER))).fontFamily)
        assertNull(type(ReaderPrefs(font = ReadingFont.Bundled(ReaderFont.PUBLISHER))).fontFamily)
    }

    @Test
    fun theBundledFacesAreDeclaredForTheStylesheet() {
        val faces = type(ReaderPrefs()).fontFaces
        assert(faces.any { it.family == "Literata" && it.url == "/fonts/Literata.ttf" && !it.italic })
        assert(faces.any { it.family == "Literata" && it.url == "/fonts/Literata-Italic.ttf" && it.italic })
        assert(faces.any { it.family == "Atkinson Hyperlegible" && it.weightMin == 700 && it.weightMax == 700 })
    }

    @Test
    fun hyphenationIsLeftAloneUntilTheReaderAsksForIt() {
        assertNull(type(ReaderPrefs(hyphens = null)).hyphens)
        assertEquals("auto", type(ReaderPrefs(hyphens = true)).hyphens)
        assertEquals("manual", type(ReaderPrefs(hyphens = false)).hyphens)
    }
}
