package com.chmouel.liseur.data.zidian

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

/**
 * Downloads, verifies and installs the Chinese–Chinese dictionary.
 *
 * The release publishes a manifest carrying the archive's SHA-256, so an
 * interrupted or corrupted download is caught before it replaces a working
 * dictionary: the new file is unpacked beside the old one and renamed only
 * once its digest matches.
 */
internal object ZidianInstaller {
    private const val TAG = "ZidianInstaller"
    private const val MAX_ARCHIVE_BYTES = 512L * 1024 * 1024
    private const val MAX_DATABASE_BYTES = 2L * 1024 * 1024 * 1024

    sealed interface Operation {
        data object Idle : Operation
        data class Downloading(val bytes: Long, val total: Long?) : Operation
        data object Verifying : Operation
        data object Installing : Operation
        data class Failed(val reason: String) : Operation
    }

    data class State(
        val version: String? = null,
        val installedBytes: Long = 0,
        val operation: Operation = Operation.Idle,
    ) {
        val isInstalled: Boolean get() = version != null && installedBytes > 0
        val isBusy: Boolean
            get() = operation is Operation.Downloading ||
                operation is Operation.Verifying ||
                operation is Operation.Installing
    }

    private data class Manifest(val version: String, val file: String, val sha256: String, val bytes: Long)

    private val mScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mClient by lazy { OkHttpClient.Builder().build() }
    private val mState = MutableStateFlow(State())
    @Volatile private var mLoaded = false
    @Volatile private var mActiveJob: Job? = null
    @Volatile private var mActiveCall: Call? = null
    @Volatile private var mCancelRequested = false

    fun state(context: Context): StateFlow<State> {
        load(context.applicationContext)
        return mState.asStateFlow()
    }

    fun clearFailure() {
        if (mState.value.operation is Operation.Failed) {
            mState.value = mState.value.copy(operation = Operation.Idle)
        }
    }

    fun cancel() {
        mCancelRequested = true
        mActiveCall?.cancel()
        mActiveJob?.cancel()
    }

    fun install(context: Context) {
        val app = context.applicationContext
        load(app)
        if (mState.value.isBusy) return
        mCancelRequested = false
        mState.value = mState.value.copy(operation = Operation.Downloading(0, null))
        mActiveJob = mScope.launch(start = CoroutineStart.ATOMIC) {
            try {
                val manifest = fetchManifest()
                downloadArchive(app, manifest)
                mState.value = mState.value.copy(operation = Operation.Installing)
                installArchive(app)
                if (!ZidianStore.saveVersion(app, manifest.version)) {
                    throw IOException("Could not record the installed version")
                }
                ZidianLookup.invalidate()
                mState.value = State(
                    version = manifest.version,
                    installedBytes = ZidianStore.installedBytes(app),
                    operation = Operation.Idle,
                )
            } catch (cancelled: CancellationException) {
                mState.value = reload(app)
                throw cancelled
            } catch (error: IOException) {
                settle(app, error.message)
            } catch (error: JSONException) {
                settle(app, error.message)
            } finally {
                mActiveJob = null
                mActiveCall = null
            }
        }
    }

    fun remove(context: Context) {
        val app = context.applicationContext
        load(app)
        cancel()
        ZidianLookup.invalidate()
        ZidianStore.databaseFile(app).delete()
        ZidianStore.forget(app)
        ZidianStore.directory(app).deleteRecursively()
        mState.value = State(operation = Operation.Idle)
    }

    private fun settle(context: Context, reason: String?) {
        if (!mCancelRequested) {
            Log.w(TAG, "install failed: ${reason ?: "unknown"}")
        }
        mState.value = if (mCancelRequested) {
            reload(context)
        } else {
            reload(context).copy(operation = Operation.Failed(reason ?: "Download failed"))
        }
    }

    private fun load(context: Context) {
        if (mLoaded) return
        mLoaded = true
        mState.value = reload(context)
    }

    private fun reload(context: Context): State = State(
        version = ZidianStore.installedVersion(context)?.takeIf { ZidianStore.isInstalled(context) },
        installedBytes = ZidianStore.installedBytes(context),
        operation = Operation.Idle,
    )

    private fun fetchManifest(): Manifest {
        val body = execute(ZidianStore.MANIFEST_URL, MAX_ARCHIVE_BYTES).use { it.readBytes().decodeToString() }
        val root = JSONObject(body)
        val pack = root.getJSONArray("packs").getJSONObject(0)
        return Manifest(
            version = root.getString("version"),
            file = pack.getString("file"),
            sha256 = pack.getString("sha256"),
            bytes = pack.optLong("bytes", 0),
        )
    }

    private fun downloadArchive(context: Context, manifest: Manifest) {
        val url = ZidianStore.MANIFEST_URL.substringBeforeLast('/') + "/" + manifest.file
        val expected = manifest.bytes.takeIf { it > 0 } ?: null
        val archive = File(ZidianStore.directory(context), "download.zip")
        archive.parentFile?.mkdirs()
        try {
            execute(url, MAX_ARCHIVE_BYTES) { read ->
                mState.value = mState.value.copy(operation = Operation.Downloading(read, expected))
            }.use { stream ->
                archive.outputStream().use { sink -> copyBounded(stream, sink, MAX_ARCHIVE_BYTES) }
            }
        } catch (error: IOException) {
            archive.delete()
            throw error
        }
        if (manifest.bytes > 0 && archive.length() != manifest.bytes) {
            archive.delete()
            throw IOException("Archive is ${archive.length()} bytes, expected ${manifest.bytes}")
        }
        mState.value = mState.value.copy(operation = Operation.Verifying)
        val digest = digestOf(archive)
        if (!digest.equals(manifest.sha256, ignoreCase = true)) {
            archive.delete()
            throw IOException("Archive digest does not match the manifest")
        }
    }

    private fun installArchive(context: Context) {
        val directory = ZidianStore.directory(context)
        val archive = File(directory, "download.zip")
        val temporary = File(directory, "${ZidianStore.DATABASE_NAME}.tmp")
        temporary.delete()
        var found = false
        ZipInputStream(archive.inputStream().buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null && !found) {
                if (!entry.isDirectory && entry.name.substringAfterLast('/') == ZidianStore.DATABASE_NAME) {
                    temporary.outputStream().use { sink -> copyBounded(zip, sink, MAX_DATABASE_BYTES) }
                    found = true
                }
                entry = zip.nextEntry
            }
        }
        archive.delete()
        if (!found || temporary.length() == 0L) {
            temporary.delete()
            throw IOException("Archive does not contain ${ZidianStore.DATABASE_NAME}")
        }
        val target = ZidianStore.databaseFile(context)
        if (!temporary.renameTo(target)) {
            temporary.delete()
            throw IOException("Could not move the dictionary into place")
        }
    }

    private fun execute(url: String, limit: Long, onProgress: (Long) -> Unit = {}): InputStream {
        val request = Request.Builder().url(url).build()
        val call = mClient.newCall(request)
        mActiveCall = call
        if (mCancelRequested) call.cancel()
        val response = call.execute()
        if (!response.isSuccessful) {
            response.close()
            throw IOException("HTTP ${response.code} from $url")
        }
        val body = response.body
        if (body.contentLength() > limit) {
            response.close()
            throw IOException("Response is larger than $limit bytes")
        }
        return ProgressStream(body.byteStream(), onProgress)
    }

    private fun copyBounded(source: InputStream, sink: OutputStream, limit: Long) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = source.read(buffer)
            if (read < 0) return
            total += read
            if (total > limit) throw IOException("Unpacked dictionary is larger than $limit bytes")
            sink.write(buffer, 0, read)
        }
    }

    private fun digestOf(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /** Counts bytes as they are read so the card can show a percentage. */
    private class ProgressStream(
        private val mSource: InputStream,
        private val mOnProgress: (Long) -> Unit,
    ) : InputStream() {
        private var mRead = 0L

        override fun read(): Int = mSource.read().also { if (it >= 0) report(1) }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            mSource.read(buffer, offset, length).also { if (it > 0) report(it.toLong()) }

        override fun close() = mSource.close()

        private fun report(count: Long) {
            mRead += count
            mOnProgress(mRead)
        }
    }
}
