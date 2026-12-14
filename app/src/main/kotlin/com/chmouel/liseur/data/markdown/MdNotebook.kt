package com.chmouel.liseur.data.markdown

/**
 * A Markdown book's marks as Markdown, ready to be shared.
 *
 * The shape is the EPUB reader's (`domain/NotebookExport.kt`): a heading for
 * the book, one per chapter, passages as block quotes and the reader's own
 * words underneath. Two readers, one export — a person who exports from both
 * should not have to learn two layouts.
 *
 * Written here rather than by converting to `BookAnnotation` first. A Markdown
 * mark has no locator to fill in, and its place in the book comes from
 * `md_chapter.order_sort` rather than from a progression, which is the better
 * order of the two: chapters are a tree, not a percentage.
 */
fun exportMdNotebookMarkdown(
    title: String,
    author: String?,
    chapters: List<MdChapter>,
    notes: List<MdNote>,
    bookmarks: List<MdBookmark>,
): String {
    val out = StringBuilder()
    out.append("# ").append(title.ifBlank { "Untitled" }).append('\n')
    if (!author.isNullOrBlank()) out.append('\n').append('*').append(author).append('*').append('\n')

    val order = chapters.associate { it.chapterId to it.orderSort }
    val marks = buildList {
        notes.forEach { add(Mark(it.chapterId, it.chapter, it.createdAt, it.kind, it.selectedText, it.note)) }
        bookmarks.forEach { add(Mark(it.chapterId, it.chapter, it.createdAt, BOOKMARK, it.text, null)) }
    }.sortedWith(
        // Reading order first, then when it was written: a chapter's marks read
        // top to bottom, and two marks made in the same minute keep their order.
        compareBy({ order[it.chapterId] ?: Int.MAX_VALUE }, { it.createdAt }),
    )

    var chapter: String? = NO_CHAPTER_YET
    for (mark in marks) {
        if (mark.chapter != chapter) {
            chapter = mark.chapter
            out.append("\n## ").append(chapter?.takeIf { it.isNotBlank() } ?: "Elsewhere").append('\n')
        }
        out.append('\n')
        if (mark.kind == BOOKMARK) {
            out.append("- Bookmark").append('\n')
            continue
        }
        mark.passage?.takeIf { it.isNotBlank() }?.let { text ->
            text.trim().lines().forEach { out.append("> ").append(it.trim()).append('\n') }
        }
        mark.note?.takeIf { it.isNotBlank() }?.let {
            out.append('\n').append(nested(it.trim())).append('\n')
        }
    }
    return out.toString()
}

private const val BOOKMARK = "BOOKMARK"
private const val NO_CHAPTER_YET = "\u0000"

private data class Mark(
    val chapterId: String,
    val chapter: String?,
    val createdAt: Long,
    val kind: String,
    val passage: String?,
    val note: String?,
)

private val NOTE_HEADING = Regex("""^( {0,3})(#{1,6})(?=[ \t])""", RegexOption.MULTILINE)

/**
 * A note's own headings, moved below the book's and the chapters' so they never
 * read as one of them.
 *
 * A copy of the EPUB reader's rule rather than a call to it: that one is private
 * in `domain/NotebookExport.kt`, and widening an upstream file for five lines
 * costs more than keeping the two side by side.
 */
private fun nested(note: String): String =
    note.replace(NOTE_HEADING) { it.groupValues[1] + "#".repeat(minOf(6, it.groupValues[2].length + 2)) }
