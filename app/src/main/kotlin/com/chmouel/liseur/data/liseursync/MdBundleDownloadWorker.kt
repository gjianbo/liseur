package com.chmouel.liseur.data.liseursync

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.chmouel.liseur.container
import com.chmouel.liseur.data.markdown.MdImporter
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.remote.RemoteHttp
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Fetches a Markdown book bundle and hands it to the importer.
 *
 * It is a worker of its own rather than a branch of the EPUB downloader
 * because the two ends are different: the EPUB path hands a file to Readium,
 * while a bundle is unpacked into the Markdown reader's own storage and
 * registered as an `md:` shelf row. Sharing one worker would mean one of the
 * two paths knowing about the other's format.
 *
 * The book is not in the shelf before this runs. Nothing is written until the
 * import commits, so a download that fails, is cancelled or arrives corrupt
 * leaves the library exactly as it was.
 */
class MdBundleDownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = applicationContext.container
        val bookId = inputData.getString(KEY_BOOK_ID) ?: return giveUp("no book id")

        val server = container.remoteAccount.current() ?: return retry("no account")
        // Queued for one account, woken on another: the id in the input data
        // belongs to whoever asked for it, and a bundle from a stranger's
        // shelf is not this reader's book.
        val expected = inputData.getString(KEY_ACCOUNT_KEY)
        if (expected != null && expected != server.accountKey) {
            return giveUp("$bookId was queued for another account")
        }
        val credentials = server.credentials ?: return giveUp("no credentials")

        val target = File(applicationContext.cacheDir, "bundle-$bookId.zip")
        return try {
            when (val fetched = MdBundleFetcher().fetch(
                server.baseUrl, credentials, bookId, target,
            )) {
                is MdBundleFetcher.Outcome.Fetched -> if (
                    !matchesCatalogDigest(fetched.file, inputData.getString(KEY_SHA256))
                ) {
                    // A ZIP that arrived short is still a ZIP, and importing
                    // it would give the reader a book with its last chapters
                    // missing — so the digest the catalog published decides,
                    // not the archive's shape.
                    Log.w(TAG, "the bundle for $bookId is not the file the catalog described")
                    Result.failure()
                } else when (
                    val imported = container.mdImporter.importBundle(fetched.file)
                ) {
                    is MdImporter.Result.Ok -> {
                        // The catalog's digest, recorded against the shelf row:
                        // it is how this book is named on the server later. A
                        // Markdown book has no file to hash, and without this a
                        // resolve would fall back to the title — which the
                        // server refuses to use for a bundle for good reason.
                        rememberDigest(container, imported.bookId, inputData.getString(KEY_SHA256))
                        // The bundle arrived after this run's naming pass, so
                        // the book has no work alias yet and the Markdown
                        // position pass would skip it until the next scheduled
                        // sync. Ask for this one book now: naming resolves the
                        // bundle by the digest just recorded, and the position
                        // pass that follows lands the reader's place.
                        container.requestBookSync(MdShelfBridge.urlFor(imported.bookId))
                        Result.success()
                    }
                    is MdImporter.Result.Fail -> {
                        // The bytes arrived and are not a book this build can
                        // place: asking again would fetch the same answer.
                        Log.w(TAG, "could not import $bookId: ${imported.reason}")
                        Result.failure()
                    }
                }
                is MdBundleFetcher.Outcome.Refused -> {
                    Log.i(TAG, "the server answered ${fetched.code} for $bookId")
                    // A 5xx is the server being unwell; anything else is a
                    // verdict on the request itself.
                    if (fetched.code >= 500) Result.retry() else Result.failure()
                }
                is MdBundleFetcher.Outcome.Unreachable -> retry(
                    "could not fetch $bookId: ${fetched.reason}",
                )
            }
        } finally {
            target.delete()
        }
    }

    /** Records the digest the catalog published, so `name` resolves by bytes alone. */
    private suspend fun rememberDigest(
        container: com.chmouel.liseur.AppContainer,
        bookId: String,
        sha256: String?,
    ) {
        if (sha256.isNullOrBlank()) return
        container.database.workIdentityDao().upsert(
            com.chmouel.liseur.data.db.BookFingerprintRow(
                bookUrl = com.chmouel.liseur.data.markdown.MdShelfBridge.urlFor(bookId),
                sha256 = sha256,
                partialMd5 = "",
                fileSize = 0,
                // Null, matching the shelf row this book has: `BookFingerprintStore`
                // only trusts a cached digest whose file stamp still matches.
                fileModifiedAt = null,
                computedAt = System.currentTimeMillis(),
            ),
        )
    }

    /**
     * Whether what arrived is the file the catalog named.
     *
     * A catalog that publishes no digest — every provider but liseur-sync —
     * leaves this to the importer's own checks. A catalog that does publish one
     * is taken at its word: a truncated bundle is a valid archive, so nothing
     * about the file itself would reveal that a chapter is missing.
     */
    private fun matchesCatalogDigest(file: File, expected: String?): Boolean {
        if (expected.isNullOrBlank()) return true
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual.equals(expected, ignoreCase = true)
    }

    private fun retry(reason: String): Result {
        Log.i(TAG, reason)
        return Result.retry()
    }

    private fun giveUp(reason: String): Result {
        Log.i(TAG, reason)
        return Result.failure()
    }

    companion object {
        private const val TAG = "MdBundleDownload"

        private const val KEY_BOOK_ID = "book_id"
        private const val KEY_ACCOUNT_KEY = "account_key"
        private const val KEY_SHA256 = "sha256"
        private const val WORK_PREFIX = "md-bundle-"

        /**
         * Queues one bundle download, at most one per book.
         *
         * KEEP rather than REPLACE: a reader who taps download twice asked for
         * the same book, and a second queued copy would import it twice, which
         * is two copies of a picture in a temporary directory for no gain.
         */
        fun enqueue(
            context: Context,
            bookId: String,
            accountKey: String,
            sha256: String?,
            batchId: String? = null,
        ): androidx.work.Operation {
            val input = Data.Builder()
                .putString(KEY_BOOK_ID, bookId)
                .putString(KEY_ACCOUNT_KEY, accountKey)
                .apply { if (!sha256.isNullOrBlank()) putString(KEY_SHA256, sha256) }
                .build()
            val request = OneTimeWorkRequestBuilder<MdBundleDownloadWorker>()
                .setInputData(input)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .apply {
                    // Tagged with the bulk run it belongs to, so "download all"
                    // counts it and can cancel it beside the books: the batch is
                    // read off the work carrying that tag.
                    if (batchId != null) {
                        addTag(
                            com.chmouel.liseur.data.calibre.BookDownloadRepository.batchTag(batchId),
                        )
                    }
                }
                .build()
            return WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_PREFIX + bookId,
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }
}
