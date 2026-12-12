package com.chmouel.liseur.data.markdown

import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.BookDao
import com.chmouel.liseur.data.db.DownloadState

/**
 * Bridges Markdown books onto the normal shelf.
 *
 * Upstream's shelf, reading status and statistics are hard-wired to the main
 * DB's `books` table. Instead of forking those modules, a Markdown book is
 * registered as a small stub row there (`url = "md:<bookId>"`). The content
 * itself lives in `mdbooks.db`; only identity, title, cover and timestamps are
 * mirrored so upstream code can list, sort, filter and count it.
 *
 * No schema change: this only calls the existing [BookDao.upsert]. Keep this
 * bridge in the Markdown package so an upstream merge never has to reconcile
 * it with library code.
 */
class MdShelfBridge(private val bookDao: BookDao) {

    companion object {
        const val URL_PREFIX = "md:"
        const val SOURCE = "markdown"

        fun urlFor(bookId: String): String = URL_PREFIX + bookId

        fun isMarkdownUrl(url: String): Boolean = url.startsWith(URL_PREFIX)
    }

    /** Mirror a Markdown book into the shelf. Idempotent. */
    suspend fun register(book: MdBook) {
        val url = urlFor(book.bookId)
        val cover = book.coverPath?.let { path ->
            if (path.startsWith("/")) path else java.io.File(book.rootPath, path).absolutePath
        }
        val existing = bookDao.getByUrl(url)
        val row = existing?.copy(
            title = existing.userTitle?.takeIf { existing.titleOverridden } ?: book.title,
            author = if (existing.authorOverridden) existing.userAuthor else book.author.ifBlank { null },
            coverPath = cover,
        ) ?: Book(
            url = url,
            title = book.title,
            author = book.author.ifBlank { null },
            coverPath = cover,
            source = SOURCE,
            addedAt = book.importedAt,
            lastOpenedAt = null,
            downloadState = DownloadState.DOWNLOADED,
        )
        if (row != existing) bookDao.upsert(row)
    }

    suspend fun reconcile(books: List<MdBook>) {
        val ids = books.mapTo(mutableSetOf()) { urlFor(it.bookId) }
        val missing = bookDao.booksForSource(SOURCE).map { it.url }.filterNot(ids::contains)
        if (missing.isNotEmpty()) bookDao.deleteByUrls(missing)
        books.forEach { register(it) }
    }

    suspend fun unregister(bookId: String) {
        bookDao.deleteByUrls(listOf(urlFor(bookId)))
    }

    /** Called when a Markdown book is opened, so "last read"/stats stay live. */
    suspend fun markOpened(book: MdBook) {
        val url = urlFor(book.bookId)
        if (bookDao.getByUrl(url) == null) register(book)
        bookDao.touchLastOpened(url, System.currentTimeMillis())
    }
}

/**
 * Whether this shelf row is a Markdown stub rather than a book with a file.
 *
 * A stub carries `downloadState = DOWNLOADED` so upstream's library lists it
 * as readable, which also makes [Book.openableUrl] non-null — and that is
 * what a sync peer reads to decide a book is worth naming. So a stub would be
 * sent to `POST /v1/works/resolve` with nothing but its title and author,
 * because there is no file to hash. The server would then match or create a
 * work for it, spending a run's resolve budget on a book nothing will ever
 * push to, and could even fold a real EPUB of the same title and author into
 * that work.
 *
 * The predicate lives here, beside the prefix it explains, so the one caller
 * upstream reads a question rather than a string test. See
 * `docs/UPSTREAM_EDITS.md` for the single upstream line that uses it.
 */
fun Book.isMarkdownBook(): Boolean = MdShelfBridge.isMarkdownUrl(url)
