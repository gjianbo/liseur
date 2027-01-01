// FORK(gjianbo/liseur): single-threaded owner of the platform PdfRenderer.
package com.chmouel.liseur.ui.pdf

import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Every call into [PdfRenderer] goes through this one handler thread. The
 * renderer is not thread-safe, and both the page view (rendering, selection)
 * and the view model (search, page text) need it.
 */
class PdfDocumentSession(private val file: File) : Closeable {
    private val thread = HandlerThread("pdf-session").apply { start() }
    private val handler = Handler(thread.looper)

    @Volatile
    private var closed = false
    private var descriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null

    var pageCount: Int = 0
        private set

    /** Opens the document on the session thread. False when encrypted or corrupt. */
    suspend fun open(): Boolean =
        suspendCancellableCoroutine { continuation ->
            handler.post {
                val ok =
                    if (closed) {
                        false
                    } else try {
                        val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                        descriptor = fd
                        val opened = PdfRenderer(fd)
                        renderer = opened
                        pageCount = opened.pageCount
                        pageCount > 0
                    } catch (_: Throwable) {
                        closeOnSessionThread()
                        false
                    }
                if (continuation.isActive) continuation.resume(ok)
            }
        }

    /** Queues [block] on the renderer thread; exceptions are swallowed. */
    fun postTask(block: (PdfRenderer) -> Unit) {
        handler.post {
            if (closed) return@post
            val current = renderer ?: return@post
            runCatching { block(current) }
        }
    }

    /** Runs [block] on the renderer thread and suspends for its result. */
    suspend fun <T> use(block: (PdfRenderer) -> T): T? =
        suspendCancellableCoroutine { continuation ->
            handler.post {
                val result =
                    if (closed) {
                        null
                    } else {
                        renderer?.let { current -> runCatching { block(current) }.getOrNull() }
                    }
                if (continuation.isActive) continuation.resume(result)
            }
        }

    override fun close() {
        if (closed) return
        closed = true
        handler.post { closeOnSessionThread() }
        thread.quitSafely()
    }

    private fun closeOnSessionThread() {
        runCatching { renderer?.close() }
        runCatching { descriptor?.close() }
        renderer = null
        descriptor = null
    }
}
