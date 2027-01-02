// FORK(gjianbo/liseur): Compose UI for the native PDF reader, in the EPUB reader's chrome.
package com.chmouel.liseur.ui.pdf

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.chmouel.liseur.R
import com.chmouel.liseur.companion.MdExplainer
import com.chmouel.liseur.container
import com.chmouel.liseur.data.pdf.PdfAnnotationEntity
import com.chmouel.liseur.data.pdf.PdfAnnotationRepository
import com.chmouel.liseur.data.pdf.PdfOutlineEntry
import com.chmouel.liseur.data.pdf.PdfRectsCodec
import com.chmouel.liseur.data.pdf.PdfShelfBridge
import com.chmouel.liseur.data.pdf.pdfProgression
import com.chmouel.liseur.data.settings.AppSettings
import com.chmouel.liseur.data.settings.PdfCropInsets
import com.chmouel.liseur.data.settings.PdfTone
import com.chmouel.liseur.data.settings.PdfZoom
import com.chmouel.liseur.data.settings.ReaderTheme
import com.chmouel.liseur.reader.annotations.HighlightTint
import com.chmouel.liseur.reader.annotations.NoteEditor
import com.chmouel.liseur.reader.annotations.NoteSheet
import com.chmouel.liseur.reader.annotations.NoteSheetActions
import com.chmouel.liseur.reader.annotations.NoteSheetData
import com.chmouel.liseur.reader.chrome.ChromeEdgeFade
import com.chmouel.liseur.reader.chrome.GoToOpening
import com.chmouel.liseur.reader.chrome.ImmersiveMode
import com.chmouel.liseur.reader.chrome.ReadingScrubber
import com.chmouel.liseur.reader.chrome.UltraDimOverlay
import com.chmouel.liseur.reader.chrome.resolveScreenBrightness
import com.chmouel.liseur.reader.progress.BookChapter
import com.chmouel.liseur.reader.progress.ReaderProgress
import com.chmouel.liseur.translate.BookFacts
import com.chmouel.liseur.tts.SpeechReadAloud
import com.chmouel.liseur.ui.LocalEInk
import com.chmouel.liseur.ui.ProvideEInk
import com.chmouel.liseur.ui.markdown.MdExplainSheet
import com.chmouel.liseur.ui.theme.LiseurTheme
import com.chmouel.liseur.ui.theme.SystemBarIcons
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private data class NoteDialogTarget(
    val page: Int,
    val rects: List<FloatArray>,
    val selectedText: String,
    val existing: PdfAnnotationEntity?,
    val draft: String? = null,
)

/** The reader chrome's slide duration, the same beat the EPUB and Markdown bars move with. */
private const val PDF_CHROME_ANIM_MS = 300

@Composable
fun PdfReaderScreen(vm: PdfReaderViewModel) {
    val context = LocalContext.current
    val container = context.container
    val appSettings by container.appSettings.settings.collectAsState(initial = null)
    val savedFilter by container.readerPreferences.pdfFilterMode.collectAsState(initial = null)
    val savedCropMode by container.readerPreferences.pdfCropMode.collectAsState(initial = null)
    val savedCropInsets by container.readerPreferences.pdfCropInsets.collectAsState(initial = null)
    val savedPdfZoom by container.readerPreferences.pdfZoom.collectAsState(initial = null)
    val settings = appSettings
    val systemDark = isSystemInDarkTheme()
    val dark = settings?.themeMode?.isDark(systemDark) ?: systemDark
    val choice = savedFilter ?: PdfTone.FOLLOW_APP
    val resolvedMode = PdfTone.resolve(choice, dark)
    val theme = when (resolvedMode) {
        PdfTone.SMART -> ReaderTheme.DARK
        PdfTone.NIGHT -> ReaderTheme.BLACK
        PdfTone.SEPIA -> ReaderTheme.SEPIA
        else -> ReaderTheme.LIGHT
    }
    val scope = rememberCoroutineScope()
    if (savedFilter == null || settings == null || savedCropMode == null || savedCropInsets == null || savedPdfZoom == null) {
        Box(Modifier.fillMaxSize().background(ReaderTheme.DARK.background))
        return
    }
    SystemBarIcons(dark = theme.isDarkPage)
    ProvideEInk(settings.eInkMode) {
        LiseurTheme(
            darkTheme = theme.isDarkPage,
            dynamicColor = settings.dynamicColor,
            readingPage = theme,
        ) {
            Box(Modifier.fillMaxSize().background(theme.background)) {
                when {
                    vm.failed -> Text(
                        stringResource(R.string.pdf_open_failed),
                        modifier = Modifier.align(Alignment.Center),
                    )
                    vm.book == null || !vm.ready || vm.session == null ->
                        CircularProgressIndicator(Modifier.align(Alignment.Center))
                    else -> PdfReaderContent(
                        vm,
                        theme,
                        choice,
                        resolvedMode,
                        settings,
                        cropMode = savedCropMode!!,
                        cropInsets = savedCropInsets!!,
                        pdfZoom = savedPdfZoom!!,
                        onFilterChange = { mode ->
                            scope.launch { container.readerPreferences.setPdfFilterMode(mode) }
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PdfReaderContent(
    vm: PdfReaderViewModel,
    theme: ReaderTheme,
    filterMode: Int,
    resolvedMode: Int,
    settings: AppSettings,
    cropMode: Int,
    cropInsets: PdfCropInsets,
    pdfZoom: Float,
    onFilterChange: (Int) -> Unit,
) {
    val context = LocalContext.current
    val container = context.container
    val scope = rememberCoroutineScope()
    val book = vm.book ?: return
    val document = vm.session ?: return
    val explainer = remember(vm.bookId) {
        MdExplainer(scope = scope, server = container.companionServer, bookId = vm.bookId, store = null)
    }

    // The page comes first: like the EPUB and Markdown readers the bars start
    // hidden and a tap on the text brings them up.
    var chromeVisible by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<PdfPageView.PdfSelectionState?>(null) }
    val savedBrightness by container.readerPreferences.pdfBrightness.collectAsState(initial = null)
    var brightness by rememberSaveable { mutableFloatStateOf(-1f) }
    LaunchedEffect(savedBrightness) {
        if (brightness < 0f && savedBrightness != null) brightness = savedBrightness!!
    }
    var showContents by rememberSaveable { mutableStateOf(false) }
    var contentsTab by rememberSaveable { mutableIntStateOf(0) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showDisplay by rememberSaveable { mutableStateOf(false) }
    var showMore by rememberSaveable { mutableStateOf(false) }
    var showBookInfo by rememberSaveable { mutableStateOf(false) }
    var deleteConfirm by rememberSaveable { mutableStateOf(false) }
    var jumpDialog by rememberSaveable { mutableStateOf(false) }
    var readingNote by remember { mutableStateOf<Long?>(null) }
    var translateLanguage by remember { mutableStateOf<String?>(null) }
    var explanation by remember { mutableStateOf<NoteDialogTarget?>(null) }
    var explainJob by remember { mutableStateOf<Job?>(null) }
    val narration = remember { container.readAloud as? SpeechReadAloud }
    val readConfigured by container.readAloud.configured.collectAsState()
    var speech by remember { mutableStateOf<Job?>(null) }
    var translatePassage by remember { mutableStateOf<String?>(null) }
    var showExplain by remember { mutableStateOf(false) }
    var noteTarget by remember { mutableStateOf<NoteDialogTarget?>(null) }
    var pdfView by remember { mutableStateOf<PdfPageView?>(null) }
    var attached by remember { mutableStateOf(false) }
    var pageFailed by remember { mutableStateOf(false) }
    val canSearch = supportsPdfSearch()

    val highlightPalette = settings.highlightPalette

    val window = (context as? Activity)?.window
    val resolvedBrightness = resolveScreenBrightness(brightness.takeIf { it >= 0f }, LocalEInk.current)
    DisposableEffect(resolvedBrightness.windowBrightness, window) {
        val original = window?.attributes?.screenBrightness
        if (window != null) {
            val attributes = window.attributes
            attributes.screenBrightness = resolvedBrightness.windowBrightness
            window.attributes = attributes
        }
        onDispose {
            if (window != null && original != null) {
                val attributes = window.attributes
                attributes.screenBrightness = original
                window.attributes = attributes
            }
        }
    }

    val orientation = LocalConfiguration.current.orientation
    LaunchedEffect(orientation) {
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) chromeVisible = false
    }
    ImmersiveMode(hideSystemBars = !chromeVisible && !showContents)
    BackHandler(pdfView?.hasSelection == true) { pdfView?.clearSelection() }
    BackHandler(showContents) { showContents = false }

    val chapters = remember(vm.outline, vm.pageCount) { pdfChapters(vm.outline, vm.pageCount) }
    val chaptersNow = remember(chapters) { { chapters } }
    val ticks = remember(chapters, vm.pageCount) {
        if (vm.pageCount <= 1) {
            emptyList()
        } else {
            chapters.drop(1).map { (it.firstPosition - 1).toFloat() / (vm.pageCount - 1) }
        }
    }
    fun titleAt(page: Int): String =
        chapters.lastOrNull { it.firstPosition <= page + 1 }?.title ?: book.title
    val progress = ReaderProgress(
        position = vm.page + 1,
        totalPositions = vm.pageCount.coerceAtLeast(1),
        totalProgression = pdfProgression(vm.page, vm.pageCount).toFloat(),
        chapterTitle = titleAt(vm.page),
        minutesLeftInChapter = 0,
        minutesLeftInBook = 0,
        positionsLeftInChapter = null,
        isSpeedMeasured = false,
    )

    val eInk = LocalEInk.current
    val chromeEnter = if (eInk) {
        EnterTransition.None
    } else {
        slideInVertically(tween(PDF_CHROME_ANIM_MS)) { -it } + fadeIn(tween(PDF_CHROME_ANIM_MS))
    }
    val chromeExit = if (eInk) {
        ExitTransition.None
    } else {
        slideOutVertically(tween(PDF_CHROME_ANIM_MS)) { -it } + fadeOut(tween(PDF_CHROME_ANIM_MS))
    }

    // The page keeps clear of the status bar, navigation bar and display cutout
    // even while the bars are hidden: the insets are read ignoring visibility,
    // so the reserved bands do not move when the chrome toggles or a swipe
    // brings the bars back over the page.
    val safeInsets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val safePadding = safeInsets.asPaddingValues()
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val safeStart = safePadding.calculateLeftPadding(layoutDirection)
    val safeEnd = safePadding.calculateRightPadding(layoutDirection)
    var topChromeHeight by remember { mutableIntStateOf(0) }
    var bottomChromeHeight by remember { mutableIntStateOf(0) }
    val pageTop = if (chromeVisible && topChromeHeight > 0) {
        with(density) { topChromeHeight.toDp() }
    } else {
        safePadding.calculateTopPadding()
    }
    // A landscape phone is too short to give the scrubber its own band
    // under the page; there it floats over the page as chrome normally does.
    val shortViewport = LocalConfiguration.current.screenHeightDp < 480
    val pageBottom = if (chromeVisible && bottomChromeHeight > 0 && !shortViewport) {
        with(density) { bottomChromeHeight.toDp() }
    } else {
        safePadding.calculateBottomPadding()
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { ctx ->
                PdfPageView(ctx).also { view ->
                    view.listener = object : PdfPageView.Listener {
                        override fun onPageRequested(page: Int) {
                            pageFailed = false
                            explainJob?.cancel()
                            vm.onPageRequested(page)
                        }

                        override fun onPageRendered(page: Int, offsetFraction: Float) =
                            vm.onPageRendered(page, offsetFraction)

                        override fun onViewportMoved(page: Int, offsetFraction: Float) =
                            vm.onViewportMoved(page, offsetFraction)

                        override fun onPageError() {
                            pageFailed = true
                            chromeVisible = true
                        }

                        override fun onSelectionChanged(state: PdfPageView.PdfSelectionState?) {
                            selection = state
                        }

                        override fun onAnnotationTapped(id: Long) {
                            readingNote = id
                        }

                        override fun onExternalLink(uri: String) {
                            runCatching {
                                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
                            }
                        }

                        override fun onToggleChrome() {
                            chromeVisible = !chromeVisible
                        }

                        override fun onSelectionUnavailable(noText: Boolean) {
                            val message = when {
                                !supportsPdfSearch() -> R.string.pdf_selection_unsupported
                                noText -> R.string.pdf_no_selectable_text
                                else -> R.string.selection_text_unavailable
                            }
                            Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
                        }
                    }
                    pdfView = view
                }
            },
            update = { view ->
                view.annotations = vm.annotations
                view.filterMode = resolvedMode
                view.cropMode = cropMode
                view.cropInsets = cropInsets
                view.pageZoom = pdfZoom
                view.searchMatches = if (vm.activeMatchesPage == vm.page) vm.activeMatches else emptyList()
                if (!attached) {
                    attached = true
                    view.attach(document, vm.page, vm.pageOffset)
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(start = safeStart, top = pageTop, end = safeEnd, bottom = pageBottom),
        )

        if (pageFailed) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.pdf_page_failed), color = theme.chromeForeground)
                TextButton(onClick = { pdfView?.goToPage(vm.page) }) {
                    Text(stringResource(R.string.catalog_retry))
                }
            }
        }

        // ---- top bar: the EPUB reader's bar, without the "Aa" a PDF cannot honour ----
        AnimatedVisibility(
            visible = chromeVisible,
            enter = chromeEnter,
            exit = chromeExit,
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Column(Modifier.onSizeChanged { topChromeHeight = it.height }) {
                TopAppBar(
                    title = {
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = { (context as? Activity)?.finish() }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                stringResource(R.string.reader_back),
                            )
                        }
                    },
                    actions = {
                        if (canSearch) {
                            IconButton(onClick = {
                                showSearch = true
                                chromeVisible = false
                            }) {
                                Icon(Icons.Outlined.Search, stringResource(R.string.reader_search))
                            }
                        }
                        IconButton(onClick = {
                            contentsTab = 0
                            showContents = true
                            chromeVisible = false
                        }) {
                            Icon(Icons.AutoMirrored.Outlined.List, stringResource(R.string.reader_contents))
                        }
                        val bookmarked = vm.bookmarks.any { it.page == vm.page }
                        IconButton(onClick = {
                            vm.toggleBookmark(vm.page, pdfView?.currentOffsetFraction() ?: 0f)
                        }) {
                            Icon(
                                if (bookmarked) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                                stringResource(
                                    if (bookmarked) R.string.reader_remove_bookmark else R.string.reader_add_bookmark,
                                ),
                            )
                        }
                        IconButton(onClick = { showDisplay = true }) {
                            Icon(Icons.Outlined.Palette, stringResource(R.string.pdf_display))
                        }
                        IconButton(onClick = { showMore = true }) {
                            Icon(Icons.Outlined.MoreVert, stringResource(R.string.more_options))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = theme.background,
                        titleContentColor = theme.chromeForeground,
                        navigationIconContentColor = theme.chromeForeground,
                        actionIconContentColor = theme.chromeForeground,
                    ),
                )
                ChromeEdgeFade(theme = theme, solidAtTop = true)
            }
        }

        // ---- bottom: the shared scrubber, fed by page numbers ----
        AnimatedVisibility(
            visible = chromeVisible,
            enter = chromeEnter,
            exit = chromeExit,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            ReadingScrubber(
                progress = progress,
                theme = theme,
                chapterTicks = ticks,
                namedChapters = chaptersNow,
                titleAtPosition = { at -> titleAt(at - 1) },
                positionAtProgression = { value ->
                    1 + (value.coerceIn(0f, 1f) * (vm.pageCount - 1).coerceAtLeast(1)).roundToInt()
                },
                onSeek = { target ->
                    val page = (target - 1).coerceIn(0, (vm.pageCount - 1).coerceAtLeast(0))
                    pdfView?.goToPage(page)
                    true
                },
                settlePlace = {},
                positionNow = { vm.page + 1 },
                onGoTo = { opening ->
                    if (opening == GoToOpening.PAGE) {
                        jumpDialog = true
                    } else {
                        contentsTab = 0
                        showContents = true
                    }
                },
                showTitle = true,
                showChapterCount = chapters.isNotEmpty(),
                showPercent = true,
                showSlider = vm.pageCount > 1,
                showPageLabel = true,
                modifier = Modifier.onSizeChanged { bottomChromeHeight = it.height },
            )
        }

        if (speech != null) {
            androidx.compose.material3.FilledTonalButton(
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = pageBottom + 12.dp),
                onClick = { speech?.cancel() },
            ) { Text(stringResource(R.string.read_aloud_stop)) }
        }

        selection?.let { selected ->
            val view = pdfView ?: return@let
            val y = with(density) {
                pdfMenuY(selected.top, selected.bottom, pageTop.toPx(), (maxHeight - pageBottom).toPx(), this.density)
            }
            val target = NoteDialogTarget(selected.start.page, selected.start.rects, selected.text, selected.existing)
            PdfSelectionMenu(
                vm, view, selected, settings, IntOffset(0, y), scope,
                onNote = { noteTarget = target },
                onSearch = { term ->
                    searchQuery = term
                    showSearch = true
                    chromeVisible = false
                    vm.search(term)
                },
                onTranslate = { language ->
                    translateLanguage = language
                    translatePassage = selected.text
                },
                onExplain = {
                    explainJob?.cancel()
                    explainJob = scope.launch {
                        // A selection can span pages; give the explainer the text of all of them.
                        val pageText = buildString {
                            for (page in selected.parts.map { it.page }.distinct()) {
                                if (isNotEmpty()) append('\n')
                                append(vm.pageText(page))
                            }
                        }
                        if (vm.page != selected.page || view.hasSelection) return@launch
                        explanation = target
                        explainer.ask(selected.text, pageText, chapterId = "p${selected.page}")
                        showExplain = true
                    }
                },
                onRead = if (narration != null && readConfigured && speech == null) ({
                    speech = scope.launch {
                        try {
                            if (narration.preview(selected.text).isFailure) {
                                Toast.makeText(context, R.string.read_aloud_notice_unavailable, Toast.LENGTH_SHORT).show()
                            }
                        } finally {
                            speech = null
                        }
                    }
                }) else null,
            )
        }

        // ---- contents, bookmarks, highlights and notes ----
        if (showContents) {
            PdfContentsScreen(
                title = book.title,
                outline = vm.outline,
                currentPage = vm.page,
                bookmarks = vm.bookmarks,
                highlights = vm.annotations.filter { it.kind != PdfAnnotationRepository.KIND_NOTE },
                notes = vm.annotations.filter { it.kind == PdfAnnotationRepository.KIND_NOTE },
                initialTab = contentsTab,
                onOutlineSelected = { entry ->
                    pdfView?.goToPage(entry.pageIndex)
                    showContents = false
                },
                onBookmarkSelected = { bookmark ->
                    pdfView?.goToPage(bookmark.page, bookmark.offsetFraction.toFloat())
                    showContents = false
                },
                onAnnotationSelected = { annotation ->
                    val top = PdfRectsCodec.decode(annotation.rectsJson).minOfOrNull { it[1] }
                    pdfView?.goToPage(annotation.page, topFraction = top)
                    showContents = false
                },
                onBookmarkDeleted = { bookmark -> vm.deleteBookmark(bookmark.id) },
                onAnnotationDeleted = { annotation -> vm.deleteAnnotation(annotation.id) },
                onClose = { showContents = false },
            )
        }
        UltraDimOverlay(resolvedBrightness.dimAlpha)
    }

    // ---- sheets ----
    if (showMore) {
        PdfMoreSheet(
            onSearch = if (canSearch) ({
                showMore = false
                showSearch = true
            }) else null,
            onDisplay = {
                showMore = false
                showDisplay = true
            },
            onBookInfo = {
                showMore = false
                showBookInfo = true
            },
            onDelete = {
                showMore = false
                deleteConfirm = true
            },
            onDismiss = { showMore = false },
        )
    }
    if (showDisplay) {
        PdfDisplaySheet(
            filterMode = filterMode,
            onFilter = onFilterChange,
            brightness = brightness,
            onBrightness = { value ->
                brightness = value
                scope.launch { container.readerPreferences.setPdfBrightness(value) }
            },
            cropMode = cropMode,
            cropInsets = cropInsets,
            zoom = pdfZoom,
            onZoom = { value ->
                scope.launch { container.readerPreferences.setPdfZoom(value) }
            },
            onCropMode = { mode ->
                scope.launch { container.readerPreferences.setPdfCropMode(mode) }
            },
            onCropInsets = { insets ->
                scope.launch { container.readerPreferences.setPdfCropInsets(insets) }
            },
            onRedetectCrop = { pdfView?.redetectCrop() },
            onDismiss = { showDisplay = false },
        )
    }
    if (canSearch && showSearch) {
        PdfSearchSheet(
            query = searchQuery,
            onQuery = {
                searchQuery = it
                if (it.trim() != vm.submittedQuery) vm.clearSearch()
            },
            searched = vm.submittedQuery == searchQuery.trim(),
            searching = vm.searching,
            progress = vm.searchProgress,
            results = vm.searchResults,
            onSearch = { vm.search(searchQuery) },
            onClose = {
                vm.stopSearch()
                showSearch = false
            },
            onOpen = { result ->
                vm.showMatches(result.page, result.bounds)
                pdfView?.goToPage(result.page, topPoint = result.bounds.minOfOrNull { it.top })
                showSearch = false
            },
        )
    }
    if (showBookInfo) {
        PdfBookInfoDialog(
            title = book.title,
            author = book.author,
            pages = vm.pageCount,
            onDismiss = { showBookInfo = false },
        )
    }
    if (deleteConfirm) {
        AlertDialog(
            onDismissRequest = { deleteConfirm = false },
            title = { Text(stringResource(R.string.md_more_delete)) },
            text = { Text(stringResource(R.string.md_more_delete_detail)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteConfirm = false
                    vm.forgetBook(
                        onDone = { (context as? Activity)?.finish() },
                        onError = {
                            Toast.makeText(context, R.string.pdf_delete_failed, Toast.LENGTH_LONG).show()
                            (context as? Activity)?.finish()
                        },
                    )
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirm = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    // ---- go to page ----
    if (jumpDialog) {
        var input by remember { mutableStateOf((vm.page + 1).toString()) }
        AlertDialog(
            onDismissRequest = { jumpDialog = false },
            title = { Text(stringResource(R.string.pdf_jump_title)) },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { value -> input = value.filter { it.isDigit() }.take(6) },
                    label = { Text(stringResource(R.string.pdf_jump_hint, vm.pageCount)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = input.toIntOrNull()
                    if (target != null && target in 1..vm.pageCount) {
                        pdfView?.goToPage(target - 1)
                    }
                    jumpDialog = false
                }) { Text(stringResource(R.string.pdf_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { jumpDialog = false }) {
                    Text(stringResource(R.string.pdf_cancel))
                }
            },
        )
    }

    // ---- note editor: the EPUB/Markdown one, without a locator to carry ----
    vm.annotations.firstOrNull { it.id == readingNote }?.let { mark ->
        NoteSheet(
            note = NoteSheetData(mark.note, tintOf(mark.color), stringResource(R.string.pdf_page_only, mark.page + 1),
                mark.createdAt, mark.updatedAt.takeIf { it != mark.createdAt }?.times(1000)),
            passage = mark.selectedText,
            theme = theme,
            palette = highlightPalette,
            actions = NoteSheetActions(
                onEdit = {
                    noteTarget = NoteDialogTarget(mark.page, PdfRectsCodec.decode(mark.rectsJson), mark.selectedText, mark)
                    readingNote = null
                },
                onRecolour = { vm.updateColor(mark.id, it.color.toArgb()) },
                onShare = { context.sharePdfText(mark.selectedText + "\n\n" + mark.note, book.title) },
                onDelete = { vm.deleteAnnotation(mark.id); readingNote = null },
            ),
            onDismiss = { readingNote = null },
        )
    }
    noteTarget?.let { target ->
        NoteEditor(
            passage = target.selectedText,
            initialNote = target.draft ?: target.existing?.note.orEmpty(),
            initialTint = target.existing?.let { tintOf(it.color) } ?: highlightPalette.passageNoteTint,
            theme = theme,
            palette = highlightPalette,
            titleRes = R.string.annotation_note_title,
            hintRes = R.string.annotation_note_hint,
            clearRes = R.string.annotation_note_remove,
            onSave = { note, tint ->
                val color = tint?.color?.toArgb() ?: PdfPageView.DEFAULT_HIGHLIGHT
                val existing = target.existing
                if (existing != null) {
                    vm.updateNote(existing.id, note, color)
                } else {
                    vm.saveNote(target.page, target.rects, target.selectedText, note, color)
                }
                noteTarget = null
            },
            onDismiss = { noteTarget = null },
            canClear = target.existing?.note?.isNotBlank() == true,
        )
    }

    // ---- translation ----
    translatePassage?.let { passage ->
        val language = translateLanguage
        container.translate.Sheet(
            passage = passage,
            declared = listOfNotNull(language),
            onDismiss = { translatePassage = null },
            bookUrl = PdfShelfBridge.urlFor(vm.bookId),
            book = {
                BookFacts(
                    title = vm.book?.title,
                    author = vm.book?.author,
                    chapter = "${vm.page + 1}",
                    language = language,
                )
            },
        )
    }

    // ---- AI explanation ----
    if (showExplain) {
        MdExplainSheet(
            explainer = explainer,
            onDismiss = { showExplain = false },
            onCopy = { text ->
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(null, text))
            },
            onSaveNote = { answer ->
                explanation?.let { target ->
                    noteTarget = target.copy(draft = answer)
                    explainer.close()
                    showExplain = false
                }
            },
            onAskQuestion = explainer::askQuestion,
        )
    }
}

/** Outline entries as the shared scrubber's chapters, one per page. */
private fun pdfChapters(outline: List<PdfOutlineEntry>, pageCount: Int): List<BookChapter> {
    if (pageCount <= 0) return emptyList()
    val seen = HashSet<Int>()
    val ordered = outline.filter { it.pageIndex in 0 until pageCount && seen.add(it.pageIndex) }
        .sortedBy { it.pageIndex }
    return ordered.mapIndexed { index, entry ->
        BookChapter(
            title = entry.title.ifBlank { (entry.pageIndex + 1).toString() },
            firstPosition = entry.pageIndex + 1,
            lastPosition = ordered.getOrNull(index + 1)?.pageIndex ?: pageCount,
        )
    }
}

internal fun tintOf(color: Int): HighlightTint =
    HighlightTint.entries.firstOrNull { it.color.toArgb() == color } ?: HighlightTint.DEFAULT
