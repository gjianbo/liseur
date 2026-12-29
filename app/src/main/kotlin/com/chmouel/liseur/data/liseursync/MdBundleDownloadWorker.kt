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
import com.chmouel.liseur.data.db.BookDao
import com.chmouel.liseur.data.markdown.MdImporter
import com.chmouel.liseur.data.markdown.MdShelfBridge
import java.io.File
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
        val gate = container.accountWriteGate
        val epoch = gate.epoch()

        val server = container.remoteAccount.current() ?: return retry("no account")
        // Queued for one account, woken on another: the id in the input data
        // belongs to whoever asked for it, and a bundle from a stranger's
        // shelf is not this reader's book.
        val expected = inputData.getString(KEY_ACCOUNT_KEY)
        if (expected != null && expected != server.accountKey) {
            return giveUp("$bookId was queued for another account")
        }
        val credentials = server.credentials ?: return giveUp("no credentials")
        val sha256 = inputData.getString(KEY_SHA256)

        val target = File(applicationContext.cacheDir, "bundle-$id.zip")
        return try {
            when (val fetched = MdBundleFetcher().fetch(
                server.baseUrl, credentials, bookId, target,
            )) {
                is MdBundleFetcher.Outcome.Fetched -> when (
                    val imported = gate.writing(epoch) {
                        container.mdImporter.importBundle(fetched.file, sha256).also { result ->
                            if (result is MdImporter.Result.Ok) {
                                rememberDigest(container, result.bookId, result.bundleSha256)
                                linkDownloadedBundle(container.database.bookDao(), result.bookId, bookId)
                                container.requestBookSync(MdShelfBridge.urlFor(result.bookId))
                            }
                        }
                    }
                ) {
                    null -> giveUp("$bookId was queued for an account that changed")
                    is MdImporter.Result.Ok -> Result.success()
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
                // The account is part of the name: with only the book id, an
                // old account's still-queued KEEP work would silently block
                // the new account's request for the same book.
                WORK_PREFIX + accountKey + "-" + bookId,
                ExistingWorkPolicy.KEEP,
                request,
            )
        }
    }
}

/**
 * Gives a freshly imported Markdown shelf row the server's own name for it.
 *
 * A bundle fetched from the server is not a book that lives only on this
 * device. Without the link the library would offer it back for upload —
 * and a re-export has a different zip digest, so that upload would make
 * a second catalog book and a work with none of the reading in it.
 */
internal suspend fun linkDownloadedBundle(bookDao: BookDao, localBookId: String, remoteBookId: String) {
    val url = MdShelfBridge.urlFor(localBookId)
    val current = bookDao.getByUrl(url) ?: return
    if (current.remoteUuid != null && current.remoteUuid != remoteBookId) {
        Log.w("MdBundleDownload", "not linking $url: already linked to ${current.remoteUuid}")
        return
    }
    bookDao.linkToRemote(
        url = url,
        remoteUuid = remoteBookId,
        downloadHref = "/v1/books/$remoteBookId/download",
        coverUrl = null,
        remoteUpdatedAt = System.currentTimeMillis(),
    )
}
