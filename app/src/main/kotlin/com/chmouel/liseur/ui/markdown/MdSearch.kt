package com.chmouel.liseur.ui.markdown

import com.chmouel.liseur.data.markdown.MdChapter
import org.jsoup.Jsoup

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
 * The chapter HTML is parsed rather than its Markdown, because that is what the
 * reader shows and what the page will be searched in when a hit is tapped: a
 * match the reader cannot see would be a result that goes nowhere.
 *
 * [occurrence] counts from the start of each chapter and steps one character at
 * a time, which is how `MD_FIND` counts — overlapping matches included. The two
 * have to agree or the second hit lands on the first.
 */
internal fun searchChapters(
    chapters: List<MdChapter>,
    query: String,
    limit: Int = MAX_SEARCH_HITS,
): List<MdSearchHit> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    val hits = ArrayList<MdSearchHit>()
    for (chapter in chapters) {
        if (hits.size >= limit) break
        val text = Jsoup.parseBodyFragment(chapter.html).text()
        var from = 0
        var occurrence = 0
        while (hits.size < limit) {
            val at = text.indexOf(needle, from, ignoreCase = true)
            if (at < 0) break
            hits += MdSearchHit(chapter.chapterId, chapter.title, occurrence, snippet(text, at, needle.length))
            occurrence++
            from = at + 1
        }
    }
    return hits
}

private fun snippet(text: String, at: Int, length: Int): String {
    val start = (at - SNIPPET_CONTEXT).coerceAtLeast(0)
    val end = (at + length + SNIPPET_CONTEXT).coerceAtMost(text.length)
    val lead = if (start > 0) "…" else ""
    val trail = if (end < text.length) "…" else ""
    return lead + text.substring(start, end).replace(WHITESPACE, " ") + trail
}
