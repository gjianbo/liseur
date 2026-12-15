package com.chmouel.liseur.data.markdown

import java.io.File

/**
 * Where a source tree's chapters start, and which of its files are content.
 *
 * A GitBook is the tree holding SUMMARY.md, at the top or inside one folder;
 * that answer stays first so existing books keep the chapter paths their
 * notes and positions were recorded against. Everyday Markdown books have no
 * SUMMARY.md at all — GitHub's ZIP wraps the whole repository in one folder —
 * so a tree without one is unwrapped down to the first folder holding
 * Markdown. GitBook itself does the same thing: with no SUMMARY.md it infers
 * navigation from folders and files.
 */
internal fun bookRootOf(src: File): File? {
    if (!src.isDirectory) return null
    if (File(src, MdBundle.SUMMARY).isFile) return src
    val summaryDirs = visibleChildren(src)
        .filter { it.isDirectory && File(it, MdBundle.SUMMARY).isFile }
    if (summaryDirs.size == 1) return summaryDirs.single()

    var current = src
    var depth = 0
    while (depth++ < 8) {
        val markdown = markdownFilesAt(current)
        if (markdown.any { !isLandingName(it.nameWithoutExtension) && !isMarkdownMetaName(it.nameWithoutExtension) }) {
            return current
        }
        val dirs = visibleChildren(current).filter { it.isDirectory }
        if (dirs.size != 1) break
        val next = dirs.single()
        if (!containsMarkdown(next)) break
        current = next
    }
    if (markdownFilesAt(current).isNotEmpty()) return current
    return if (containsMarkdown(current)) current else null
}

/** Files a reader would consider Markdown, top level only. */
internal fun markdownFilesAt(dir: File): List<File> =
    visibleChildren(dir).filter { it.isFile && it.extension.equals("md", ignoreCase = true) }

/** Children that are not hidden entries or macOS resource forks. */
internal fun visibleChildren(dir: File): List<File> =
    dir.listFiles()?.filterNot { it.name.startsWith(".") || it.name == "__MACOSX" }.orEmpty()

internal fun containsMarkdown(dir: File): Boolean =
    dir.walkTopDown()
        .onEnter { it == dir || shouldEnterMarkdownDir(it) }
        .any { it.isFile && it.extension.equals("md", ignoreCase = true) }

/** A folder worth walking for chapters in a tree that gives no explicit order. */
internal fun shouldEnterMarkdownDir(dir: File): Boolean {
    val name = dir.name
    return !name.startsWith(".") && name !in WALK_SKIP_DIRS
}

private val WALK_SKIP_DIRS = setOf(
    "node_modules", "vendor", "build", "dist", "target", "scripts", "tools", "tests",
    "_site", "_layouts", "_includes", "_data", "_drafts", "__MACOSX",
)

private val META_NAMES = setOf(
    "contributing", "license", "licence", "changelog", "code_of_conduct",
    "security", "authors", "support", "notice", "citation", "version",
)

private val LANDING_NAMES = setOf("readme", "index")

/**
 * Files that describe the project rather than form part of the book.
 *
 * A merged "全文" file is the whole book in one piece: keeping it beside the
 * chapters would import every page twice.
 */
internal fun isMarkdownMetaName(baseName: String): Boolean =
    baseName.lowercase() in META_NAMES || "全文" in baseName

internal fun isLandingName(baseName: String): Boolean = baseName.lowercase() in LANDING_NAMES
