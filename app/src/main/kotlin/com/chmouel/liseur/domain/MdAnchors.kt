package com.chmouel.liseur.domain

import com.chmouel.liseur.data.markdown.MdAnchorRef
import com.chmouel.liseur.reader.progress.ExactLocatorAnchor
import com.chmouel.liseur.reader.progress.ViewportTextAnchor
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType

/**
 * A stored anchor, said in the EPUB reader's words.
 *
 * `data/markdown` keeps an [MdAnchorRef] as four plain columns and never a
 * `Locator` (ADR 83). This is the one place that turns one into the other, for
 * the callers that speak Readium — today that is the annotation backup, which
 * has one file format for both readers and so needs a Markdown mark to look
 * like a `BookAnnotation`.
 *
 * The href names a resource Readium will never open, which is the point: it
 * only has to be unique and stable, so two chapters cannot be mistaken for each
 * other. It needs the leading slash — Readium's `Url` is a path relative to a
 * publication root and refuses a bare `md/...` (found by `MdAnchorSpikeTest`).
 */
object MdAnchors {

    fun href(bookId: String, chapterId: String): String = "/md/$bookId/$chapterId"

    /**
     * The locator for [ref], or null when the mark cannot be said in words.
     *
     * A mark stored before the anchors existed has no selector and no quote, and
     * there is nothing to build: its offset is the only thing known about it.
     */
    fun locator(bookId: String, chapterId: String, ref: MdAnchorRef): Locator? {
        if (ref.selector.isNullOrBlank() || !ref.hasQuote) return null
        val href = Url(href(bookId, chapterId)) ?: return null
        return ExactLocatorAnchor.mark(
            Locator(href = href, mediaType = MediaType.XHTML),
            ViewportTextAnchor(
                cssSelector = ref.selector,
                before = ref.before.orEmpty(),
                highlight = ref.highlight.orEmpty(),
                after = ref.after.orEmpty(),
            ),
        )
    }
}
