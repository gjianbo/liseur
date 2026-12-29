package com.chmouel.liseur.data.liseursync

import android.util.Log
import androidx.room.withTransaction
import com.chmouel.liseur.data.db.BookFingerprintRow
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdBundle
import com.chmouel.liseur.data.markdown.MdBundleExporter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdImporter
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.isMarkdownBook
import com.chmouel.liseur.data.remote.AccountWriteGate
import com.chmouel.liseur.data.remote.AnsweredFailure
import com.chmouel.liseur.data.remote.RemoteCredentials
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A local edition could not be re-exported to compare with the catalog.
 *
 * This is not the server going quiet: [AnsweredFailure] keeps a sync run from
 * treating it as unreachable and skipping every later stage for the account.
 */
internal class MdBundleLocalFailure(message: String) : IOException(message), AnsweredFailure

/** Gives older uploaded Markdown books the exact edition needed by both sync passes. */
class MdBundleFingerprintRepair(
    private val md: MdDatabase,
    private val library: LiseurDatabase,
    private val importer: MdImporter,
    private val exporter: MdBundleExporter,
    private val cacheDir: File,
    private val http: LiseurSyncHttp,
    private val gate: AccountWriteGate,
) {
    private val books = library.bookDao()
    private val identities = library.workIdentityDao()
    // Digest mismatches stay fixed for one imported snapshot and edition. A
    // later import or a newly resolved edition is checked again.
    private val mismatches = ConcurrentHashMap<MdBook, String>()

    /**
     * Persists the bundle digest of every uploaded Markdown book whose
     * catalog edition and local contents agree.
     *
     * Returns the first transient failure so the run keeps it for a retry.
     * Missing evidence or a different edition leaves the local records as
     * they are and is not a failure.
     */
    suspend fun repair(
        baseUrl: String,
        credentials: RemoteCredentials,
        account: String,
        onlyBookUrl: String?,
        epoch: Long,
    ): IOException? {
        var firstFailure: IOException? = null
        val candidates = if (onlyBookUrl == null) {
            books.booksForSource(MdShelfBridge.SOURCE)
        } else {
            listOfNotNull(books.getByUrl(onlyBookUrl))
        }
        for (book in candidates) {
            if (gate.epoch() != epoch) return firstFailure
            if (!book.isMarkdownBook() || book.browseServerId != null) continue
            val catalogId = book.remoteUuid?.takeIf { it.isNotBlank() } ?: continue
            if (identities.fingerprint(book.url)?.sha256?.isNotBlank() == true) continue
            val alias = identities.alias(book.url, account)?.takeIf { it.usable } ?: continue
            val sha = alias.editionSha?.takeIf { it.isNotBlank() }?.lowercase() ?: continue
            val imported = md.books().get(book.url.removePrefix(MdShelfBridge.URL_PREFIX)) ?: continue
            if (mismatches[imported] == sha) continue

            val catalog = try {
                http.get(
                    LiseurSyncApi.book(baseUrl, catalogId),
                    credentials,
                    expected = setOf(LiseurSyncHttp.NOT_FOUND, LiseurSyncHttp.GONE),
                )
            } catch (rejection: LiseurSyncRejection) {
                Log.i(TAG, "Catalog entry is unavailable for ${book.url}: ${rejection.code}")
                continue
            } catch (error: IOException) {
                Log.i(TAG, "Could not verify the catalog edition for ${book.url}", error)
                firstFailure = firstFailure ?: error
                continue
            }
            if (catalog.optString("book_id") != catalogId || catalog.optString("status") != "active" ||
                catalog.optString("media_type") != MdBundle.MEDIA_TYPE ||
                !sha.equals(catalog.optString("sha256"), ignoreCase = true)
            ) {
                Log.i(TAG, "Catalog edition does not match the work binding for ${book.url}")
                continue
            }
            if (gate.epoch() != epoch) return firstFailure

            val importedSha = imported.bundleSha256
            val size = if (importedSha == null) {
                val snapshot = snapshot(imported)
                if (snapshot == null) {
                    firstFailure = firstFailure ?: MdBundleLocalFailure("could not verify the local edition of ${book.url}")
                    continue
                }
                if (!sha.equals(snapshot.first, ignoreCase = true)) {
                    mismatches[imported] = sha
                    Log.i(TAG, "Local Markdown edition does not match the catalog for ${book.url}")
                    continue
                }
                snapshot.second
            } else {
                if (!sha.equals(importedSha, ignoreCase = true)) {
                    mismatches[imported] = sha
                    Log.i(TAG, "Imported Markdown edition does not match the catalog for ${book.url}")
                    continue
                }
                catalog.optLong("size_bytes").coerceAtLeast(0)
            }

            gate.writing(epoch) {
                importer.withCurrentBook(imported) {
                    library.withTransaction {
                        val current = books.getByUrl(book.url) ?: return@withTransaction
                        if (!current.sameGeneration(book) || current.remoteUuid != catalogId) return@withTransaction
                        val binding = identities.alias(book.url, account) ?: return@withTransaction
                        if (!binding.usable || binding.workId != alias.workId ||
                            !sha.equals(binding.editionSha, ignoreCase = true)
                        ) {
                            return@withTransaction
                        }
                        if (identities.fingerprint(book.url)?.sha256?.isNotBlank() == true) return@withTransaction
                        identities.upsert(
                            BookFingerprintRow(book.url, sha, "", size, current.fileModifiedAt, System.currentTimeMillis()),
                        )
                    }
                }
            }
        }
        return firstFailure
    }

    private suspend fun snapshot(book: MdBook): Pair<String, Long>? = withContext(Dispatchers.IO) {
        val file = File.createTempFile("markdown-verify", ".zip", cacheDir)
        try {
            when (val result = exporter.writeUploadSnapshot(book, file)) {
                is MdBundleExporter.Result.Ok -> result.output.sha256 to result.output.bytes
                is MdBundleExporter.Result.Fail -> {
                    Log.i(TAG, "Could not verify the local edition for ${book.bookId}: ${result.reason}")
                    null
                }
            }
        } finally {
            file.delete()
        }
    }

    private companion object {
        const val TAG = "MdBundleFingerprintRepair"
    }
}
