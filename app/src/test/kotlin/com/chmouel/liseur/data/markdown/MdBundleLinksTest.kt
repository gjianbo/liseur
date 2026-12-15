package com.chmouel.liseur.data.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The chapter-link rewrite, in both directions, over the paths a GitBook
 * actually uses.
 *
 * The link is a `md://` URL carrying a source path for the length of one
 * archive, so it has to survive the characters a path may hold — a space in
 * "Chapter 1.md" is ordinary, and a link that half-matched would leave a
 * downloaded book's cross-chapter links pointing at nothing.
 */
class MdBundleLinksTest {

    private val chapterId = "c_0123456789ab"

    @Test
    fun `a plain path survives the round trip`() {
        val html = """<a href="md://$chapterId">x</a>"""

        val exported = MdBundle.rewriteLinks(html, mapOf(chapterId to "deploy/run.md"))
        assertEquals("""<a href="md://deploy/run.md">x</a>""", exported)

        val restored = MdBundle.restoreLinks(exported, mapOf("deploy/run.md" to chapterId))
        assertEquals(html, restored)
    }

    @Test
    fun `a path with a space survives the round trip`() {
        val path = "Chapter 1.md"
        val html = """<a href="md://$chapterId">x</a>"""

        val exported = MdBundle.rewriteLinks(html, mapOf(chapterId to path))
        val restored = MdBundle.restoreLinks(exported, mapOf(path to chapterId))

        assertEquals(html, restored)
    }

    @Test
    fun `a fragment after the path survives the round trip`() {
        val path = "Chapter 1.md"
        val html = """<a href="md://$chapterId#section-two">x</a>"""

        val exported = MdBundle.rewriteLinks(html, mapOf(chapterId to path))
        val restored = MdBundle.restoreLinks(exported, mapOf(path to chapterId))

        assertEquals(html, restored)
    }

    @Test
    fun `a path with a hash in its name is not mistaken for a fragment`() {
        val path = "notes#2.md"
        val html = """<a href="md://$chapterId">x</a>"""

        val exported = MdBundle.rewriteLinks(html, mapOf(chapterId to path))
        val restored = MdBundle.restoreLinks(exported, mapOf(path to chapterId))

        assertEquals(html, restored)
    }

    @Test
    fun `a link that names an unknown id is left alone`() {
        val html = """<a href="md://c_ffffffffffff">x</a>"""
        assertEquals(html, MdBundle.rewriteLinks(html, emptyMap()))
    }

    @Test
    fun `a path outside ascii survives the round trip`() {
        val path = "第一章/入门.md"
        val html = """<a href="md://$chapterId">x</a>"""

        val exported = MdBundle.rewriteLinks(html, mapOf(chapterId to path))
        assertTrue(
            "the href must not carry raw multibyte characters: $exported",
            exported.all { it.code < 0x80 },
        )
        assertEquals(html, MdBundle.restoreLinks(exported, mapOf(path to chapterId)))
    }

    @Test
    fun `a path that already holds a percent survives the round trip`() {
        val path = "50% off.md"
        val html = """<a href="md://$chapterId">x</a>"""

        val exported = MdBundle.rewriteLinks(html, mapOf(chapterId to path))
        assertEquals(html, MdBundle.restoreLinks(exported, mapOf(path to chapterId)))
    }
}
