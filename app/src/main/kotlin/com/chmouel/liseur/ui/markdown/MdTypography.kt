package com.chmouel.liseur.ui.markdown

import com.chmouel.liseur.data.settings.ReaderFontWeight
import com.chmouel.liseur.data.settings.ReaderPrefs
import com.chmouel.liseur.data.settings.ReaderTextAlign

/**
 * The reader's typography, in the units a stylesheet wants.
 *
 * These come from the same [ReaderPrefs] the EPUB reader writes, so a size set
 * in one reader is the size in the other. The conversion is the whole point:
 * the preferences are Readium's, and Readium's `fontSize` is a multiplier of
 * the publisher's size rather than a pixel count. Reading it as pixels is how
 * the Markdown reader ended up pinned at its minimum for every book — 1.34
 * became 1, which the clamp then raised to 12.
 *
 * Everything here is deliberately a plain value: the page is one HTML document,
 * so these travel into it as CSS custom properties and can be changed without
 * reloading it.
 */
data class MdTypography(
    /** Body text size, already multiplied out of [ReaderPrefs.fontSize]. */
    val fontPx: Double,
    val lineHeight: Double,
    val padHorizontalDp: Double,
    val padTopDp: Double,
    val padBottomDp: Double,
    /** A CSS `text-align` value. */
    val textAlign: String,
    /** A CSS `font-weight`, or null to leave the book's own weight alone. */
    val fontWeight: Int?,
    val letterSpacingEm: Double?,
    val wordSpacingEm: Double?,
    val paragraphSpacingEm: Double?,
    /** A CSS `hyphens` value, or null to leave it to the text's own justification. */
    val hyphens: String?,
    /**
     * Whether a body paragraph opens with an indent.
     *
     * The EPUB reader leaves this to the book's stylesheet, which is why there
     * is no such setting there; a Markdown chapter has no stylesheet but ours,
     * so the reader has to be able to ask.
     */
    val paragraphIndent: Boolean,
    /** Whether a code block wraps instead of scrolling sideways. */
    val wrapCode: Boolean,
    /** Whether the chapter's own first heading is drawn, given the footer names it too. */
    val hideChapterTitle: Boolean,
) {
    companion object {
        /** What a font size of 1.0 is worth in pixels. */
        const val BASE_FONT_PX = 16.0

        /** What the page used before it honoured the preference. */
        const val DEFAULT_LINE_HEIGHT = 1.7

        /** A `pageMargins` of 1.0, in dp on each side. */
        const val DEFAULT_HORIZONTAL_DP = 16.0

        /** [ReaderPrefs.DEFAULT_VERTICAL_MARGIN_DP], restated for the page. */
        const val DEFAULT_VERTICAL_DP = 12.0

        fun of(prefs: ReaderPrefs): MdTypography = MdTypography(
            fontPx = BASE_FONT_PX * prefs.fontSize,
            lineHeight = prefs.lineHeight ?: DEFAULT_LINE_HEIGHT,
            // Readium reads pageMargins as a multiple of its own side margin,
            // which is the only reading that keeps 0.0 at "no margin at all".
            padHorizontalDp = DEFAULT_HORIZONTAL_DP * (prefs.pageMargins ?: 1.0),
            padTopDp = prefs.topMargin ?: DEFAULT_VERTICAL_DP,
            padBottomDp = prefs.bottomMargin ?: DEFAULT_VERTICAL_DP,
            textAlign = if (prefs.textAlign == ReaderTextAlign.JUSTIFIED) "justify" else "start",
            fontWeight = when (prefs.fontWeight) {
                ReaderFontWeight.LIGHT -> 300
                ReaderFontWeight.NORMAL -> 400
                ReaderFontWeight.BOLD -> 700
                ReaderFontWeight.DEFAULT -> null
            },
            // Readium halves letter spacing on the way to CSS, so the same
            // stored value has to mean the same thing here.
            letterSpacingEm = prefs.letterSpacing?.div(2.0),
            wordSpacingEm = prefs.wordSpacing,
            paragraphSpacingEm = prefs.paragraphSpacing,
            hyphens = prefs.hyphens?.let { if (it) "auto" else "manual" },
            paragraphIndent = prefs.mdParagraphIndent,
            wrapCode = prefs.mdWrapCode,
            hideChapterTitle = prefs.mdHideChapterTitle,
        )
    }
}
