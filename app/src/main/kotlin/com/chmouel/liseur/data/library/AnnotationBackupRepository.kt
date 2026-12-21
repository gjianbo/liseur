package com.chmouel.liseur.data.library

import android.content.Context
import android.net.Uri
import android.util.JsonWriter
import androidx.room.withTransaction
import com.chmouel.liseur.data.db.AnnotationKind
import com.chmouel.liseur.data.db.BookAnnotation
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.chmouel.liseur.data.db.BookAnnotationDao
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdImporter
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.domain.toBackupAnnotation
import com.chmouel.liseur.domain.toMdBookmark
import com.chmouel.liseur.domain.toMdNote
import com.chmouel.liseur.data.db.BookDao
import com.chmouel.liseur.domain.BackedUpBook
import com.chmouel.liseur.domain.BackupContents
import com.chmouel.liseur.domain.KnownBook
import com.chmouel.liseur.domain.decodeAnnotationBackup
import com.chmouel.liseur.domain.encodeAnnotationBackup
import com.chmouel.liseur.domain.matchBackedUpBook
import com.chmouel.liseur.domain.mdBackupChapterId
import com.chmouel.liseur.domain.previewBackupMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class AnnotationBackupTooLarge : IOException("Annotation backup exceeds limit")

/** What an export would contain, before it is written anywhere. */
data class BackupSummary(val marks: Int, val books: Int)

/**
 * What a picked backup file would do, before it is done.
 *
 * The matching is the same `matchBackedUpBook` an import runs — run
 * here, against the same library, so the preview cannot promise what
 * the import would not deliver.
 */
data class BackupPreview(
    val books: Int,
    val marks: Int,
    /** Books whose marks would land somewhere in this library. */
    val matchedBooks: Int,
    val matchedMarks: Int,
) {
    companion object {
        /** The domain's count, in the repository's words. */
        fun of(m: com.chmouel.liseur.domain.BackupMatch) = BackupPreview(
            books = m.books,
            marks = m.marks,
            matchedBooks = m.matchedBooks,
            matchedMarks = m.matchedMarks,
        )
    }
}

sealed interface Inspection {
    data class Ready(val preview: BackupPreview) : Inspection

    /** Not one of ours, or damaged. */
    data class Unreadable(val reason: String) : Inspection

    data class Failed(val reason: String?) : Inspection
}

/** How an export or an import went, in terms worth telling someone. */
sealed interface BackupResult {
    data class Exported(val books: Int, val annotations: Int) : BackupResult

    data class Imported(val added: Int, val alreadyHere: Int, val skipped: Int = 0) : BackupResult

    data object NothingToExport : BackupResult

    data class Failed(val reason: String?) : BackupResult
}

/**
 * Writing every highlight, note and bookmark to a file, and reading them
 * back on another device.
 *
 * This is the answer to marks not being carried by calibre-web's sync,
 * which exchanges reading positions and nothing else.
 */
class AnnotationBackupRepository(
    private val context: Context,
    private val annotationDao: BookAnnotationDao,
    private val bookDao: BookDao,
    private val requestBookSync: (String) -> Unit = {},
) {
    /**
     * The Markdown database, when there is one.
     *
     * A property rather than a constructor argument: this class is built in
     * tests and in a container that predates the Markdown reader, and a
     * trailing lambda would bind to a new last parameter. Null simply means
     * no Markdown marks to export, which is a real case, not a test fiction.
     */
    var markdown: MdDatabase? = null
    /** Writes bounded pages so the archive limit also bounds export memory. */
    suspend fun writeContents(file: File, maxBytes: Long): Int = withContext(Dispatchers.IO) {
        var written = 0L
        var count = 0
        var lastBook: String? = null
        var lastId: String? = null
        file.outputStream().use { output ->
            val bounded = object : OutputStream() {
                override fun write(value: Int) {
                    if (++written > maxBytes) throw AnnotationBackupTooLarge()
                    output.write(value)
                }
                override fun write(bytes: ByteArray, offset: Int, length: Int) {
                    written += length
                    if (written > maxBytes) throw AnnotationBackupTooLarge()
                    output.write(bytes, offset, length)
                }
            }
            JsonWriter(bounded.writer(Charsets.UTF_8)).use { writer ->
                writer.beginObject().name("format").value(1).name("application").value("liseur")
                    .name("books").beginArray()
                var page = annotationDao.firstBackupPage()
                while (page.isNotEmpty()) {
                    for (mark in page) {
                        currentCoroutineContext().ensureActive()
                        if (mark.bookId != lastBook) {
                            if (lastBook != null) writer.endArray().endObject()
                            val book = bookDao.getByUrl(mark.bookId)
                            writer.beginObject().name("book_id").value(mark.bookId)
                            book?.title?.let { writer.name("title").value(it) }
                            book?.author?.let { writer.name("author").value(it) }
                            writer.name("annotations").beginArray()
                        }
                        writer.beginObject().name("id").value(mark.id).name("kind").value(mark.kind)
                            .name("locator").value(mark.locatorJson)
                        mark.text?.let { writer.name("text").value(it) }
                        mark.note?.let { writer.name("note").value(it) }
                        mark.tint?.let { writer.name("tint").value(it) }
                        mark.chapter?.let { writer.name("chapter").value(it) }
                        mark.position?.let { writer.name("position").value(it) }
                        mark.totalProgression?.let { writer.name("progression").value(it) }
                        writer.name("created_at").value(mark.createdAt).name("updated_at").value(mark.updatedAt)
                        mark.noteCreatedAt?.let { writer.name("note_created_at").value(it) }
                        mark.noteUpdatedAt?.let { writer.name("note_updated_at").value(it) }
                        writer.endObject()
                        writer.flush()
                        count++
                        lastBook = mark.bookId
                        lastId = mark.id
                    }
                    page = annotationDao.nextBackupPage(checkNotNull(lastBook), checkNotNull(lastId))
                }
                if (lastBook != null) writer.endArray().endObject()
                // The settings backup reads this file for both readers: the
                // Markdown marks live in mdbooks.db, which the pages above
                // never open, so they are appended in the same shape.
                for (book in markdownContents()) {
                    currentCoroutineContext().ensureActive()
                    writer.beginObject().name("book_id").value(book.bookId)
                    book.title?.let { writer.name("title").value(it) }
                    book.author?.let { writer.name("author").value(it) }
                    writer.name("annotations").beginArray()
                    for (mark in book.annotations) {
                        writer.beginObject().name("id").value(mark.id).name("kind").value(mark.kind)
                            .name("locator").value(mark.locatorJson)
                        mark.text?.let { writer.name("text").value(it) }
                        mark.note?.let { writer.name("note").value(it) }
                        mark.tint?.let { writer.name("tint").value(it) }
                        mark.chapter?.let { writer.name("chapter").value(it) }
                        mark.position?.let { writer.name("position").value(it) }
                        mark.totalProgression?.let { writer.name("progression").value(it) }
                        writer.name("created_at").value(mark.createdAt).name("updated_at").value(mark.updatedAt)
                        mark.noteCreatedAt?.let { writer.name("note_created_at").value(it) }
                        mark.noteUpdatedAt?.let { writer.name("note_updated_at").value(it) }
                        writer.endObject()
                        count++
                    }
                    writer.endArray().endObject()
                }
                writer.endArray().endObject()
            }
        }
        count
    }

    /** What an export would carry, for saying so before asking where. */
    suspend fun exportPreview(): BackupSummary = withContext(Dispatchers.IO) {
        val annotations = annotationDao.all()
        BackupSummary(
            marks = annotations.size,
            books = annotations.map { it.bookId }.distinct().size,
        )
    }

    /**
     * Reads a picked file and says what restoring it would do.
     *
     * Nothing is written. The person has just chosen a file out of a
     * list of other files; the least it can be asked is what is in it
     * and how much of it would land on books that are actually here,
     * before anything is committed to.
     */
    suspend fun inspectBackup(source: Uri): Inspection = withContext(Dispatchers.IO) {
        val text = try {
            context.contentResolver.openInputStream(source)?.use { it.readBytes().decodeToString() }
                ?: return@withContext Inspection.Failed(null)
        } catch (e: java.io.IOException) {
            return@withContext Inspection.Failed(e.message)
        }

        when (val contents = decodeAnnotationBackup(text)) {
            is BackupContents.Unreadable -> Inspection.Unreadable(contents.reason)
            is BackupContents.Readable -> Inspection.Ready(previewContents(contents))
        }
    }

    suspend fun exportTo(target: Uri): BackupResult = withContext(Dispatchers.IO) {
        val books = exportContents().books
        if (books.isEmpty()) return@withContext BackupResult.NothingToExport

        try {
            context.contentResolver.openOutputStream(target, "wt")?.use { out ->
                out.write(encodeAnnotationBackup(books).toByteArray())
            } ?: return@withContext BackupResult.Failed(null)
        } catch (e: java.io.IOException) {
            return@withContext BackupResult.Failed(e.message)
        }
        BackupResult.Exported(books = books.size, annotations = books.sumOf { it.annotations.size })
    }

    suspend fun importFrom(source: Uri): BackupResult = withContext(Dispatchers.IO) {
        val text = try {
            context.contentResolver.openInputStream(source)?.use { it.readBytes().decodeToString() }
                ?: return@withContext BackupResult.Failed(null)
        } catch (e: java.io.IOException) {
            return@withContext BackupResult.Failed(e.message)
        }

        val contents = decodeAnnotationBackup(text)
        if (contents is BackupContents.Unreadable) return@withContext BackupResult.Failed(contents.reason)

        importContents(contents as BackupContents.Readable)
    }

    internal suspend fun exportContents(): BackupContents.Readable = withContext(Dispatchers.IO) {
        val titles = bookDao.allOnce().associateBy { it.url }
        val fromEpub = annotationDao.all().groupBy { it.bookId }.map { (bookId, marks) ->
            BackedUpBook(bookId, titles[bookId]?.title, titles[bookId]?.author, marks)
        }
        BackupContents.Readable(fromEpub + markdownContents())
    }

    /**
     * Every Markdown book's marks, written the way the EPUB ones are.
     *
     * A Markdown book lives in its own database, so `annotationDao.all()` never
     * sees it; without this its highlights would be the one thing a backup
     * quietly left behind.
     */
    private suspend fun markdownContents(): List<BackedUpBook> {
        val md = markdown ?: return emptyList()
        return md.books().list().mapNotNull { book ->
            val marks = md.notes().list(book.bookId).map { it.toBackupAnnotation() } +
                md.bookmarks().list(book.bookId).map { it.toBackupAnnotation() }
            marks.takeIf { it.isNotEmpty() }?.let {
                BackedUpBook(MdShelfBridge.urlFor(book.bookId), book.title, book.author, it)
            }
        }
    }

    internal suspend fun previewContents(
        contents: BackupContents.Readable,
        aliases: Map<String, String> = emptyMap(),
    ): BackupPreview =
        withContext(Dispatchers.IO) {
            val (mdBooks, epubBooks) = contents.books.partition { MdShelfBridge.isMarkdownUrl(it.bookId) }
            val epub = previewBackupMatch(
                BackupContents.Readable(epubBooks),
                knownEpubBooks(),
                aliases.filterValues { !MdShelfBridge.isMarkdownUrl(it) },
            )
            var matchedMdBooks = 0
            var matchedMdMarks = 0
            val md = markdown
            if (md != null) for (book in mdBooks) {
                val url = aliases[book.bookId] ?: book.bookId
                if (!MdShelfBridge.isMarkdownUrl(url)) continue
                val bookId = url.removePrefix(MdShelfBridge.URL_PREFIX)
                val isPlanned = md.books().get(bookId) == null && book.bookId in aliases
                val chapters = md.chapters().ids(bookId).toHashSet()
                val derivedChapters: Set<String> = if (isPlanned) {
                    emptySet()
                } else {
                    md.chapters().list(bookId).mapTo(mutableSetOf()) { MdImporter.chapterId(bookId, it.ident) }
                }
                val placeable = book.annotations.count { mark ->
                    val chapterId = mark.mdBackupChapterId()
                    chapterId != null && mark.kind != AnnotationKind.BOOK_NOTE.name &&
                        (isPlanned || chapterId in chapters || chapterId in derivedChapters)
                }
                if (placeable > 0) matchedMdBooks++
                matchedMdMarks += placeable
            }
            BackupPreview(
                books = contents.books.size,
                marks = epub.marks + mdBooks.sumOf { it.annotations.size },
                matchedBooks = epub.matchedBooks + matchedMdBooks,
                matchedMarks = epub.matchedMarks + matchedMdMarks,
            )
        }

    internal suspend fun importContents(
        contents: BackupContents.Readable,
        aliases: Map<String, String> = emptyMap(),
        chapterAliases: Map<String, Map<String, String>> = emptyMap(),
    ): BackupResult.Imported =
        withContext(Dispatchers.IO) {
            val known = knownEpubBooks()
            // A Markdown mark goes back to md_note, never to `annotations`:
            // restoring it there would file it where the Markdown reader cannot
            // see it and where an EPUB of the same name might claim it.
            val (mdBooks, epub) = contents.books.partition { MdShelfBridge.isMarkdownUrl(it.bookId) }
            val restored = importMarkdown(mdBooks, aliases, chapterAliases)
            val incoming = epub.flatMap { book ->
                val bookId = aliases[book.bookId]?.takeUnless { MdShelfBridge.isMarkdownUrl(it) }
                    ?: matchBackedUpBook(book, known)
                book.annotations.map { mark ->
                    // Older backups omit the edit timestamp. Use the creation
                    // time in microseconds rather than sending a zero client_ts.
                    mark.copy(
                        bookId = bookId,
                        updatedAt = mark.updatedAt.takeIf { it > 0 } ?: Math.multiplyExact(mark.createdAt, 1000L),
                    )
                }
            }
            if (incoming.isEmpty()) return@withContext restored

            val inserted = annotationDao.insertMissing(incoming)
            val added = inserted.count { it != -1L }
            incoming.zip(inserted)
                .filter { (_, rowId) -> rowId != -1L }
                .map { (mark, _) -> mark.bookId }
                .distinct()
                .forEach(requestBookSync)
            restored.copy(
                added = added + restored.added,
                alreadyHere = incoming.size - added + restored.alreadyHere,
            )
        }

    private suspend fun knownEpubBooks(): List<KnownBook> = bookDao.allOnce()
        .filterNot { MdShelfBridge.isMarkdownUrl(it.url) }
        .map { KnownBook(it.url, it.title, it.author) }

    /** Restores marks into resolved Markdown chapters and counts unplaceable entries separately. */
    private suspend fun importMarkdown(
        books: List<BackedUpBook>,
        aliases: Map<String, String>,
        chapterAliases: Map<String, Map<String, String>>,
    ): BackupResult.Imported {
        val md = markdown ?: return BackupResult.Imported(0, 0, skipped = books.sumOf { it.annotations.size })
        var added = 0
        var alreadyHere = 0
        var skipped = 0
        for (book in books) {
            val url = aliases[book.bookId] ?: book.bookId
            if (!MdShelfBridge.isMarkdownUrl(url)) {
                skipped += book.annotations.size
                continue
            }
            val bookId = url.removePrefix(MdShelfBridge.URL_PREFIX)
            val chapterMap = chapterAliases[book.bookId].orEmpty()
            md.withTransaction {
                val chapters = md.chapters().ids(bookId).toHashSet()
                for (mark in book.annotations) {
                    currentCoroutineContext().ensureActive()
                    when (restoreMarkdownMark(md, mark, bookId, chapters, chapterMap)) {
                        MarkRestore.ADDED -> added++
                        MarkRestore.ALREADY_HERE -> alreadyHere++
                        MarkRestore.SKIPPED -> skipped++
                    }
                }
            }
        }
        return BackupResult.Imported(added, alreadyHere, skipped)
    }

    private enum class MarkRestore { ADDED, ALREADY_HERE, SKIPPED }

    private suspend fun restoreMarkdownMark(
        md: MdDatabase,
        mark: BookAnnotation,
        bookId: String,
        chapters: Set<String>,
        chapterAliases: Map<String, String>,
    ): MarkRestore {
        if (mark.kind == AnnotationKind.BOOKMARK.name) {
            val bookmark = mark.toMdBookmark() ?: return MarkRestore.SKIPPED
            val chapterId = chapterAliases[bookmark.chapterId] ?: bookmark.chapterId
            if (chapterId !in chapters) return MarkRestore.SKIPPED
            val inserted = md.bookmarks().insertMissing(bookmark.copy(bookId = bookId, chapterId = chapterId))
            return if (inserted != -1L) MarkRestore.ADDED else MarkRestore.ALREADY_HERE
        }
        val note = mark.toMdNote() ?: return MarkRestore.SKIPPED
        val chapterId = chapterAliases[note.chapterId] ?: note.chapterId
        if (chapterId !in chapters) return MarkRestore.SKIPPED
        val inserted = md.notes().insertMissing(note.copy(bookId = bookId, chapterId = chapterId))
        if (inserted != -1L) return MarkRestore.ADDED
        val existing = md.notes().get(note.noteId)
        return if (existing?.bookId == bookId && existing.chapterId == chapterId) {
            MarkRestore.ALREADY_HERE
        } else {
            MarkRestore.SKIPPED
        }
    }
}
