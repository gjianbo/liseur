package com.chmouel.liseur.ui.markdown

import com.chmouel.liseur.data.markdown.MdAnchorRef
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.settings.ReaderPrefs
import com.chmouel.liseur.data.settings.ReaderTheme
import java.io.File

/** Immutable view state for the Markdown reader. */
data class MdReaderUiState(
    val title: String = "",
    val chapters: List<MdChapter> = emptyList(),
    val currentChapterId: String? = null,
    val currentTitle: String? = null,
    val currentHtml: String? = null,
    val assetDir: File,
    /** Size, spacing and margins, from the same preferences the EPUB reader writes. */
    val typography: MdTypography = MdTypography.of(ReaderPrefs()),
    /** The reader's resolved theme (all EPUB presets/custom themes apply here). */
    val theme: ReaderTheme = ReaderTheme.Default,
    /** How much to dim images on this page; 1.0 leaves them alone. */
    val imageDim: Float = 1f,
    val selectedText: String? = null,
    val selectedAnchor: String = "",
    /** Selection centre-x / bottom-y in dp, for placing the action bar near it. */
    val selectionX: Float = 0f,
    val selectionY: Float = 0f,
    /** Selected passages saved as notes/highlights in this chapter, for display. */
    val marks: List<String> = emptyList(),
    val anchoredMarks: List<MdVisualMark> = emptyList(),
    val jumpAnchor: String? = null,
    /** Saved position within the chapter, used when restoring without a usable anchor. */
    val resumeChapterFraction: Double? = null,
    val position: Double = 0.0,
    /**
     * A passage the page should scroll to, once.
     *
     * Set when the reader opens a mark from the notebook: the chapter is already
     * loaded, so the page moves instead of being rebuilt. Cleared by the reader
     * once it has scrolled, so returning to the same passage later still works.
     */
    val jumpToText: String? = null,
    /**
     * The words [jumpAnchor] sits on, when the mark knows them.
     *
     * Carried beside the anchor rather than inside it because the anchor is
     * what the page has always taken; this is the second chance for when the
     * chapter has been rendered again and the offset no longer lands.
     */
    val jumpRef: MdAnchorRef = MdAnchorRef(),
    /** Which time [jumpToText] appears in the chapter, so a repeated word opens the right one. */
    val jumpOccurrence: Int = 0,
    /**
     * A synced-in mark whose jump may only land on its own anchor or quoted
     * block, never on the same words elsewhere in the chapter.
     */
    val jumpExact: Boolean = false,
    /**
     * The sentence being read aloud, when the voice is on this page.
     *
     * Held apart from [jumpRef] because it outlives one jump: the page keeps
     * the tint until the voice moves on, while [jumpRef] belongs to a scroll
     * that has already happened.
     */
    val spokenRef: MdAnchorRef? = null,
) {
    /** What the WebView has to be reloaded for: the chapter, and nothing else. */
    val pageKey: MdPageKey get() = MdPageKey(currentChapterId, currentHtml, typography.fontFaces)
}

/**
 * Everything that changes what a chapter's page holds from the ground up.
 *
 * Nothing else is in here, because a chapter is a single page: reloading it puts
 * the reader back at its top, which is exactly what they were reading. Every
 * other change is written into the document already on screen —
 *
 * - [MdReaderUiState.marks] by [MdWebView.applyMarks],
 * - [MdReaderUiState.typography] by [MdWebView.applyTypography],
 * - [MdReaderUiState.theme] by [MdWebView.applyTheme].
 *
 * A test pins all three.
 */
data class MdPageKey(
    val chapterId: String?,
    val html: String?,
    /** A new face to declare means a new stylesheet, which means a new page. */
    val fontFaces: List<MdFontFace> = emptyList(),
)

/** Actions from the floating selection bar, handled by MdReaderActivity. */
sealed interface MdSelectionAction {
    data class Selected(
        val text: String,
        val anchor: String,
        val x: Float,
        val y: Float,
        /** The block and the words around the passage, for the re-render case. */
        val ref: MdAnchorRef = MdAnchorRef(),
    ) : MdSelectionAction
    data object Note : MdSelectionAction
    data object Copy : MdSelectionAction
    data object Search : MdSelectionAction
    data object Share : MdSelectionAction
    data object Bookmark : MdSelectionAction
    data class Highlight(val tint: com.chmouel.liseur.reader.annotations.HighlightTint) : MdSelectionAction
    data object Translate : MdSelectionAction
    data object Explain : MdSelectionAction
    data object ReadAloud : MdSelectionAction
    data object Dictionary : MdSelectionAction
    /** The bar was dismissed without picking an action (tap outside). */
    data object Dismiss : MdSelectionAction
}

/**
 * Whether the block on screen already carries a bookmark.
 *
 * A bookmark is stored against the anchor of the position it was made at, and
 * that anchor ends in a fraction of the block ("b:21:0.375"). Comparing whole
 * anchors would only ever match a scroll offset that has already moved on, so
 * the comparison stops at the block: the ribbon then stays filled while the
 * bookmarked block is on screen and empties once it scrolls away.
 */
internal fun isBookmarkedHere(
    bookmarks: List<com.chmouel.liseur.data.markdown.MdBookmark>,
    chapterId: String?,
    anchor: String?,
): Boolean {
    if (chapterId == null || anchor == null) return false
    val block = anchor.substringBeforeLast(':')
    return bookmarks.any { it.chapterId == chapterId && it.anchor.substringBeforeLast(':') == block }
}
