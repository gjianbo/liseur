package com.chmouel.liseur.data.markdown

import com.vladsch.flexmark.ast.Code
import com.vladsch.flexmark.ast.FencedCodeBlock
import com.vladsch.flexmark.ast.HtmlBlockBase
import com.vladsch.flexmark.ast.HtmlInlineBase
import com.vladsch.flexmark.ast.IndentedCodeBlock
import com.vladsch.flexmark.ext.gfm.strikethrough.StrikethroughExtension
import com.vladsch.flexmark.ext.tables.TablesExtension
import com.vladsch.flexmark.html.HtmlRenderer
import com.vladsch.flexmark.parser.Parser
import com.vladsch.flexmark.util.data.MutableDataSet
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist
import java.util.UUID

/** Chapter HTML is always treated as untrusted, including previously imported books. */
internal object MdHtml {
    private val options = MutableDataSet().apply {
        set(Parser.EXTENSIONS, listOf(TablesExtension.create(), StrikethroughExtension.create()))
        set(HtmlRenderer.RENDER_HEADER_ID, true)
        set(HtmlRenderer.GENERATE_HEADER_ID, true)
    }
    private val parser = Parser.builder(options).build()
    private val renderer = HtmlRenderer.builder(options).build()
    private val math = Regex("""(?<![\\$])\$\$([\s\S]+?)\$\$|(?<![\\$])\$(?![\s$])([^\n$]+?)(?<![\s\\])\$(?![\d$])""")
    private val asset = Regex("""[a-f0-9]{12,64}\.(?:png|jpe?g|gif|svg|webp|bmp)""", RegexOption.IGNORE_CASE)
    private val chapter = Regex("""md://c_[a-f0-9]{12}(?:#[^\s]*)?""")
    private val cleaner = Cleaner(
        Safelist.relaxed()
            .addTags("details", "summary", "del", "s", "kbd", "sup", "sub")
            .addAttributes(":all", "id")
            .addAttributes("a", "href")
            .addAttributes("code", "class")
            .addAttributes("div", "class")
            .addAttributes("span", "class")
            .addAttributes("details", "open")
            .removeAttributes("img", "srcset")
            .removeProtocols("a", "href", "ftp", "http", "https", "mailto")
            .removeProtocols("img", "src", "http", "https"),
    )

    fun render(markdown: String, link: (String) -> String?, image: (String) -> String?): String {
        val protected = mutableListOf<IntRange>()
        val nodes = ArrayDeque<com.vladsch.flexmark.util.ast.Node>()
        nodes.add(parser.parse(markdown))
        while (nodes.isNotEmpty()) {
            val node = nodes.removeLast()
            when (node) {
                is Code, is FencedCodeBlock, is IndentedCodeBlock, is HtmlBlockBase, is HtmlInlineBase ->
                    protected += node.startOffset until node.endOffset
                else -> node.children.forEach(nodes::add)
            }
        }
        val token = "MDMATH" + UUID.randomUUID().toString().replace("-", "") + "X"
        val formulas = mutableListOf<Pair<Boolean, String>>()
        protected.sortBy { it.first }
        var index = 0
        val source = math.replace(markdown) { match ->
            while (index < protected.size && protected[index].last < match.range.first) index++
            if (index < protected.size && protected[index].first <= match.range.last) {
                match.value
            } else {
                val block = match.groups[1]
                formulas += (block != null) to (block ?: match.groups[2]!!).value.trim()
                token + formulas.lastIndex + "X"
            }
        }
        val body = Jsoup.parseBodyFragment(renderer.render(parser.parse(source)))
        body.select("a[href]").forEach { a ->
            link(a.attr("href"))?.let { a.attr("href", it) } ?: a.removeAttr("href")
        }
        body.select("img[src]").forEach { img ->
            image(img.attr("src"))?.let { img.attr("src", it) } ?: img.removeAttr("src")
        }
        val markers = Regex(token + """(\d+)X""")
        val htmlNodes = ArrayDeque<org.jsoup.nodes.Node>()
        htmlNodes.add(body.body())
        while (htmlNodes.isNotEmpty()) {
            val node = htmlNodes.removeLast()
            if (node is Element) node.childNodes().forEach(htmlNodes::add)
            if (node !is TextNode || !markers.containsMatchIn(node.wholeText)) continue
            val text = node.wholeText
            var cursor = 0
            for (match in markers.findAll(text)) {
                if (match.range.first > cursor) node.before(TextNode(text.substring(cursor, match.range.first)))
                val (block, tex) = formulas[match.groupValues[1].toInt()]
                node.before(Element("span").addClass(if (block) "math-block" else "math-inline").text(tex))
                cursor = match.range.last + 1
            }
            if (cursor < text.length) node.before(TextNode(text.substring(cursor)))
            node.remove()
        }
        return sanitize(body.body().html())
    }

    fun sanitize(html: String): String {
        val result = cleaner.clean(Jsoup.parseBodyFragment(html))
        result.outputSettings().prettyPrint(false)
        result.select("a[href]").forEach { a ->
            val url = a.attr("href")
            if (!url.startsWith('#') && !chapter.matches(url) && !isExternal(url)) a.removeAttr("href")
        }
        result.select("img").forEach { img ->
            if (!asset.matches(img.attr("src"))) img.removeAttr("src")
        }
        // Reserve reader IDs/classes and keep only the classes interpreted by the local renderers.
        result.select("[id]").filter { !it.normalName().matches(Regex("h[1-6]")) }.forEach { it.removeAttr("id") }
        result.select("[class]").forEach { element ->
            val classes = element.classNames().filterTo(mutableSetOf()) { name ->
                when (element.normalName()) {
                    "code" -> name.startsWith("language-") && name.matches(Regex("[a-zA-Z0-9_+.-]+"))
                    "div" -> name in setOf("mermaid", "math-block")
                    "span" -> name in setOf("math-block", "math-inline")
                    else -> false
                }
            }
            element.classNames(classes)
        }
        return result.body().html()
    }

    /**
     * How many diagrams the page's Mermaid renderer will be asked to draw in
     * `html`, counted by the same selector the page counts them with, so a
     * page turn can wait on what is slow to draw rather than a fixed time.
     *
     * [sanitize] is what keeps the classes this counts by, so `html` must be
     * the chapter as the page loads it, not the source it was rendered from.
     */
    fun mermaidCount(html: String): Int =
        runCatching {
            Jsoup.parseBodyFragment(html).select(".mermaid, pre > code.language-mermaid").size
        }.getOrDefault(0)

    fun isExternal(url: String): Boolean =
        runCatching {
            val parsed = java.net.URI(url)
            parsed.scheme?.lowercase() in setOf("https", "http") && parsed.host != null && parsed.userInfo == null
        }.getOrDefault(false)
}
