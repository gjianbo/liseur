package com.chmouel.liseur.data.markdown

import com.chmouel.liseur.data.remote.RemoteHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

/** Downloads a Markdown book zip from a user-supplied link into the app cache. */
class MdLinkDownloader(
    private val cacheDir: File,
    private val client: OkHttpClient = RemoteHttp.forDownloads().newBuilder().followSslRedirects(false).build(),
) {
    companion object {
        const val MAX_LINK_ZIP_BYTES = 256L * 1024 * 1024
    }

    suspend fun download(url: String, onProgress: suspend (Long, Long) -> Unit): File =
        withContext(Dispatchers.IO) {
            val target = validatedZipUrl(url)
            val file = File(cacheDir, "md-link-${System.currentTimeMillis()}-${System.nanoTime()}.zip")
            try {
                val request = Request.Builder().url(target).build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val body = response.body
                    val total = body.contentLength()
                    if (total > MAX_LINK_ZIP_BYTES) throw IOException("Zip too large")
                    val buffer = ByteArray(64 * 1024)
                    var read = 0L
                    body.byteStream().use { input ->
                        file.outputStream().buffered().use { output ->
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                read += count
                                if (read > MAX_LINK_ZIP_BYTES) throw IOException("Zip too large")
                                output.write(buffer, 0, count)
                                onProgress(read, total)
                            }
                        }
                    }
                }
                file
            } catch (error: IOException) {
                file.delete()
                throw error
            } catch (error: IllegalArgumentException) {
                file.delete()
                throw error
            } catch (error: CancellationException) {
                file.delete()
                throw error
            }
        }
}

internal fun validatedZipUrl(value: String): HttpUrl {
    val url = value.trim().toHttpUrlOrNull() ?: throw IllegalArgumentException("Invalid URL")
    require(url.scheme.equals("https", ignoreCase = true)) { "Only https links are supported" }
    require(url.username.isEmpty() && url.password.isEmpty()) { "Credentials are not supported in a ZIP link" }
    return url
}
