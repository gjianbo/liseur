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
import com.chmouel.liseur.data.markdown.MdAnnotationRepository
import com.chmouel.liseur.data.markdown.MdWireId
import com.chmouel.liseur.data.pdf.PdfAnnotationEntity
import com.chmouel.liseur.data.pdf.PdfBackupMarks
import com.chmouel.liseur.data.pdf.PdfBookmarkEntity
import com.chmouel.liseur.data.pdf.PdfBooksDatabase
import com.chmouel.liseur.data.pdf.PdfShelfBridge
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

    /**
     * The PDF database, when there is one.
     *
     * FORK(gjianbo/liseur): PDF highlights, notes and bookmarks also travel in
     * the annotation backup. A property for the same reason as [markdown]: the
     * container and the tests may predate the PDF reader; null simply means no
     * PDF marks to export.
     */
    var pdf: PdfBooksDatabase? = null

    /**
     * Where restored legacy marks get their protocol identity.
     *
     * Backups written since v8 carry each mark's wire id. Older files carry a
     * local key (`n_`/`h_`/`b_`); restoring one has to mint a wire id from this
     * device's key so the mark uploads once as a new annotation instead of
     * resurrecting someone else's id. Null leaves the mark unassigned until the
     * sync pass fills it in. Set by the container beside [markdown].
     */
    var deviceKey: (suspend () -> String?)? = null
    /**
     * The liseur-sync account connected while a backup is restored, or null
     * when none is connected: restored Markdown marks are owned by it (F2).
     */
    var currentAccount: (suspend () -> String?)? = null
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
                // FORK(gjianbo/liseur): the PDF reader's marks live in
                // pdfbooks.db and travel in the same file.
                for (book in pdfContents()) {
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
                        mark.position?.let { writer.name("position").value(it) }
                        writer.name("created_at").value(mark.createdAt).name("updated_at").value(mark.updatedAt)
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
        val pdfBooks = pdfContents()
        BackupSummary(
            marks = annotations.size + pdfBooks.sumOf { it.annotations.size },
            books = (annotations.map { it.bookId } + pdfBooks.map { it.bookId }).distinct().size,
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
        BackupContents.Readable(fromEpub + markdownContents() + pdfContents())
    }

    /**
     * FORK(gjianbo/liseur): every PDF book's highlights, notes and bookmarks.
     *
     * They live in pdfbooks.db, so neither `annotationDao.all()` nor the
     * Markdown reader sees them; without this a backup would silently leave
     * the PDF marks behind.
     */
    private suspend fun pdfContents(): List<BackedUpBook> {
        val db = pdf ?: return emptyList()
        val dao = db.pdfDao()
        return dao.allBooks().mapNotNull { book ->
            val bookUrl = PdfShelfBridge.urlFor(book.bookId)
            val marks = dao.allAnnotations(book.bookId).map { PdfBackupMarks.encodeAnnotation(bookUrl, it) } +
                dao.allBookmarks(book.bookId).map { PdfBackupMarks.encodeBookmark(bookUrl, it) }
            marks.takeIf { it.isNotEmpty() }?.let {
                BackedUpBook(bookUrl, book.title, book.author, it)
            }
        }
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
        // Export is a moment the protocol identities are needed: assign any
        // missing one now, so the file carries wire ids rather than local keys.
        deviceKey?.invoke()?.takeIf { it.isNotBlank() }?.let { key ->
            MdAnnotationRepository(md).assignMissingWireIds(key)
        }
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
            // FORK(gjianbo/liseur): PDF books are a third kind beside EPUB and
            // Markdown, matched by their content digest against pdfbooks.db.
            val pdfBooks = contents.books.filter { PdfShelfBridge.isPdfUrl(it.bookId) }
            val (mdBooks, epubBooks) = contents.books
                .filterNot { PdfShelfBridge.isPdfUrl(it.bookId) }
                .partition { MdShelfBridge.isMarkdownUrl(it.bookId) }
            val epub = previewBackupMatch(
                BackupContents.Readable(epubBooks),
                knownEpubBooks(),
                aliases.filterValues { !MdShelfBridge.isMarkdownUrl(it) && !PdfShelfBridge.isPdfUrl(it) },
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
            var matchedPdfBooks = 0
            var matchedPdfMarks = 0
            val pdfDb = pdf
            if (pdfDb != null) for (book in pdfBooks) {
                val bookId = PdfShelfBridge.bookIdOf(book.bookId) ?: continue
                if (pdfDb.pdfDao().book(bookId) == null) continue
                val placeable = book.annotations.count { PdfBackupMarks.decode(it) != null }
                if (placeable > 0) matchedPdfBooks++
                matchedPdfMarks += placeable
            }
            BackupPreview(
                books = contents.books.size,
                marks = epub.marks + mdBooks.sumOf { it.annotations.size } + pdfBooks.sumOf { it.annotations.size },
                matchedBooks = epub.matchedBooks + matchedMdBooks + matchedPdfBooks,
                matchedMarks = epub.matchedMarks + matchedMdMarks + matchedPdfMarks,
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
            // FORK(gjianbo/liseur): PDF marks likewise go back to pdfbooks.db.
            val pdfBooks = contents.books.filter { PdfShelfBridge.isPdfUrl(it.bookId) }
            val (mdBooks, epub) = contents.books
                .filterNot { PdfShelfBridge.isPdfUrl(it.bookId) }
                .partition { MdShelfBridge.isMarkdownUrl(it.bookId) }
            val restored = importMarkdown(mdBooks, aliases, chapterAliases)
            val restoredPdf = importPdf(pdfBooks)
            val incoming = epub.flatMap { book ->
                val bookId = aliases[book.bookId]?.takeUnless { MdShelfBridge.isMarkdownUrl(it) || PdfShelfBridge.isPdfUrl(it) }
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
            if (incoming.isEmpty()) {
                return@withContext restored.copy(
                    added = restored.added + restoredPdf.added,
                    alreadyHere = restored.alreadyHere + restoredPdf.alreadyHere,
                    skipped = restored.skipped + restoredPdf.skipped,
                )
            }

            val inserted = annotationDao.insertMissing(incoming)
            val added = inserted.count { it != -1L }
            incoming.zip(inserted)
                .filter { (_, rowId) -> rowId != -1L }
                .map { (mark, _) -> mark.bookId }
                .distinct()
                .forEach(requestBookSync)
            restored.copy(
                added = added + restored.added + restoredPdf.added,
                alreadyHere = incoming.size - added + restored.alreadyHere + restoredPdf.alreadyHere,
                skipped = restored.skipped + restoredPdf.skipped,
            )
        }

    /**
     * FORK(gjianbo/liseur): restores PDF highlights, notes and bookmarks into
     * the PDF reader's own database.
     *
     * A PDF is identified by its content digest (`pdf:<sha256>`); a backup
     * only lands on a device that already holds the same file. Matching is
     * content-based, so an existing mark is the same page, rectangles, text
     * and body — restoring the same backup twice adds nothing.
     */
    private suspend fun importPdf(books: List<BackedUpBook>): BackupResult.Imported {
        val db = pdf ?: return BackupResult.Imported(0, 0, skipped = books.sumOf { it.annotations.size })
        val dao = db.pdfDao()
        var added = 0
        var alreadyHere = 0
        var skipped = 0
        val restoredBooks = linkedSetOf<String>()
        for (book in books) {
            val bookId = PdfShelfBridge.bookIdOf(book.bookId)
            if (bookId == null || dao.book(bookId) == null) {
                skipped += book.annotations.size
                continue
            }
            val existingAnnotations = dao.allAnnotations(bookId)
            val existingBookmarks = dao.allBookmarks(bookId)
            for (mark in book.annotations) {
                currentCoroutineContext().ensureActive()
                val decoded = PdfBackupMarks.decode(mark)
                if (decoded == null) {
                    skipped++
                    continue
                }
                if (decoded.kind == AnnotationKind.BOOKMARK.name) {
                    val duplicate = existingBookmarks.any {
                        it.page == decoded.page && kotlin.math.abs(it.offsetFraction - decoded.offsetFraction) < 1e-6
                    }
                    if (duplicate) {
                        alreadyHere++
                        continue
                    }
                    dao.insertBookmark(
                        PdfBookmarkEntity(
                            bookId = bookId,
                            page = decoded.page,
                            offsetFraction = decoded.offsetFraction,
                            title = decoded.text.ifBlank { (decoded.page + 1).toString() },
                            createdAt = decoded.createdAt,
                        ),
                    )
                    added++
                    restoredBooks += bookId
                } else {
                    val duplicate = existingAnnotations.any {
                        it.page == decoded.page && it.rectsJson == decoded.rectsJson && it.selectedText == decoded.text
                    }
                    if (duplicate) {
                        alreadyHere++
                        continue
                    }
                    dao.insertAnnotation(
                        PdfAnnotationEntity(
                            bookId = bookId,
                            page = decoded.page,
                            kind = decoded.kind,
                            rectsJson = decoded.rectsJson,
                            selectedText = decoded.text,
                            note = decoded.note,
                            color = decoded.color,
                            createdAt = decoded.createdAt,
                            updatedAt = decoded.updatedAt,
                        ),
                    )
                    added++
                    restoredBooks += bookId
                }
            }
        }
        restoredBooks.forEach { requestBookSync(PdfShelfBridge.urlFor(it)) }
        return BackupResult.Imported(added, alreadyHere, skipped)
    }

    private suspend fun knownEpubBooks(): List<KnownBook> = bookDao.allOnce()
        .filterNot { MdShelfBridge.isMarkdownUrl(it.url) || com.chmouel.liseur.data.pdf.PdfShelfBridge.isPdfUrl(it.url) }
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
        val restoredBooks = linkedSetOf<String>()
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
                        MarkRestore.ADDED -> {
                            added++
                            restoredBooks += bookId
                        }
                        MarkRestore.ALREADY_HERE -> alreadyHere++
                        MarkRestore.SKIPPED -> skipped++
                    }
                }
            }
        }
        // A restored mark is a local change: give the merged book sync a signal
        // so the next pass uploads it (as a new annotation when it brings a
        // fresh wire id). Nothing is sent from here — the signal is the same
        // one the reader's save path uses.
        restoredBooks.forEach { bookId -> requestBookSync(MdShelfBridge.urlFor(bookId)) }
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
        val key = deviceKey?.invoke()?.takeIf { it.isNotBlank() }
        val owner = currentAccount?.invoke()?.takeIf { it.isNotBlank() }
        if (mark.kind == AnnotationKind.BOOKMARK.name) {
            val bookmark = mark.toMdBookmark() ?: return MarkRestore.SKIPPED
            val chapterId = chapterAliases[bookmark.chapterId] ?: bookmark.chapterId
            if (chapterId !in chapters) return MarkRestore.SKIPPED
            val chapter = md.chapters().get(chapterId) ?: return MarkRestore.SKIPPED
            val row = bookmark.copy(
                bookId = bookId,
                chapterId = chapterId,
                chapterPath = chapter.ident,
                ownerAccount = owner,
            )
            val inserted = md.bookmarks().insertMissing(row)
            // Only an old backup's `b_` key arrives without a wire id; wire ids
            // from new backups (md1- or legacy remote ids) are already on the row
            // and must never be re-minted here.
            if (row.wireId == null && key != null) {
                md.bookmarks().setWireIdIfUnset(
                    row.bookmarkId,
                    MdWireId.forBookmark(key, row.bookId, row.chapterId, row.anchor),
                )
            }
            return if (inserted != -1L) MarkRestore.ADDED else MarkRestore.ALREADY_HERE
        }
        val note = mark.toMdNote() ?: return MarkRestore.SKIPPED
        val chapterId = chapterAliases[note.chapterId] ?: note.chapterId
        if (chapterId !in chapters) return MarkRestore.SKIPPED
        val chapter = md.chapters().get(chapterId) ?: return MarkRestore.SKIPPED
        val row = note.copy(
            bookId = bookId,
            chapterId = chapterId,
            chapterPath = chapter.ident,
            ownerAccount = owner,
        )
        val inserted = md.notes().insertMissing(row)
        if (inserted != -1L) {
            // Only an old `n_`/`h_` backup entry has a null wire id here: a new
            // backup carries its wire id (including legacy remote ids) and keeps
            // it verbatim.
            if (row.wireId == null && key != null) {
                md.notes().setWireIdIfUnset(row.noteId, MdWireId.forNote(key, row.noteId))
            }
            return MarkRestore.ADDED
        }
        val existing = md.notes().get(row.noteId)
        if (existing?.bookId != bookId || existing.chapterId != chapterId) return MarkRestore.SKIPPED
        if (existing.wireId == null && key != null) {
            md.notes().setWireIdIfUnset(row.noteId, MdWireId.forNote(key, row.noteId))
        }
        return MarkRestore.ALREADY_HERE
    }
}
