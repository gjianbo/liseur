package com.chmouel.liseur.ui.markdown

import com.chmouel.liseur.data.markdown.MdAnchorRef
import com.chmouel.liseur.domain.MdAnchors
import com.chmouel.liseur.reader.progress.ExactLocatorAnchor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Whether the EPUB reader's text anchor can be built for a Markdown chapter.
 *
 * The plan in [ADR 83](../../../../../../../docs/adr/0083-markdown-anchors-survive-a-rerender.md)
 * rests on one assumption: a `Locator` naming a chapter Readium will never
 * open is still a `Locator`, and the anchor written into it is read back by
 * `ExactLocatorAnchor` exactly as it would be for an EPUB resource. If that
 * is false, the storage design has to change, so it is asked before any
 * column is added.
 *
 * Robolectric is here for `Url` alone, which is backed by `android.net.Uri`
 * and returns null without one — the same reason `LinkTapsTest` runs this way.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdAnchorSpikeTest {

    private val ref = MdAnchorRef(
        selector = "body > p:nth-of-type(3)",
        before = "上一句的结尾",
        highlight = "被标注的这一句",
        after = "下一句的开头",
    )

    @Test
    fun anAnchorWrittenForAMarkdownChapterReadsBackAsExact() {
        val locator = requireNotNull(MdAnchors.locator("book-1", "chapter-2", ref))

        assertTrue(ExactLocatorAnchor.isExact(locator))
        val anchor = requireNotNull(ExactLocatorAnchor.anchorIn(locator))
        assertEquals(ref.selector, anchor.cssSelector)
        assertEquals(ref.highlight, anchor.highlight)
        assertEquals(ref.before, anchor.before)
        assertEquals(ref.after, anchor.after)
    }

    @Test
    fun theAnchorSurvivesTheJsonRoundTripTheDatabaseWillPutItThrough() {
        val locator = requireNotNull(MdAnchors.locator("book-1", "chapter-2", ref))
        val parsed = Locator.fromJSON(JSONObject(locator.toJSON().toString()))

        assertTrue(ExactLocatorAnchor.isExact(parsed))
        assertEquals(ref.highlight, ExactLocatorAnchor.anchorIn(parsed)?.highlight)
    }

    @Test
    fun aMarkWithNoWordsHasNoLocator() {
        // A row written before the anchors existed: its offset is all there is,
        // and building a locator for it would claim a quote nobody stored.
        assertNull(MdAnchors.locator("book-1", "chapter-2", MdAnchorRef()))
        assertNull(MdAnchors.locator("book-1", "chapter-2", MdAnchorRef(selector = "body > p:nth-of-type(1)")))
    }

    @Test
    fun twoChaptersNeverAgreeEvenOnTheSameWords() {
        val one = requireNotNull(MdAnchors.locator("book-1", "chapter-2", ref))
        val other = requireNotNull(MdAnchors.locator("book-1", "chapter-3", ref))

        assertEquals(false, ExactLocatorAnchor.agreement(one.toJSON().toString(), other.toJSON().toString()))
    }

    @Test
    fun theHrefIsAResourcePathReadiumWillAccept() {
        // The leading slash is not decoration: `Url("md/...")` is null, and a
        // null href would have made every locator null and every mark unfound.
        assertEquals("/md/book-1/chapter-2", MdAnchors.href("book-1", "chapter-2"))
        assertTrue(Url(MdAnchors.href("book-1", "chapter-2")) != null)
    }

    @Test
    fun aLocatorBuiltFromNothingIsNotExact() {
        val plain = Locator(
            href = requireNotNull(Url("/md/book-1/chapter-2")),
            mediaType = MediaType.XHTML,
        )

        assertFalse(ExactLocatorAnchor.isExact(plain))
    }
}
