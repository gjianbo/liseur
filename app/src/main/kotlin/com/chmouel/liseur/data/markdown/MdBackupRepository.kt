package com.chmouel.liseur.data.markdown

import android.util.Log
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
import kotlinx.coroutines.CancellationException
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
)

/**
 * Markdown books inside the settings backup.
 *
 * A Markdown book is not a file the phone can hand over: it is rows in
 * `mdbooks.db` plus a source tree. What travels is the bundle `MdBundleExporter`
 * already writes for an upload, and what comes back is `MdImporter.importBundle`,
 * which recognises a book it already holds by the source fingerprint and keeps
 * its id — so the marks and the place that came out of `annotations.json` and
 * `md_positions.json` still point at the same chapter.
 *
 * Nothing here invents a second format. A backup that cannot be uploaded is a
 * backup whose reader and exporter disagree, which is how a restore quietly
 * returns a book that will not open.
 */
class MdBackupRepository(
    private val db: MdDatabase,
    private val exporter: MdBundleExporter,
    private val importer: MdImporter,
) {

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
            val output = when (val result = exporter.export(book.bookId)) {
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
            val output = when (val result = exporter.export(bookId)) {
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

    /**
     * Imports the archived bundles.
     *
     * The importer keeps a book's id when the fingerprint says it is a book
     * this device already rendered, so the aliases are usually the identity
     * map; they exist for the case where it is not.
     */
    suspend fun restore(
        files: List<BackedUpBookFile>,
        stagedFiles: Map<String, File>,
    ): MdRestoreOutcome = withContext(Dispatchers.IO) {
        var imported = 0
        var alreadyPresent = 0
        var failures = 0
        val aliases = LinkedHashMap<String, String>()
        // Presence is read before the import, not from the id it returns: a book
        // this device already holds keeps its id, so comparing ids afterwards
        // would call every restore a duplicate.
        val held = db.books().list().mapTo(mutableSetOf()) { it.bookId }
        for (record in files) {
            if (record.kind != BookFileKind.MARKDOWN) continue
            currentCoroutineContext().ensureActive()
            // The archive stages only the entries a restore is missing, so a
            // book this device already holds arrives with no file at all. That
            // is "already here", not a failure — the same split the EPUB side
            // makes by walking its plan's missing list rather than the records.
            if (record.bookId.removePrefix(MdShelfBridge.URL_PREFIX) in held) {
                aliases[record.bookId] = record.bookId
                alreadyPresent++
                continue
            }
            val staged = stagedFiles[record.entryPath]
            if (staged == null || !staged.isFile) {
                failures++
                continue
            }
            when (val result = importer.importBundle(staged)) {
                is MdImporter.Result.Ok -> {
                    aliases[record.bookId] = MdShelfBridge.urlFor(result.bookId)
                    if (result.bookId in held) {
                        alreadyPresent++
                    } else {
                        imported++
                        held += result.bookId
                    }
                }
                is MdImporter.Result.Fail -> {
                    Log.i(TAG, "Could not restore ${record.bookId}: ${result.reason}")
                    failures++
                }
            }
        }
        MdRestoreOutcome(aliases, imported, alreadyPresent, failures)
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
    ): Int = withContext(Dispatchers.IO) {
        var restored = 0
        for (position in positions) {
            currentCoroutineContext().ensureActive()
            val url = aliases[MdShelfBridge.urlFor(position.bookId)] ?: MdShelfBridge.urlFor(position.bookId)
            if (!MdShelfBridge.isMarkdownUrl(url)) continue
            val bookId = url.removePrefix(MdShelfBridge.URL_PREFIX)
            // The chapter rows came with the bundle, so a book that is here has
            // the chapter; one that is not has nowhere to put a place. A place
            // whose chapter id belongs to another book is a place from a version
            // of the book this device does not have, and moving it would put the
            // reader in the wrong passage.
            if (db.chapters().get(position.chapterId)?.bookId != bookId) continue
            val existing = db.progress().get(bookId)
            if (existing != null && existing.updatedAt >= position.updatedAt) continue
            db.progress().upsert(
                MdProgress(
                    bookId = bookId,
                    chapterId = position.chapterId,
                    anchor = position.anchor,
                    updatedAt = position.updatedAt,
                    selector = position.selector,
                    quoteBefore = position.quoteBefore,
                    quoteHighlight = position.quoteHighlight,
                    quoteAfter = position.quoteAfter,
                ),
            )
            restored++
        }
        restored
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
