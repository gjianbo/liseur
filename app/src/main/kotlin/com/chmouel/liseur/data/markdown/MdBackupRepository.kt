package com.chmouel.liseur.data.markdown

import android.util.Log
import androidx.room.withTransaction
import com.chmouel.liseur.data.library.BookBackupCandidate
import com.chmouel.liseur.data.library.PreparedBookEntry
import com.chmouel.liseur.data.library.PreparedBooksResult
import com.chmouel.liseur.domain.BackedUpBookFile
import com.chmouel.liseur.domain.BackedUpMdPosition
import com.chmouel.liseur.domain.BookFileKind
import com.chmouel.liseur.domain.BookRestorePlan
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** What a Markdown book restore did, counted the way the EPUB one is. */
data class MdRestoreOutcome(
    val aliases: Map<String, String> = emptyMap(),
    val imported: Int = 0,
    val alreadyPresent: Int = 0,
    val failures: Int = 0,
    val chapterAliases: Map<String, Map<String, String>> = emptyMap(),
)

/** Packs Markdown books and exact reading positions into the settings backup. */
class MdBackupRepository(
    private val db: MdDatabase,
    private val exporter: MdBundleExporter,
    private val importer: MdImporter,
    projectPosition: suspend (String) -> Unit = {},
) {
    private val mProjectPosition = projectPosition

    /** Every Markdown book, offered beside the EPUBs in the same list. */
    suspend fun candidates(): List<BookBackupCandidate> = withContext(Dispatchers.IO) {
        db.books()
            .list()
            .sortedWith(compareBy({ it.title.lowercase(Locale.ROOT) }, { it.bookId }))
            .map { book ->
                currentCoroutineContext().ensureActive()
                BookBackupCandidate(
                    url = MdShelfBridge.urlFor(book.bookId),
                    title = book.title,
                    author = book.author.takeIf { it.isNotBlank() },
                    // The bundle is written from this tree, so its size is the
                    // honest estimate: close enough to refuse a book that would
                    // not fit, and it needs no export to answer.
                    sizeBytes = treeBytes(File(book.rootPath)),
                )
            }
    }

    /**
     * Writes each selected book's bundle and records it for the index.
     *
     * The bundle is left where [MdBundleExporter] keeps it, because the bytes
     * are verified again when the archive is saved: a book edited between the
     * two moments must fail the copy rather than ship a digest that describes
     * an older version of it.
     */
    internal suspend fun prepareContents(
        selectedUrls: Set<String>,
        maxBookBytes: Long,
        maxBooksTotalBytes: Long,
        maxBookFiles: Int,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
    ): PreparedBooksResult = withContext(Dispatchers.IO) {
        val ids = selectedUrls.mapNotNull { url ->
            url.takeIf { MdShelfBridge.isMarkdownUrl(it) }?.removePrefix(MdShelfBridge.URL_PREFIX)
        }
        if (ids.isEmpty()) return@withContext PreparedBooksResult()

        val books = db.books().list().associateBy { it.bookId }
        val selected = ids.mapNotNull { books[it] }.sortedBy { it.bookId }
        var skipped = (ids.size - selected.size).coerceAtLeast(0)

        val records = mutableListOf<BackedUpBookFile>()
        val distinctShas = LinkedHashMap<String, Long>()
        var totalBytes = 0L
        val total = selected.size.toLong()
        onProgress(0L, total)

        for ((index, book) in selected.withIndex()) {
            currentCoroutineContext().ensureActive()
            val output = when (val result = exporter.exportForBackup(book.bookId)) {
                is MdBundleExporter.Result.Ok -> result.output
                is MdBundleExporter.Result.Fail -> {
                    Log.i(TAG, "The bundle for ${book.bookId} could not be written: ${result.reason}")
                    skipped++
                    onProgress((index + 1).toLong(), total)
                    continue
                }
            }
            if (output.bytes > maxBookBytes) skipped++ else {
                if (distinctShas.put(output.sha256, output.bytes) == null) {
                    if (distinctShas.size > maxBookFiles || totalBytes + output.bytes > maxBooksTotalBytes) {
                        throw MdBackupTooLarge()
                    }
                    totalBytes += output.bytes
                }
                records += BackedUpBookFile(
                    bookId = MdShelfBridge.urlFor(book.bookId),
                    title = book.title,
                    author = book.author.takeIf { it.isNotBlank() },
                    sha256 = output.sha256,
                    size = output.bytes,
                    kind = BookFileKind.MARKDOWN,
                )
            }
            onProgress((index + 1).toLong(), total)
        }

        PreparedBooksResult(
            books = records.size,
            skipped = skipped,
            bookBytes = totalBytes,
            entries = distinctShas.map { (sha, size) ->
                PreparedBookEntry(
                    path = "books/$sha.${BookFileKind.MARKDOWN.extension}",
                    sha256 = sha,
                    size = size,
                )
            },
            records = records,
        )
    }

    /**
     * Copies the prepared bundles into the archive being saved.
     *
     * Each book is exported again rather than trusting the file left by the
     * prepare step: an import, a repair or a delete in between would otherwise
     * ship bytes the index no longer describes.
     */
    suspend fun streamBooksToZip(
        records: List<BackedUpBookFile>,
        zip: ZipOutputStream,
        onBytesWritten: (Long) -> Unit = {},
    ) {
        val written = HashSet<String>()
        for (record in records) {
            if (record.kind != BookFileKind.MARKDOWN) continue
            currentCoroutineContext().ensureActive()
            if (!written.add(record.sha256)) continue
            val bookId = record.bookId.removePrefix(MdShelfBridge.URL_PREFIX)
            val output = when (val result = exporter.exportForBackup(bookId)) {
                is MdBundleExporter.Result.Ok -> result.output
                is MdBundleExporter.Result.Fail -> throw IOException("Bundle missing for ${record.bookId}")
            }
            if (output.sha256 != record.sha256 || output.bytes != record.size) {
                throw IOException("Book changed between prepare and save")
            }
            zip.putNextEntry(ZipEntry(record.entryPath))
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            output.file.inputStream().buffered().use { input ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    copied += count
                    if (copied > record.size) throw IOException("Book size grew during export")
                    zip.write(buffer, 0, count)
                    digest.update(buffer, 0, count)
                    onBytesWritten(count.toLong())
                }
            }
            zip.closeEntry()
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (copied != record.size || actual != record.sha256) {
                throw IOException("Book changed between prepare and save")
            }
        }
    }

    /** Which archived Markdown books this device already holds. */
    suspend fun planRestore(files: List<BackedUpBookFile>): BookRestorePlan = withContext(Dispatchers.IO) {
        val held = db.books().list().mapTo(mutableSetOf()) { MdShelfBridge.urlFor(it.bookId) }
        val matched = LinkedHashMap<String, String>()
        val missing = mutableListOf<BackedUpBookFile>()
        for (file in files) {
            if (file.kind != BookFileKind.MARKDOWN) continue
            if (file.bookId in held) matched[file.bookId] = file.bookId else missing += file
        }
        BookRestorePlan(matched, missing)
    }

    /** Restores archived books and maps archived chapter ids onto retained local chapters. */
    suspend fun restore(
        files: List<BackedUpBookFile>,
        stagedFiles: Map<String, File>,
    ): MdRestoreOutcome = withContext(Dispatchers.IO) {
        var imported = 0
        var alreadyPresent = 0
        var failures = 0
        val aliases = LinkedHashMap<String, String>()
        val chapterAliases = LinkedHashMap<String, Map<String, String>>()
        val markdownFiles = files.filter { it.kind == BookFileKind.MARKDOWN }
        val reservedIds = markdownFiles.mapTo(mutableSetOf()) { it.bookId.removePrefix(MdShelfBridge.URL_PREFIX) }
        val held = db.books().list().mapTo(mutableSetOf()) { it.bookId }
        for (record in markdownFiles) {
            currentCoroutineContext().ensureActive()
            val bookId = record.bookId.removePrefix(MdShelfBridge.URL_PREFIX)
            if (bookId == record.bookId || !MdBundle.BUNDLE_ID.matches(bookId)) {
                failures++
                continue
            }
            if (bookId in held) {
                importer.registerRestoredBook(bookId)
                aliases[record.bookId] = record.bookId
                val chapters = db.chapters().list(bookId)
                val ids = chapters.mapTo(mutableSetOf()) { it.chapterId }
                chapterAliases[record.bookId] = buildMap {
                    for (chapter in chapters) {
                        val derivedId = MdImporter.chapterId(bookId, chapter.ident)
                        if (derivedId !in ids) put(derivedId, chapter.chapterId)
                    }
                }
                alreadyPresent++
                continue
            }
            val staged = stagedFiles[record.entryPath]
            if (staged == null || !staged.isFile) {
                failures++
                continue
            }
            when (val result = importer.restoreBundle(staged, bookId, reservedIds)) {
                is MdImporter.Result.Ok -> {
                    aliases[record.bookId] = MdShelfBridge.urlFor(result.bookId)
                    chapterAliases[record.bookId] = result.chapterAliases
                    if (result.alreadyPresent) alreadyPresent++ else imported++
                    reservedIds += result.bookId
                }
                is MdImporter.Result.Fail -> {
                    Log.i(TAG, "Could not restore ${record.bookId}: ${result.reason}")
                    failures++
                }
            }
        }
        MdRestoreOutcome(aliases, imported, alreadyPresent, failures, chapterAliases)
    }

    /** Every Markdown book's place, for `md_positions.json`. */
    suspend fun exportPositions(): List<BackedUpMdPosition> = withContext(Dispatchers.IO) {
        db.progress().all().map { row ->
            BackedUpMdPosition(
                bookId = row.bookId,
                chapterId = row.chapterId,
                anchor = row.anchor,
                selector = row.selector,
                quoteBefore = row.quoteBefore,
                quoteHighlight = row.quoteHighlight,
                quoteAfter = row.quoteAfter,
                updatedAt = row.updatedAt,
                chapterFraction = row.chapterFraction,
            )
        }
    }

    /**
     * Puts the archived places back, without overwriting a newer one.
     *
     * Reading is the one thing a reader can do between two restores, so a place
     * already moved on this device wins: the archive only fills a book that has
     * no place at all, or one older than what it carries.
     */
    suspend fun restorePositions(
        positions: List<BackedUpMdPosition>,
        aliases: Map<String, String> = emptyMap(),
        chapterAliases: Map<String, Map<String, String>> = emptyMap(),
    ): Int = withContext(Dispatchers.IO) {
        var restored = 0
        for (position in positions) {
            currentCoroutineContext().ensureActive()
            val sourceUrl = MdShelfBridge.urlFor(position.bookId)
            val url = aliases[sourceUrl] ?: sourceUrl
            if (!MdShelfBridge.isMarkdownUrl(url)) continue
            val bookId = url.removePrefix(MdShelfBridge.URL_PREFIX)
            val chapterId = chapterAliases[sourceUrl]?.get(position.chapterId) ?: position.chapterId
            when (restorePosition(position, bookId, chapterId)) {
                PositionRestore.RESTORED -> {
                    mProjectPosition(bookId)
                    restored++
                }
                PositionRestore.KEPT -> mProjectPosition(bookId)
                PositionRestore.UNAVAILABLE -> Unit
            }
        }
        restored
    }

    private enum class PositionRestore { RESTORED, KEPT, UNAVAILABLE }

    private suspend fun restorePosition(
        position: BackedUpMdPosition,
        bookId: String,
        chapterId: String,
    ): PositionRestore = db.withTransaction {
        val existing = db.progress().get(bookId)
        if (db.chapters().get(chapterId)?.bookId == bookId &&
            (existing == null || existing.updatedAt < position.updatedAt)
        ) {
            db.progress().upsert(
                MdProgress(
                    bookId = bookId,
                    chapterId = chapterId,
                    anchor = position.anchor,
                    updatedAt = position.updatedAt,
                    selector = position.selector,
                    quoteBefore = position.quoteBefore,
                    quoteHighlight = position.quoteHighlight,
                    quoteAfter = position.quoteAfter,
                    chapterFraction = position.chapterFraction,
                ),
            )
            PositionRestore.RESTORED
        } else if (existing != null && db.chapters().get(existing.chapterId)?.bookId == bookId) {
            PositionRestore.KEPT
        } else {
            PositionRestore.UNAVAILABLE
        }
    }

    private fun treeBytes(root: File): Long? {
        if (!root.isDirectory) return null
        var total = 0L
        root.walkTopDown().forEach { file ->
            if (file.isFile) total += file.length()
        }
        return total
    }

    private companion object {
        const val TAG = "MdBackupRepository"
        const val BUFFER_SIZE = 64 * 1024
    }
}

/** A bundle that would not fit in the archive, raised the way the EPUB side raises it. */
internal class MdBackupTooLarge : IOException("Markdown book backup exceeds limit")
