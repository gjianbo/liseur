package com.chmouel.liseur.data.library
import com.chmouel.liseur.data.pdf.isPdfBook

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.markdown.isMarkdownBook
import com.chmouel.liseur.data.pdf.PdfShelfBridge
import com.chmouel.liseur.data.db.BookFingerprintRow
import com.chmouel.liseur.data.db.WorkIdentityDao
import com.chmouel.liseur.domain.BookFingerprint
import com.chmouel.liseur.domain.BookFingerprints
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The hash of a book's file, worked out once and remembered.
 *
 * Hashing means reading the whole file, which on a phone with a large
 * library on a memory card is slow enough to be felt. So it happens
 * lazily — when something actually needs to name the book to a server,
 * never during a library scan — off the main thread, and the answer is
 * kept.
 *
 * What is kept is tied to the file's modification time. A file rewritten
 * in place is a different set of bytes, and sending reading positions
 * under the old file's name would attach them to the wrong book on every
 * other device.
 */
class BookFingerprintStore(
    private val context: Context,
    private val dao: WorkIdentityDao,
    private val now: () -> Long = System::currentTimeMillis,
) {

    /**
     * The fingerprint of [book]'s file, or null when there is no file
     * here to hash.
     *
     * A book known only from a server catalog has nothing to fingerprint
     * and must fall back to its own identifier and its title; that is
     * not a failure and is not logged as one.
     */
    suspend fun of(book: Book): BookFingerprint? {
        // FORK(gjianbo/liseur): the cached digest is consulted even when the
        // book has no file here. A Markdown bundle never has one, and its
        // digest is the only thing the server matches it by: without this the
        // resolve fell back to title and author and came back with a
        // low-confidence match to a different work with the same title. See
        // docs/UPSTREAM_EDITS.md.
        val cached = dao.fingerprint(book.url)
        // A Markdown book has no file to read or hash: the digest the catalog
        // published when it was downloaded is the only one it will ever have,
        // and it is what the server matches the book by. A PDF's stable sha256
        // is its local book id (pdf:<sha256>) and is the same digest the server
        // stores as content_sha256.
        if (book.isMarkdownBook()) return cached?.fingerprint
        if (book.isPdfBook()) {
            val sha = PdfShelfBridge.bookIdOf(book.url) ?: return cached?.fingerprint
            return cached?.fingerprint ?: BookFingerprint(sha256 = sha, partialMd5 = "", size = 0L)
        }
        if (cached != null && cached.fileModifiedAt == book.fileModifiedAt) {
            return cached.fingerprint
        }
        val url = book.openableUri() ?: return null

        val fresh = read(url) ?: return null
        val saved = dao.saveFingerprint(
            book,
            BookFingerprintRow(
                bookUrl = book.url,
                sha256 = fresh.sha256,
                partialMd5 = fresh.partialMd5,
                fileSize = fresh.size,
                fileModifiedAt = book.fileModifiedAt,
                computedAt = now(),
            ),
        )
        return fresh.takeIf { saved }
    }

    /**
     * The fingerprint of a file that has no library row yet.
     *
     * Nothing is cached, because there is nothing to cache it against:
     * this answers for a file the reader has only just picked, which
     * may turn out to be a book the library already has and may never
     * be shelved at all.
     */
    suspend fun compute(url: String): BookFingerprint? = read(url)

    /**
     * [BookFingerprints.zipDirectory] of the file at [url], or null when
     * it cannot be read at random. It tells editions of a book apart in
     * milliseconds, but no server knows it.
     */
    suspend fun zipDirectory(url: String): String? = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openFileDescriptor(Uri.parse(url), "r")?.let { descriptor ->
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { BookFingerprints.zipDirectory(it.channel) }
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private suspend fun read(url: String): BookFingerprint? = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openInputStream(Uri.parse(url))?.use(BookFingerprints::of)
        } catch (e: IOException) {
            Log.i(TAG, "Could not read the file to fingerprint it", e)
            null
        } catch (e: SecurityException) {
            // A folder whose permission was not persisted, or was
            // revoked when the app was reinstalled.
            Log.i(TAG, "No longer allowed to read the file to fingerprint it", e)
            null
        }
    }

    private companion object {
        const val TAG = "book-fingerprint"
    }
}
