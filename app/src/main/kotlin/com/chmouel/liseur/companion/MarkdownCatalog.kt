package com.chmouel.liseur.companion

import org.jsoup.Jsoup

/** One chapter of a Markdown book, as the companion reads it. */
data class MarkdownChapter(val id: String, val title: String?, val html: String)

/** Where a passage sits in a Markdown book: the chapter, and the block inside it. */
data class MdPlace(val chapter: Int, val block: Int)

/**
 * A Markdown book's chapters and passages, for the companion.
 *
 * The EPUB catalogue streams a paginated publication and has to work out which
 * chapters a stretch of text may belong to. A Markdown chapter is one resource
 * and one chapter, so none of that ambiguity exists here: a passage belongs to
 * the chapter it came from, and [ChapterRange] says so in one line. What the
 * companion needs beyond that is the same — the chapters before the place asked
 * from, each with the text it holds.
 *
 * Only chapters strictly before the asked one are eligible, which is the same
 * rule the EPUB side follows: a lookup reads what the reader has already read,
 * never what is coming.
 */
class MarkdownCatalog(chapters: List<MarkdownChapter>) : BookCatalog<MdPlace> {

    private val chapters: List<MarkdownChapter> = chapters.toList()

    private val readingOrder: List<String> = this.chapters.map { it.id }

    override val map: ChapterMap = ChapterMap.of(
        readingOrder,
        this.chapters.map { TocNode(href = it.id, title = it.title) },
    )

    private val BLOCKS = listOf("p", "li", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "dd", "dt", "td")

    /** Passages are a pure function of the chapter's HTML, so each chapter is split once. */
    private val split: List<List<Passage<MdPlace>>> by lazy {
        this.chapters.mapIndexed { unit, chapter -> passagesIn(unit, chapter.html) }
    }

    override suspend fun scopeOf(place: MdPlace, translated: Boolean): AskingScope? {
        // Markdown has no translation of its own, so [translated] changes nothing here.
        if (place.chapter !in chapters.indices) return null
        return AskingScope(lo = place.chapter, count = map.chapterCount, until = null)
    }

    override suspend fun passagesBefore(scope: AskingScope): List<Passage<MdPlace>> =
        (0 until scope.lo.coerceAtMost(split.size))
            .flatMap { split[it] }
            .filter { Eligibility.allows(scope, it.range) }

    override suspend fun passagesOf(unit: Int): List<Passage<MdPlace>> = split.getOrElse(unit) { emptyList() }

    /**
     * The text of one chapter, block by block.
     *
     * Code is left out: a lookup is asked about a name or a term, and a listing
     * of source is neither, while it would dominate the corpus of a book about
     * programming. Everything a reader would call a sentence is kept.
     */
    private fun passagesIn(unit: Int, html: String): List<Passage<MdPlace>> {
        if (html.isBlank()) return emptyList()
        val body = Jsoup.parse(html).body()
        val blocks = body.select(BLOCKS.joinToString(", "))
            // Only the outermost block: a loose list writes <li><p>text</p></li>,
            // and taking both would send every such item twice.
            .filter { element -> element.parents().none { it.tagName() in BLOCKS || it.tagName() == "pre" } }
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
        return blocks.flatMapIndexed { index, text ->
            val parts = PassageText.split(text)
            parts.mapIndexed { part, piece ->
                Passage(
                    ref = PassageText.ref(unit, index, part.takeIf { parts.size > 1 }),
                    hash = PassageText.hash(piece),
                    resource = unit,
                    text = piece,
                    range = ChapterRange(unit, unit),
                    place = MdPlace(unit, index),
                )
            }
        }
    }
}
