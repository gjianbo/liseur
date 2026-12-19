package com.chmouel.liseur.domain

import org.json.JSONArray
import org.json.JSONObject

/**
 * What a backup's book record stands for.
 *
 * An EPUB record names a file the phone can open as it is. A Markdown record
 * names a bundle: the archive `MdBundleExporter` writes and `MdImporter`
 * reads back, because a Markdown book has no file of its own to copy — it is
 * rows in `mdbooks.db` plus a source tree.
 */
enum class BookFileKind(
    /** The value the index writes; omitted for EPUB, which every older archive is. */
    val label: String,
    /** The entry name's extension for this kind. */
    val extension: String,
) {
    EPUB("epub", "epub"),
    MARKDOWN("markdown", "mdz"),
    ;

    companion object {
        /** Null for a label this build does not know, which makes the archive invalid. */
        fun ofLabel(label: String?): BookFileKind? = when (label) {
            null -> EPUB
            else -> entries.firstOrNull { it.label == label }
        }
    }
}

data class BackedUpBookFile(
    val bookId: String,
    val title: String?,
    val author: String?,
    val sha256: String,
    val size: Long,
    val kind: BookFileKind = BookFileKind.EPUB,
) {
    /** Where this record's bytes live in the archive: `books/<sha>.<extension>`. */
    val entryPath: String get() = "books/$sha256.${kind.extension}"
}

data class BookRestorePlan(
    val matched: Map<String, String>,
    val missing: List<BackedUpBookFile>,
)

private val SHA256_REGEX = Regex("[0-9a-f]{64}")

/** The index of a backup's books, as `books.json`. */
fun encodeBookBackup(records: List<BackedUpBookFile>): ByteArray {
    val root = JSONObject()
        .put("format", 1)
        .put("application", "liseur")
        .put(
            "books",
            JSONArray().also { array ->
                for (record in records) {
                    val value = JSONObject()
                        .put("book_id", record.bookId)
                        .put("title", record.title ?: JSONObject.NULL)
                        .put("author", record.author ?: JSONObject.NULL)
                        .put("sha256", record.sha256)
                        .put("size", record.size)
                    // EPUB is the default a reader assumes, so only a record
                    // that is something else has to say so.
                    if (record.kind != BookFileKind.EPUB) value.put("kind", record.kind.label)
                    array.put(value)
                }
            },
        )
    return root.toString().toByteArray(Charsets.UTF_8)
}

fun decodeBookBackup(text: String): List<BackedUpBookFile> {
    val root = JSONObject(text)
    require(root.opt("format") == 1 && root.opt("application") == "liseur")
    val entries = root.getJSONArray("books")
    val ids = mutableSetOf<String>()
    return List(entries.length()) { index ->
        val entry = entries.getJSONObject(index)
        val bookId = entry.opt("book_id") as? String
        require(!bookId.isNullOrBlank() && ids.add(bookId))
        val title = if (entry.isNull("title")) null else {
            entry.opt("title") as? String ?: error("Invalid book title")
        }
        val author = if (entry.isNull("author")) null else {
            entry.opt("author") as? String ?: error("Invalid book author")
        }
        val sha256 = entry.opt("sha256") as? String
        require(sha256 != null && SHA256_REGEX.matches(sha256))
        val rawSize = entry.opt("size")
        require((rawSize is Long || rawSize is Int) && (rawSize as Number).toLong() >= 0)
        val kindLabel = if (entry.isNull("kind")) null else {
            entry.opt("kind") as? String ?: error("Invalid book kind")
        }
        val kind = BookFileKind.ofLabel(kindLabel) ?: error("Unknown book kind")
        BackedUpBookFile(bookId, title, author, sha256, (rawSize as Number).toLong(), kind)
    }
}

/**
 * Which of a backup's books are already here, and which have to be imported.
 *
 * An EPUB can be recognised three ways, because the same file reaches a phone
 * under more than one URL: the URL itself, the bytes (another copy of a book
 * already shelved), or title and author when neither is conclusive.
 *
 * A Markdown book is recognised by its URL and nothing else. Its identity is
 * the book id every device derives from the same source tree, so the id either
 * matches or the book is new — a title match would fold two different books
 * with the same name together and silently adopt one book's marks for another.
 * It is also the id `md_note` and `md_progress` point at.
 */
fun planBookRestore(
    files: List<BackedUpBookFile>,
    known: List<KnownBook>,
    copies: Map<String, String>,
): BookRestorePlan {
    val (markdown, epubs) = files.partition { it.kind == BookFileKind.MARKDOWN }
    val knownUrls = known.mapTo(mutableSetOf()) { it.bookId }
    val matched = LinkedHashMap<String, String>()
    val missing = mutableListOf<BackedUpBookFile>()

    for (file in markdown) {
        if (file.bookId in knownUrls) matched[file.bookId] = file.bookId else missing += file
    }
    if (epubs.isEmpty()) return BookRestorePlan(matched, missing)

    val directMatches = mutableMapOf<String, String>()
    val candidatesForTitle = mutableListOf<BackedUpBookFile>()

    for (file in epubs) {
        when {
            file.bookId in knownUrls -> directMatches[file.bookId] = file.bookId
            file.sha256 in copies -> directMatches[file.bookId] = copies.getValue(file.sha256)
            else -> candidatesForTitle += file
        }
    }

    val claimedLibraryUrls = directMatches.values.toSet()
    val titleMatchesByRecord = candidatesForTitle.associateWith { file ->
        matchBackedUpBookUrl(file.bookId, file.title, file.author, known)
    }
    val targetClaimCounts = titleMatchesByRecord.values
        .filterNotNull()
        .groupingBy { it }
        .eachCount()

    for (file in epubs) {
        val direct = directMatches[file.bookId]
        if (direct != null) {
            matched[file.bookId] = direct
            continue
        }
        val titleTarget = titleMatchesByRecord[file]
        if (
            titleTarget != null &&
            titleTarget !in claimedLibraryUrls &&
            targetClaimCounts[titleTarget] == 1
        ) {
            matched[file.bookId] = titleTarget
        } else {
            missing += file
        }
    }
    return BookRestorePlan(matched, missing)
}
