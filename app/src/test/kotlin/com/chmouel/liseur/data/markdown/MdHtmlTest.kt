package com.chmouel.liseur.data.markdown

import java.io.File
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MdHtmlTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun keepsHeadingsAndLinkFragmentsWithLocalImagesOnly() {
        val chapter = "md://c_123456789abc#details"
        val png = "a".repeat(64) + ".png"
        val source = """
            # Details

            [Chapter](../chapter.md#details)

            <img src="assets/cover.png" alt="Cover">

            ![Remote](https://example.org/pixel.png)
        """.trimIndent()
        val html = MdHtml.render(source, link = { chapter }, image = { it.takeIf { it == "assets/cover.png" }?.let { png } })
        val body = Jsoup.parseBodyFragment(html)
        assertEquals("details", body.selectFirst("h1")?.id())
        assertEquals(chapter, body.selectFirst("a")?.attr("href"))
        assertEquals(listOf(png), body.select("img[src]").eachAttr("src"))
    }

    @Test
    fun retainsTexMarkersAndPreservesCodeFences() {
        val source = """
            A fraction: ${'$'}\frac{1}{2}${'$'}.

            ${'$'}${'$'}x^2${'$'}${'$'}

            ```text
            [label](chapter.md) ${'$'}\frac{1}{2}${'$'}
            ```

            ```mermaid
            graph TD
            A --> B
            ```
        """.trimIndent()
        val html = Jsoup.parseBodyFragment(MdHtml.render(source, link = { null }, image = { null }))
        assertEquals("\\frac{1}{2}", html.selectFirst(".math-inline")?.text())
        assertEquals("x^2", html.selectFirst(".math-block")?.text())
        assertTrue(html.selectFirst("code.language-text")?.text().orEmpty().contains("[label](chapter.md)"))
        assertTrue(html.selectFirst("code.language-mermaid")?.text().orEmpty().contains("A --> B"))
    }

    @Test
    fun stripsActiveContentFromPreviouslyImportedHtml() {
        val html = MdHtml.sanitize("""
            <script>discard</script>
            <iframe src="https://example.org/"></iframe>
            <img src="https://example.org/pixel" srcset="https://example.org/other" onerror="discard">
            <a href="javascript:void(0)">Discard target</a>
            <a href="https://example.org/guide">Keep target</a>
            <details open><summary>Keep details</summary></details>
        """.trimIndent())
        val page = Jsoup.parseBodyFragment(html)
        assertTrue(page.select("script, iframe, [onerror], [srcset], img[src]").isEmpty())
        assertEquals(listOf("https://example.org/guide"), page.select("a[href]").eachAttr("href"))
        assertFalse(page.select("details summary").isEmpty())
    }

    @Test
    fun countsDiagramsThePageWillDraw() {
        val source = buildString {
            repeat(3) {
                appendLine("\n```mermaid")
                appendLine("graph TD")
                appendLine("A --> B")
                appendLine("```")
            }
            appendLine("\n```text")
            appendLine("not a diagram")
            appendLine("```")
        }
        val html = MdHtml.render(source, link = { null }, image = { null })
        assertEquals(3, MdHtml.mermaidCount(html))
        // A diagram the reader was given as HTML rather than a fence, and
        // plain prose, so a turn waits on neither more nor less than the page
        // will draw.
        assertEquals(1, MdHtml.mermaidCount(MdHtml.sanitize("""<div class="mermaid">graph TD</div>""")))
        assertEquals(0, MdHtml.mermaidCount(MdHtml.sanitize("<p>plain</p>")))
    }

    @Test
    fun bookPathsCannotEscapeTheImportRoot() {
        val root = files.newFolder("book")
        val nested = File(root, "nested").apply { mkdir() }
        val image = File(root, "cover.png").apply { writeText("fixture") }
        assertEquals(image.canonicalFile, MdImporter.contained(root, "${nested.name}/../cover.png"))
        assertNull(MdImporter.contained(root, "../outside.png"))
        assertNull(MdImporter.contained(root, "/outside.png"))
        assertNull(MdImporter.contained(root, "..\\outside.png"))
    }
}
