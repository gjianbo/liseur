package com.chmouel.liseur.data.markdown

/**
 * Where a Markdown mark sits, in words rather than in offsets.
 *
 * The EPUB reader keeps the same four things in a Readium `Locator`
 * (`ExactLocatorAnchor.ViewportTextAnchor`): the block, and the words on
 * either side of the passage. It is the shape a highlight survives a reflow
 * with, and Markdown needs it for the same reason — its anchor is a character
 * offset into the rendered chapter, which moves when the chapter is rendered
 * again (ADR 83).
 *
 * Deliberately not a `Locator`. This package depends on Room and nothing else,
 * and a `Locator` naming a chapter Readium will never open is a lie that would
 * then be written to disk. `ui/markdown/MdAnchors.kt` builds one when the
 * reader actually needs to locate a mark.
 */
data class MdAnchorRef(
    /** CSS selector of the block the passage sits in; null on marks made before it was stored. */
    val selector: String? = null,
    /** The block's text just before the passage, last 32 code points. */
    val before: String? = null,
    /** The passage itself, first 64 code points. */
    val highlight: String? = null,
    /** The block's text just after the passage, first 32 code points. */
    val after: String? = null,
) {
    /** Whether this names the words it sits on, rather than only the block. */
    val hasQuote: Boolean get() = !highlight.isNullOrBlank()

    /** Nothing worth storing: the row's offset is all there is. */
    val isBlank: Boolean get() = selector.isNullOrBlank() && !hasQuote
}

/** The highlight of a note is [MdNote.selectedText], so it is not stored twice. */
internal fun MdNote.anchorRef(): MdAnchorRef =
    MdAnchorRef(selector = selector, before = quoteBefore, highlight = selectedText, after = quoteAfter)

/** The passage of a ribbon is [MdBookmark.text]. */
internal fun MdBookmark.anchorRef(): MdAnchorRef =
    MdAnchorRef(selector = selector, before = quoteBefore, highlight = text, after = quoteAfter)

internal fun MdProgress.anchorRef(): MdAnchorRef =
    MdAnchorRef(selector = selector, before = quoteBefore, highlight = quoteHighlight, after = quoteAfter)
