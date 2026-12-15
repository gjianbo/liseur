package com.chmouel.liseur.ui.markdown

import com.chmouel.liseur.data.markdown.MdChapter
import kotlin.math.roundToInt
import org.jsoup.Jsoup
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.services.search.search

/** One place a query appears, and enough of the words around it to recognise. */
internal data class MdSearchHit(
    val chapterId: String,
    val chapterTitle: String,
    /** Which time the query appears in this chapter, from 0, so a tap lands on this one and not the first. */
    val occurrence: Int,
    /** The query with [SNIPPET_CONTEXT] characters either side. */
    val snippet: String,
)

/** Characters of context kept on each side of a hit. */
private const val SNIPPET_CONTEXT = 28

/** Whitespace runs in a parsed chapter, collapsed so a snippet reads as one line. */
private val WHITESPACE = Regex("\\s+")

/** How many hits one search returns before stopping; a reader scrolls a dialog, not a database. */
internal const val MAX_SEARCH_HITS = 100

/**
 * Every place [query] appears, in reading order.
 *
 * Readium's own StringSearchService reads the in-memory publication
 * (mdPublicationOf) — the same search the EPUB reader runs, not a second
 * search written for Markdown. Its text is the chapter HTML's body text,
 * which is what the reader sees and what the page will be searched in when a
 * hit is tapped: a match the reader cannot see would be a result that goes
 * nowhere.
 *
 * [occurrence] counts from the start of each chapter and steps one character at
 * a time, which is how `MD_FIND` counts — overlapping matches included. The two
 * have to agree or the second hit lands on the first.
 */
@OptIn(ExperimentalReadiumApi::class)
internal suspend fun searchChapters(
    chapters: List<MdChapter>,
    query: String,
    limit: Int = MAX_SEARCH_HITS,
): List<MdSearchHit> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    val publication = mdPublicationOf(chapters) ?: return emptyList()
    val iterator = publication.search(needle) ?: return emptyList()
    val hits = ArrayList<MdSearchHit>()
    try {
        while (hits.size < limit) {
            val result = iterator.next()
            if (result.isFailure) break
            val page = result.getOrNull() ?: break
            for (locator in page.locators) {
                if (hits.size >= limit) break
                val chapterId = chapterIdOf(locator) ?: continue
                val chapter = chapters.firstOrNull { it.chapterId == chapterId } ?: continue
                hits += MdSearchHit(
                    chapterId = chapterId,
                    chapterTitle = chapter.title,
                    occurrence = occurrenceOf(chapter, locator, needle),
                    snippet = snippetOf(locator.text),
                )
            }
        }
    } finally {
        iterator.close()
    }
    return hits
}

/**
 * Which occurrence of the query the hit is, counted the way `MD_FIND` counts:
 * stepping one character, overlapping matches included.
 *
 * Readium's search returns non-overlapping matches only (ICU skips the rest of
 * a match), so its order is not the page's count: in "aaaa" the second match
 * starts at index 2, and the page calls that occurrence 2, not 1. The locator's
 * `progression` is the match's character offset over the chapter text, which
 * is where this counts from.
 */
private fun occurrenceOf(chapter: MdChapter, locator: Locator, needle: String): Int {
    val text = Jsoup.parseBodyFragment(chapter.html).text()
    val start = ((locator.locations.progression ?: 0.0) * text.length).roundToInt()
        .coerceIn(0, text.length)
    var count = 0
    var from = 0
    while (true) {
        val at = text.indexOf(needle, from, ignoreCase = true)
        if (at < 0 || at >= start) return count
        count++
        from = at + 1
    }
}

private fun snippetOf(text: Locator.Text): String {
    val before = text.before.orEmpty()
    val after = text.after.orEmpty()
    val lead = if (before.length > SNIPPET_CONTEXT) "…" else ""
    val trail = if (after.length > SNIPPET_CONTEXT) "…" else ""
    return (lead + before.takeLast(SNIPPET_CONTEXT) + text.highlight.orEmpty() + after.take(SNIPPET_CONTEXT) + trail)
        .replace(WHITESPACE, " ")
}
