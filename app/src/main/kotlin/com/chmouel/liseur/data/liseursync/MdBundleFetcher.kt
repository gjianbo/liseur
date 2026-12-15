package com.chmouel.liseur.data.liseursync

import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.data.remote.RemoteHttp
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Fetches one book's bytes from a liseur-sync server.
 *
 * Kept apart from the worker that calls it so the three outcomes can be told
 * apart without a WorkManager in the way: a body that arrived, a server that
 * refused, and a network that was not there. They answer three different
 * questions — import it, stop, try later — and a boolean would collapse the
 * last two into "failed", which is how a book behind a flaky connection ends
 * up permanently absent.
 */
internal class MdBundleFetcher(private val http: RemoteHttp = RemoteHttp()) {

    sealed interface Outcome {
        /** The bytes are in [file]. */
        data class Fetched(val file: File) : Outcome

        /** The server answered, and the answer was not a book. */
        data class Refused(val code: Int) : Outcome

        /** Nothing was heard: worth another try. */
        data class Unreachable(val reason: String?) : Outcome
    }

    suspend fun fetch(
        baseUrl: String,
        credentials: RemoteCredentials,
        bookId: String,
        file: File,
    ): Outcome = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(LiseurSyncApi.bookDownload(baseUrl, bookId))
            .also { credentials.signInto(it) }
            .build()
        try {
            http.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Outcome.Refused(response.code)
                }
                val body = response.body
                    ?: return@withContext Outcome.Refused(response.code)
                // Bounded, because the other end decides how many bytes to
                // send: a response that never ends would fill the cache
                // directory the app has to keep room in. The limit is the
                // server's own upload ceiling with room to spare, so a real
                // bundle is far below it.
                var written = 0L
                file.outputStream().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    body.byteStream().use { source ->
                        while (true) {
                            val count = source.read(buffer)
                            if (count < 0) break
                            written += count
                            if (written > MAX_BUNDLE_BYTES) {
                                return@withContext Outcome.Refused(413)
                            }
                            sink.write(buffer, 0, count)
                        }
                    }
                }
                if (written == 0L) {
                    return@withContext Outcome.Refused(response.code)
                }
                Outcome.Fetched(file)
            }
        } catch (error: IOException) {
            Outcome.Unreachable(error.message)
        }
    }

    private companion object {
        /**
         * The largest bundle this reader will accept, in bytes.
         *
         * Larger than the server's default upload limit (200 MiB) so a
         * deployment that raised it is not silently refused here, and small
         * enough that a runaway response cannot exhaust the cache.
         */
        const val MAX_BUNDLE_BYTES = 512L * 1024 * 1024
    }
}
