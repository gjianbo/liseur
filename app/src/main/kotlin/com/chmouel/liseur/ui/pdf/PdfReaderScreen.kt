// FORK(gjianbo/liseur): Compose UI for the native PDF reader, in the EPUB reader's chrome.
package com.chmouel.liseur.ui.pdf

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.outlined.MoreVert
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
import com.chmouel.liseur.data.markdown.MdLanguage
import com.chmouel.liseur.data.pdf.PdfAnnotationEntity
import com.chmouel.liseur.data.pdf.PdfAnnotationRepository
import com.chmouel.liseur.data.pdf.PdfOutlineEntry
import com.chmouel.liseur.data.pdf.PdfRectsCodec
import com.chmouel.liseur.data.pdf.PdfShelfBridge
import com.chmouel.liseur.data.pdf.pdfProgression
import com.chmouel.liseur.data.settings.EInkMode
import com.chmouel.liseur.data.settings.ReaderTheme
import com.chmouel.liseur.domain.DictionaryUrl
import com.chmouel.liseur.reader.annotations.HighlightPalette
import com.chmouel.liseur.reader.annotations.HighlightTint
import com.chmouel.liseur.reader.annotations.NoteEditor
import com.chmouel.liseur.reader.annotations.SelectionAction
import com.chmouel.liseur.reader.annotations.SelectionActionIcon
import com.chmouel.liseur.reader.annotations.SelectionActionLayout
import com.chmouel.liseur.reader.annotations.SelectionActionStyle
import com.chmouel.liseur.reader.annotations.SelectionActions
import com.chmouel.liseur.reader.annotations.SelectionPopup
import com.chmouel.liseur.reader.annotations.lookUpExternally
import com.chmouel.liseur.reader.annotations.openDictionaryEntry
import com.chmouel.liseur.reader.chrome.ChromeEdgeFade
import com.chmouel.liseur.reader.chrome.GoToOpening
import com.chmouel.liseur.reader.chrome.ImmersiveMode
import com.chmouel.liseur.reader.chrome.ReadingScrubber
import com.chmouel.liseur.reader.dictionary.DefinitionQuery
import com.chmouel.liseur.reader.dictionary.DefinitionSheet
import com.chmouel.liseur.reader.dictionary.altLanguageFor
import com.chmouel.liseur.reader.dictionary.definitionLookupLanguages
import com.chmouel.liseur.reader.dictionary.resolveSelectedDefinitionLanguage
import com.chmouel.liseur.reader.progress.BookChapter
import com.chmouel.liseur.reader.progress.ReaderProgress
import com.chmouel.liseur.translate.BookFacts
import com.chmouel.liseur.ui.LocalEInk
import com.chmouel.liseur.ui.ProvideEInk
import com.chmouel.liseur.ui.markdown.MdExplainSheet
import com.chmouel.liseur.ui.theme.LiseurTheme
import com.chmouel.liseur.ui.theme.SystemBarIcons
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private data class NoteDialogTarget(
    val page: Int,
    val rects: List<FloatArray>,
    val selectedText: String,
    val existing: PdfAnnotationEntity?,
)

/** Selection-bar actions that a PDF cannot answer: hidden, never a dead button. */
private val PDF_UNSUPPORTED = listOf(
    SelectionAction.SAVE_VOCABULARY,
    SelectionAction.EXPLAIN,
    SelectionAction.CITATION,
    SelectionAction.OPEN_WITH,
    SelectionAction.WEB_SEARCH,
    SelectionAction.WIKIPEDIA,
    SelectionAction.OPEN_LIBRARY,
    SelectionAction.ASK_BRAVE,
    SelectionAction.DUCK_AI,
)

/** The reader chrome's slide duration, the same beat the EPUB and Markdown bars move with. */
private const val PDF_CHROME_ANIM_MS = 300

@Composable
fun PdfReaderScreen(vm: PdfReaderViewModel) {
    val context = LocalContext.current
    val container = context.container
    val appSettings by container.appSettings.settings.collectAsState(initial = null)
    var filterMode by rememberSaveable { mutableIntStateOf(0) }
    val theme = when (filterMode) {
        1 -> ReaderTheme.BLACK
        2 -> ReaderTheme.SEPIA
        else -> ReaderTheme.LIGHT
    }
    SystemBarIcons(dark = theme.isDarkPage)
    ProvideEInk(appSettings?.eInkMode ?: EInkMode.Default) {
        LiseurTheme(
            darkTheme = theme.isDarkPage,
            dynamicColor = appSettings?.dynamicColor ?: true,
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
                    else -> PdfReaderContent(vm, theme, filterMode, onFilterChange = { filterMode = it })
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
    onFilterChange: (Int) -> Unit,
) {
    val context = LocalContext.current
    val container = context.container
    val appSettings by container.appSettings.settings.collectAsState(initial = null)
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
    var brightness by rememberSaveable { mutableFloatStateOf(-1f) }
    var showContents by rememberSaveable { mutableStateOf(false) }
    var contentsTab by rememberSaveable { mutableIntStateOf(0) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showDisplay by rememberSaveable { mutableStateOf(false) }
    var showMore by rememberSaveable { mutableStateOf(false) }
    var showBookInfo by rememberSaveable { mutableStateOf(false) }
    var deleteConfirm by rememberSaveable { mutableStateOf(false) }
    var jumpDialog by rememberSaveable { mutableStateOf(false) }
    var defineWord by remember { mutableStateOf<DefinitionQuery?>(null) }
    var translatePassage by remember { mutableStateOf<String?>(null) }
    var showExplain by remember { mutableStateOf(false) }
    var noteTarget by remember { mutableStateOf<NoteDialogTarget?>(null) }
    var pdfView by remember { mutableStateOf<PdfPageView?>(null) }
    var attached by remember { mutableStateOf(false) }
    var pageFailed by remember { mutableStateOf(false) }
    val canSearch = supportsPdfSearch()

    val highlightPalette = appSettings?.highlightPalette ?: HighlightPalette()
    val selectionLayout = appSettings?.selectionActionLayout ?: SelectionActionLayout.default

    val window = (context as? Activity)?.window
    DisposableEffect(brightness, window) {
        val original = window?.attributes?.screenBrightness
        if (window != null) {
            val attributes = window.attributes
            attributes.screenBrightness = if (brightness < 0f) {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            } else {
                brightness.coerceIn(0.01f, 1f)
            }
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

    ImmersiveMode(hideSystemBars = !chromeVisible && !showContents)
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

    BoxWithConstraints(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { ctx ->
                PdfPageView(ctx).also { view ->
                    view.listener = object : PdfPageView.Listener {
                        override fun onPageRequested(page: Int) {
                            pageFailed = false
                            vm.onPageRequested(page)
                        }

                        override fun onPageRendered(page: Int, offsetFraction: Float) =
                            vm.onPageRendered(page, offsetFraction)

                        override fun onPageError() {
                            pageFailed = true
                            chromeVisible = true
                        }

                        override fun onSelectionChanged(state: PdfPageView.PdfSelectionState?) {
                            selection = state
                        }

                        override fun onAnnotationTapped(id: Long) {
                            val entity = vm.annotations.firstOrNull { it.id == id } ?: return
                            noteTarget = NoteDialogTarget(
                                page = entity.page,
                                rects = PdfRectsCodec.decode(entity.rectsJson),
                                selectedText = entity.selectedText,
                                existing = entity,
                            )
                        }

                        override fun onExternalLink(uri: String) {
                            runCatching {
                                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
                            }
                        }

                        override fun onToggleChrome() {
                            chromeVisible = !chromeVisible
                        }
                    }
                    pdfView = view
                }
            },
            update = { view ->
                view.annotations = vm.annotations
                view.filterMode = filterMode
                view.searchMatches = if (vm.activeMatchesPage == vm.page) vm.activeMatches else emptyList()
                if (!attached) {
                    attached = true
                    view.attach(document, vm.startPage, vm.startOffset)
                }
            },
            modifier = Modifier.fillMaxSize().windowInsetsPadding(safeInsets),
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
            Column {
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
            )
        }

        // ---- selection bar: the reader's own selection actions, as in EPUB ----
        selection?.let { selected ->
            val density = LocalDensity.current
            val layoutDirection = LocalLayoutDirection.current
            val startInset = with(density) { safePadding.calculateLeftPadding(layoutDirection).toPx() }
            val topInset = with(density) { safePadding.calculateTopPadding().toPx() }
            val anchorX = with(density) { (selected.anchorX + startInset).toDp() }
            val anchorY = with(density) { (selected.anchorY + topInset).toDp() }
            val x = with(density) { (anchorX - maxWidth / 2).roundToPx() }
            val y = with(density) {
                (anchorY - 82.dp).coerceIn(0.dp, (maxHeight - 70.dp).coerceAtLeast(0.dp)).roundToPx()
            }
            val explain = stringResource(R.string.md_explain_action)
            val layout = remember(selectionLayout, explain) {
                val copy = if (selectionLayout.hidden.any { it.action == SelectionAction.COPY }) {
                    selectionLayout.withStyle(SelectionAction.COPY.id, SelectionActionStyle.ICON)
                } else {
                    selectionLayout
                }
                PDF_UNSUPPORTED.fold(copy) { current, action ->
                    current.withStyle(action.id, SelectionActionStyle.HIDDEN)
                }.withLabel(SelectionAction.COMPANION.id, explain)
                    .withIcon(SelectionAction.COMPANION.id, SelectionActionIcon.PERSON_AI)
                    .withStyle(SelectionAction.COMPANION.id, SelectionActionStyle.ICON)
            }
            fun selectedRects(): List<FloatArray> = pdfView?.selectedRectFractions().orEmpty()
            fun finish() = pdfView?.clearSelection()
            SelectionPopup(
                offset = IntOffset(x, y),
                actions = SelectionActions(
                    onHighlight = { tint ->
                        val rects = selectedRects()
                        if (rects.isNotEmpty()) {
                            vm.addHighlight(vm.page, rects, selected.text, tint.color.toArgb())
                        }
                        finish()
                    },
                    onNote = {
                        val rects = selectedRects()
                        if (rects.isNotEmpty()) {
                            noteTarget = NoteDialogTarget(vm.page, rects, selected.text, null)
                        }
                        finish()
                    },
                    onSearch = {
                        val needle = selected.text.trim()
                        finish()
                        if (needle.isNotEmpty()) {
                            searchQuery = needle.take(80)
                            showSearch = true
                            chromeVisible = false
                            vm.search(searchQuery)
                        }
                    },
                    onLookUp = {
                        val word = selected.text.trim().take(60)
                        if (word.isNotEmpty()) {
                            defineWord = DefinitionQuery(word, MdLanguage.guess(word) ?: "en")
                        }
                        finish()
                    },
                    onShare = {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, selected.text)
                        }
                        runCatching { context.startActivity(Intent.createChooser(shareIntent, null)) }
                        finish()
                    },
                    layout = layout,
                    onCopy = {
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText(null, selected.text))
                        Toast.makeText(context, R.string.pdf_copy_done, Toast.LENGTH_SHORT).show()
                        finish()
                    },
                    onTranslate = {
                        translatePassage = selected.text
                        finish()
                    },
                    onCompanion = {
                        val passage = selected.text.trim()
                        val pageOfPassage = vm.page
                        finish()
                        if (passage.isNotEmpty()) {
                            scope.launch {
                                val pageText = vm.pageText(pageOfPassage)
                                explainer.ask(passage, pageText, chapterId = "p$pageOfPassage")
                                showExplain = true
                            }
                        }
                    },
                    onReadAloud = null,
                ),
                activeTint = null,
                palette = highlightPalette,
                onDismiss = { finish() },
                dismissOnOutsideTouch = false,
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
                    pdfView?.goToPage(annotation.page)
                    showContents = false
                },
                onBookmarkDeleted = { bookmark -> vm.deleteBookmark(bookmark.id) },
                onAnnotationDeleted = { annotation -> vm.deleteAnnotation(annotation.id) },
                onClose = { showContents = false },
            )
        }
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
            onBrightness = { brightness = it },
            onDismiss = { showDisplay = false },
        )
    }
    if (canSearch && showSearch) {
        PdfSearchSheet(
            query = searchQuery,
            onQuery = { searchQuery = it },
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
                pdfView?.goToPage(result.page)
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
    noteTarget?.let { target ->
        NoteEditor(
            passage = target.selectedText,
            initialNote = target.existing?.note.orEmpty(),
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
        val language = MdLanguage.guess(passage)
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

    // ---- dictionary ----
    defineWord?.let { query ->
        val appLanguage = LocalConfiguration.current.locales[0].toLanguageTag()
        val defaultLanguage = query.language
        var pickedLanguage by rememberSaveable(query) { mutableStateOf<String?>(null) }
        val language = pickedLanguage ?: defaultLanguage
        val baseUrl = appSettings?.dictionaryBaseUrl ?: DictionaryUrl.DEFAULT_BASE_URL
        DefinitionSheet(
            word = query.word,
            fallbackWords = DefinitionQuery(query.word, language).fallbackWords(),
            languages = remember(language, pickedLanguage != null) {
                definitionLookupLanguages(language, pickedLanguage != null)
            },
            bookLanguage = language,
            strictLanguage = pickedLanguage != null,
            onLanguageSelected = {
                pickedLanguage = resolveSelectedDefinitionLanguage(defaultLanguage, it)
            },
            enabled = appSettings?.dictionaryLookupEnabled == true,
            baseUrl = baseUrl,
            altLanguage = remember(language, appSettings?.dictionaryAltLanguage, appLanguage) {
                altLanguageFor(appSettings?.dictionaryAltLanguage, language, appLanguage)
            },
            onEnable = { scope.launch { container.appSettings.setDictionaryLookupEnabled(true) } },
            onOpenInDictionaryApp = {
                context.lookUpExternally(it, baseUrl)
                defineWord = null
            },
            onOpenInBrowser = { term, site ->
                context.openDictionaryEntry(term, site)
                defineWord = null
            },
            onDismiss = { defineWord = null },
            onLookupSuggestion = { word, suggestionLanguage ->
                defineWord = DefinitionQuery(word, suggestionLanguage ?: query.language)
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

private fun tintOf(color: Int): HighlightTint =
    HighlightTint.entries.firstOrNull { it.color.toArgb() == color } ?: HighlightTint.DEFAULT
