// FORK(gjianbo/liseur): state holder for the native PDF reader.
package com.chmouel.liseur.ui.pdf

import android.annotation.SuppressLint
import android.app.Application
import android.graphics.RectF
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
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

/** One hit of a full-book search. [bounds] are in page points. */
data class PdfSearchResult(val page: Int, val snippet: String, val bounds: List<RectF>)

class PdfReaderViewModel(
    application: Application,
    val bookId: String,
    private val initialPage: Int? = null,
) : AndroidViewModel(application) {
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
    var pageOffset by mutableStateOf(0f)
        private set
    var session by mutableStateOf<PdfDocumentSession?>(null)
        private set
    var ready by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    var submittedQuery by mutableStateOf<String?>(null)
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
        val savedPage = (saved?.page ?: 0).coerceIn(0, maxOf(0, document.pageCount - 1))
        startPage = (initialPage ?: savedPage).coerceIn(0, maxOf(0, document.pageCount - 1))
        startOffset = if (startPage == savedPage) {
            (saved?.offsetFraction ?: 0.0).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
        page = startPage
        pageOffset = startOffset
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
        pageOffset = 0f
    }

    // The screen can close in the gap between a drag and the delayed sharp render.
    fun onViewportMoved(index: Int, fraction: Float) {
        val previous = displayed ?: return
        if (index != page || previous.page != index || previous.offsetFraction == fraction.toDouble()) return
        pageOffset = fraction
        displayed = previous.copy(offsetFraction = fraction.toDouble(), updatedAt = System.currentTimeMillis())
    }

    fun onPageRendered(index: Int, offsetFraction: Float) {
        if (!ready || forgotten || index != page) return
        pageOffset = offsetFraction.coerceIn(0f, 1f)
        if (displayed == null) recorder.onReaderReady()
        if (displayed?.page != index) recorder.onPageTurned(pdfProgression(index, pageCount))
        val position = PdfProgressEntity(
            bookId, index, offsetFraction.coerceIn(0f, 1f).toDouble(), updatedAt = System.currentTimeMillis(),
        )
        displayed = position
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            delay(500)
            displayed?.let { persist(it) }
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

    fun addHighlight(parts: List<PdfPageView.PagePart>, color: Int) {
        viewModelScope.launch {
            container.pdfBooksDatabase.withTransaction {
                for (part in parts) {
                    annotationsRepository.saveHighlight(bookId, part.page, part.rects, part.text, color)
                }
            }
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
        if (!supportsPdfSearch()) return ""
        return session?.use { renderer ->
            renderPageText(renderer, atPage)
        }.orEmpty()
    }

    fun clearSearch() {
        stopSearch()
        submittedQuery = null
        searchResults = emptyList()
        activeMatches = emptyList()
        activeMatchesPage = -1
    }

    /** Searches every page that has a text layer; pure image pages contribute nothing. */
    fun search(query: String) {
        clearSearch()
        val term = query.trim()
        if (term.isEmpty() || !supportsPdfSearch()) return
        submittedQuery = term
        searching = true
        searchProgress = 0 to pageCount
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
        stopSearch()
        activeMatchesPage = page
        activeMatches = bounds
    }
}

@SuppressLint("NewApi") // API 35 or S extension 13, gated by supportsPdfSearch
private fun searchPage(renderer: PdfPages, index: Int, term: String): List<PdfSearchResult> {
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
        val text = content.text.trimEnd('\r', '\n')
        if (text.isBlank()) continue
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

@SuppressLint("NewApi") // API 35 or S extension 13, gated by supportsPdfSearch
private fun renderPageText(renderer: PdfPages, index: Int): String {
    val page = runCatching { renderer.openPage(index) }.getOrNull() ?: return ""
    return try {
        deduplicatedText(page.textContents)
    } catch (_: Throwable) {
        ""
    } finally {
        runCatching { page.close() }
    }
}
