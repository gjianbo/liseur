// FORK(gjianbo/liseur): state holder for the native PDF reader.
package com.chmouel.liseur.ui.pdf

import android.annotation.SuppressLint
import android.app.Application
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.chmouel.liseur.container
import com.chmouel.liseur.data.pdf.PdfAnnotationEntity
import com.chmouel.liseur.data.pdf.PdfBookEntity
import com.chmouel.liseur.data.pdf.PdfBookmarkEntity
import com.chmouel.liseur.data.pdf.PdfOutlineCodec
import com.chmouel.liseur.data.pdf.PdfOutlineEntry
import com.chmouel.liseur.data.pdf.PdfProgressEntity
import com.chmouel.liseur.data.pdf.PdfProgressProjection
import com.chmouel.liseur.data.pdf.PdfShelfBridge
import com.chmouel.liseur.data.pdf.pdfProgression
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.VANILLA_ICE_CREAM)
internal fun supportsPdfSearch(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

/** One hit of a full-book search. [bounds] are in page points. */
data class PdfSearchResult(val page: Int, val snippet: String, val bounds: List<RectF>)

class PdfReaderViewModel(application: Application, val bookId: String) : AndroidViewModel(application) {
    private val container = application.container
    private val dao = container.pdfBooksDatabase.pdfDao()
    private val bridge = container.pdfShelfBridge
    private val annotationsRepository = container.pdfAnnotationRepository

    var book by mutableStateOf<PdfBookEntity?>(null)
        private set
    var outline by mutableStateOf<List<PdfOutlineEntry>>(emptyList())
        private set
    var annotations by mutableStateOf<List<PdfAnnotationEntity>>(emptyList())
        private set
    var bookmarks by mutableStateOf<List<PdfBookmarkEntity>>(emptyList())
        private set
    var page by mutableStateOf(0)
        private set
    var pageCount by mutableStateOf(0)
        private set
    var startPage by mutableStateOf(0)
        private set
    var startOffset by mutableStateOf(0f)
        private set
    var session by mutableStateOf<PdfDocumentSession?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    var searching by mutableStateOf(false)
        private set
    var searchResults by mutableStateOf<List<PdfSearchResult>>(emptyList())
        private set
    var searchProgress by mutableStateOf(0 to 0)
        private set
    var activeMatchesPage by mutableStateOf(-1)
        private set
    var activeMatches by mutableStateOf<List<RectF>>(emptyList())
        private set

    // onResume can precede every suspend point in load(). Queue it immediately.
    private val recorder = container.readingSessions.recorder(PdfShelfBridge.urlFor(bookId))
    private var forgotten = false
    private var progressJob: Job? = null
    private var searchJob: Job? = null
    private var displayed: PdfProgressEntity? = null

    init {
        viewModelScope.launch { dao.bookmarks(bookId).collect { bookmarks = it } }
        viewModelScope.launch { dao.annotations(bookId).collect { annotations = it } }
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val entity = runCatching { dao.book(bookId) }.getOrNull()
        if (entity == null) {
            failed = true
            return
        }
        book = entity
        outline = PdfOutlineCodec.decode(entity.outlineJson)
        runCatching { bridge.markOpened(entity) }
        val saved = runCatching { dao.progress(bookId) }.getOrNull()
        val document = PdfDocumentSession(File(entity.filePath))
        val opened = try {
            withContext(Dispatchers.IO) { document.open() }
        } catch (cancelled: CancellationException) {
            // The activity went away while the renderer was opening: release
            // its thread and descriptor instead of leaking them.
            document.close()
            throw cancelled
        }
        if (!opened) {
            failed = true
            document.close()
            return
        }
        session = document
        pageCount = document.pageCount
        startPage = (saved?.page ?: 0).coerceIn(0, maxOf(0, document.pageCount - 1))
        startOffset = (saved?.offsetFraction ?: 0.0).toFloat().coerceIn(0f, 1f)
        page = startPage
        ready = true
    }

    // ---- lifecycle ----

    fun onResumed() {
        recorder.onResumed()
    }

    fun onPaused() {
        recorder.onPaused()
        progressJob?.cancel()
        displayed?.let { position -> viewModelScope.launch { persist(position) } }
    }

    fun onPageRequested(target: Int) {
        page = target
    }

    fun onPageRendered(index: Int, offsetFraction: Float) {
        if (!ready || forgotten || index != page) return
        if (displayed == null) recorder.onReaderReady()
        recorder.onPageTurned(pdfProgression(index, pageCount))
        val position = PdfProgressEntity(
            bookId, index, offsetFraction.coerceIn(0f, 1f).toDouble(), updatedAt = System.currentTimeMillis(),
        )
        displayed = position
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            delay(500)
            persist(position)
        }
    }

    private suspend fun persist(position: PdfProgressEntity) {
        if (forgotten) return
        try {
            if (dao.saveIfPresent(position)) {
                PdfProgressProjection.project(
                    container.database,
                    bookId,
                    position.page,
                    pageCount,
                    position.offsetFraction,
                    position.updatedAt,
                    onlyIfNewer = true,
                )
                requestSync()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: android.database.SQLException) {
            // A later checkpoint or close will retry the last displayed position.
        }
    }

    /** The shelf row is the book's sync identity; a change wakes the same worker the EPUB reader does. */
    private fun requestSync() {
        runCatching { container.requestBookSync(PdfShelfBridge.urlFor(bookId)) }
    }

    override fun onCleared() {
        searchJob?.cancel()
        progressJob?.cancel()
        displayed?.let { position -> container.applicationScope.launch { persist(position) } }
        recorder.close()
        session?.close()
        session = null
        super.onCleared()
    }

    fun forgetBook(onDone: () -> Unit, onError: () -> Unit) {
        if (forgotten) return
        forgotten = true
        progressJob?.cancel()
        searchJob?.cancel()
        // The confirmed deletion must finish even if the activity closes during cleanup.
        container.applicationScope.launch {
            try {
                recorder.close().await()
                container.bookRemoval.deleteByUrls(listOf(PdfShelfBridge.urlFor(bookId)))
                withContext(Dispatchers.Main.immediate) { onDone() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                withContext(Dispatchers.Main.immediate) { onError() }
            }
        }
    }

    // ---- bookmarks ----

    fun toggleBookmark(atPage: Int, offsetFraction: Float) {
        viewModelScope.launch {
            val existing = dao.bookmarksAt(bookId, atPage)
            if (existing.isNotEmpty()) {
                existing.forEach { dao.deleteBookmark(it.id) }
            } else {
                dao.insertBookmark(
                    PdfBookmarkEntity(
                        bookId = bookId,
                        page = atPage,
                        offsetFraction = offsetFraction.toDouble(),
                        title = (atPage + 1).toString(),
                        createdAt = System.currentTimeMillis(),
                    ),
                )
            }
            requestSync()
        }
    }

    fun deleteBookmark(id: Long) {
        viewModelScope.launch {
            dao.deleteBookmark(id)
            requestSync()
        }
    }

    // ---- annotations ----

    fun addHighlight(atPage: Int, rects: List<FloatArray>, selectedText: String, color: Int) {
        viewModelScope.launch {
            annotationsRepository.saveHighlight(bookId, atPage, rects, selectedText, color)
            requestSync()
        }
    }

    fun saveNote(atPage: Int, rects: List<FloatArray>, selectedText: String, note: String, color: Int) {
        viewModelScope.launch {
            annotationsRepository.saveNote(bookId, atPage, rects, selectedText, note, color)
            requestSync()
        }
    }

    fun updateNote(id: Long, note: String, color: Int) {
        viewModelScope.launch {
            annotationsRepository.updateNote(id, note, color)
            requestSync()
        }
    }

    fun updateColor(id: Long, color: Int) {
        viewModelScope.launch {
            annotationsRepository.updateColor(id, color)
            requestSync()
        }
    }

    fun deleteAnnotation(id: Long) {
        viewModelScope.launch {
            annotationsRepository.delete(id)
            requestSync()
        }
    }

    // ---- text layer ----

    /** De-duplicated page text (fake-bold PDFs draw the same line several times). */
    suspend fun pageText(atPage: Int): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return ""
        return session?.use { renderer ->
            renderPageText(renderer, atPage)
        }.orEmpty()
    }

    /** Searches every page that has a text layer; pure image pages contribute nothing. */
    fun search(query: String) {
        searchJob?.cancel()
        val term = query.trim()
        if (term.isEmpty()) {
            searchResults = emptyList()
            searching = false
            return
        }
        if (!supportsPdfSearch()) return
        searching = true
        searchResults = emptyList()
        searchProgress = 0 to pageCount
        activeMatches = emptyList()
        activeMatchesPage = -1
        searchJob = viewModelScope.launch {
            val document = session ?: run {
                searching = false
                return@launch
            }
            val collected = ArrayList<PdfSearchResult>()
            val total = pageCount
            for (index in 0 until total) {
                if (!isActive) break
                val found = document.use { renderer -> searchPage(renderer, index, term) }.orEmpty()
                if (found.isNotEmpty()) {
                    collected.addAll(found)
                    searchResults = collected.toList()
                }
                searchProgress = (index + 1) to total
            }
            searching = false
        }
    }

    fun stopSearch() {
        searchJob?.cancel()
        searching = false
    }

    fun showMatches(page: Int, bounds: List<RectF>) {
        activeMatchesPage = page
        activeMatches = bounds
    }
}

@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
private fun searchPage(renderer: PdfRenderer, index: Int, term: String): List<PdfSearchResult> {
    val page = runCatching { renderer.openPage(index) }.getOrNull() ?: return emptyList()
    return try {
        val matches = runCatching { page.searchText(term) }.getOrNull().orEmpty()
        if (matches.isEmpty()) return emptyList()
        val text = deduplicatedText(page.textContents)
        matches.map { match ->
            val start = match.textStartIndex.coerceAtLeast(0)
            PdfSearchResult(index, snippetAround(text, start, term.length), match.bounds.map { RectF(it) })
        }
    } catch (_: Throwable) {
        emptyList()
    } finally {
        runCatching { page.close() }
    }
}

@SuppressLint("NewApi") // only called behind the API 35 / extension checks
private fun deduplicatedText(contents: List<android.graphics.pdf.content.PdfPageTextContent>): String {
    val seen = HashSet<String>()
    val lines = ArrayList<String>()
    for (content in contents) {
        val text = content.text.trim()
        if (text.isEmpty()) continue
        val first = content.bounds.firstOrNull()
        val key = "$text|${first?.left}|${first?.top}|${first?.right}|${first?.bottom}"
        if (seen.add(key)) lines.add(text)
    }
    return lines.joinToString("\n")
}

private fun snippetAround(text: String, start: Int, length: Int): String {
    if (text.isEmpty()) return ""
    val from = (start - 16).coerceAtLeast(0)
    val to = (start + length + 24).coerceAtMost(text.length)
    val body = text.substring(from.coerceAtMost(text.length), to.coerceAtLeast(from.coerceAtMost(text.length)))
    return body.replace(Regex("\\s+"), " ").trim()
}

@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
private fun renderPageText(renderer: PdfRenderer, index: Int): String {
    val page = runCatching { renderer.openPage(index) }.getOrNull() ?: return ""
    return try {
        deduplicatedText(page.textContents)
    } catch (_: Throwable) {
        ""
    } finally {
        runCatching { page.close() }
    }
}
