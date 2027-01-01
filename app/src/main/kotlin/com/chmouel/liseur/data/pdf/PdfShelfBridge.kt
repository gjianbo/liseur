// FORK(gjianbo/liseur): registers PDF books on the normal shelf.
package com.chmouel.liseur.data.pdf

import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.BookDao
import com.chmouel.liseur.data.db.DownloadState

/**
 * Bridges PDF books onto the normal shelf as stub rows, the same way
 * [com.chmouel.liseur.data.markdown.MdShelfBridge] does for Markdown: the
 * shelf row (`url = "pdf:<sha256>"`) carries identity, title, author and
 * cover, while the content lives in `pdfbooks.db` and in a private copy of the
 * file. Upstream code that only understands EPUB must treat these rows as
 * non-EPUB stubs (see `isPdfBook`).
 */
class PdfShelfBridge(private val bookDao: BookDao) {

    companion object {
        const val URL_PREFIX = "pdf:"
        const val SOURCE = "pdf"

        fun urlFor(bookId: String): String = URL_PREFIX + bookId

        fun isPdfUrl(url: String): Boolean = url.startsWith(URL_PREFIX)

        fun bookIdOf(url: String): String? =
            url.takeIf { isPdfUrl(it) }?.removePrefix(URL_PREFIX)?.takeIf { it.isNotEmpty() }
    }

    /** Mirror a PDF book onto the shelf. Idempotent, keeps user overrides. */
    suspend fun register(book: PdfBookEntity) {
        val url = urlFor(book.bookId)
        val existing = bookDao.getByUrl(url)
        val row = existing?.copy(
            title = existing.userTitle?.takeIf { existing.titleOverridden } ?: book.title,
            author = if (existing.authorOverridden) existing.userAuthor else book.author?.takeIf { it.isNotBlank() },
            coverPath = book.coverPath,
        )
            ?: Book(
                url = url,
                title = book.title,
                author = book.author?.takeIf { it.isNotBlank() },
                coverPath = book.coverPath,
                source = SOURCE,
                addedAt = book.importedAt,
                lastOpenedAt = null,
                downloadState = DownloadState.DOWNLOADED,
            )
        if (row != existing) bookDao.upsert(row)
    }

    suspend fun unregister(bookId: String) {
        bookDao.deleteByUrls(listOf(urlFor(bookId)))
    }

    /** Called when a PDF is opened, so "last read" and stats stay live. */
    suspend fun markOpened(book: PdfBookEntity) {
        val url = urlFor(book.bookId)
        if (bookDao.getByUrl(url) == null) register(book)
        bookDao.touchLastOpened(url, System.currentTimeMillis())
    }
}

/** Whether this shelf row is a PDF stub rather than an EPUB. */
fun Book.isPdfBook(): Boolean = PdfShelfBridge.isPdfUrl(url)
