package com.chmouel.liseur.ui.markdown

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Subject
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.chmouel.liseur.R
import com.chmouel.liseur.data.markdown.MdHtml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.chmouel.liseur.reader.annotations.HighlightPalette
import com.chmouel.liseur.reader.annotations.SelectionAction
import com.chmouel.liseur.reader.annotations.SelectionActionLayout
import com.chmouel.liseur.reader.annotations.SelectionActionStyle
import com.chmouel.liseur.reader.annotations.SelectionActions
import com.chmouel.liseur.reader.annotations.SelectionPopup
import kotlin.math.roundToInt
/** Actions the selection bar can carry that this reader has no answer for. */
private val UNSUPPORTED = listOf(
    SelectionAction.SAVE_VOCABULARY,
    SelectionAction.READ_ALOUD,
    SelectionAction.CITATION,
    SelectionAction.OPEN_WITH,
    SelectionAction.WEB_SEARCH,
    SelectionAction.WIKIPEDIA,
    SelectionAction.OPEN_LIBRARY,
    SelectionAction.ASK_BRAVE,
    SelectionAction.DUCK_AI,
)


@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MdReaderScreen(
    state: MdReaderUiState,
    selectionLayout: SelectionActionLayout,
    highlightPalette: HighlightPalette,
    onBack: () -> Unit,
    onSelectChapter: (String) -> Unit,
    onOpenContents: () -> Unit,
    onOpenTypography: () -> Unit,
    onOpenBookInfo: () -> Unit,
    /** A tapped picture, by its source in the page and its alternative text. */
    onOpenImage: (String, String) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenRecap: () -> Unit,
    /** How far through the chapter on screen, 0..1. */
    chapterProgress: Float,
    onAction: (MdSelectionAction) -> Unit,
    onPosition: (MdPagePosition) -> Unit,
    bookmarked: Boolean,
) {
    var auto by remember { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    // The bars are the reader's to hide: a tap on the text toggles them, so the page
    // gets the whole screen the way the EPUB reader does. They start shown, so the
    // title and the way back are never something to guess at.
    var chrome by remember { mutableStateOf(true) }
    // The footer's slider moves the page, and only the page can: it is built below.
    val seek = remember { mutableStateOf<((Float) -> Unit)?>(null) }
    BackHandler(auto > 0) { auto = 0 }
    Scaffold(
        topBar = {
            AnimatedVisibility(visible = chrome) {
                TopAppBar(
                title = { Text(state.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSearch) {
                        Icon(Icons.Default.Search, stringResource(R.string.reader_search))
                    }
                    IconButton(onClick = onOpenTypography) {
                        Icon(Icons.Default.FormatSize, stringResource(R.string.reader_typography))
                    }
                    IconButton(onClick = onOpenContents) {
                        Icon(Icons.AutoMirrored.Filled.List, stringResource(R.string.reader_contents))
                    }
                    IconButton(onClick = { onAction(MdSelectionAction.Bookmark) }) {
                        // Filled while the block on screen is bookmarked, so the
                        // tap shows its result here and not only in a toast.
                        Icon(
                            if (bookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                            stringResource(
                                if (bookmarked) R.string.reader_remove_bookmark else R.string.reader_add_bookmark,
                            ),
                        )
                    }
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.more_options))
                    }
                    }
                )
            }
        },
        bottomBar = {
            AnimatedVisibility(visible = chrome) {
                val index = state.chapters.indexOfFirst { it.chapterId == state.currentChapterId }
                MdReaderControls(
                    chapterTitle = state.currentTitle ?: state.title,
                    chapterIndex = index,
                    chapterCount = state.chapters.size,
                    bookPercent = (state.position * 100).roundToInt(),
                    chapterProgress = chapterProgress,
                    onSeek = { fraction -> seek.value?.invoke(fraction) },
                    onPreviousChapter = {
                        state.chapters.getOrNull(index - 1)?.let { onSelectChapter(it.chapterId) }
                    },
                    onNextChapter = {
                        state.chapters.getOrNull(index + 1)?.let { onSelectChapter(it.chapterId) }
                    },
                    onJump = onOpenContents,
                )
            }
        },
    ) { pad ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
            val context = LocalContext.current
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            val latestState by rememberUpdatedState(state)
            val currentAction by rememberUpdatedState(onAction)
            val currentLink by rememberUpdatedState(onSelectChapter)
            val positionChanged by rememberUpdatedState(onPosition)
            var renderer by remember { mutableIntStateOf(0) }
            key(renderer) {
                val web = remember(context) {
                    MdWebView(
                        context,
                        onSelection = { text, anchor, x, y ->
                            if (text.isBlank()) currentAction(MdSelectionAction.Dismiss)
                            else currentAction(MdSelectionAction.Selected(text, anchor, x, y))
                        },
                        onLink = { currentLink(it) },
                        onPosition = { positionChanged(it) },
                        // While the page scrolls by itself, a tap means "stop", not
                        // "show me the bars": the reader reached for the page.
                        onTap = { if (auto > 0) auto = 0 else chrome = !chrome },
                        onImage = { src, alt -> onOpenImage(src, alt) },
                        onRenderGone = { renderer++ },
                    ).also { built -> seek.value = { fraction -> built.scrollToFraction(fraction.toDouble()) } }
                }
                val onTouch = rememberUpdatedState { if (auto > 0) auto = 0 }
                AndroidView(
                    factory = {
                        web.view.apply {
                            setOnTouchListener { _, event ->
                                if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) onTouch.value()
                                false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { it.destroy() },
                )
                DisposableEffect(web, lifecycle) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_PAUSE) web.checkpoint()
                    }
                    lifecycle.addObserver(observer)
                    onDispose { lifecycle.removeObserver(observer) }
                }
                DisposableEffect(auto > 0) {
                    val window = (context as? android.app.Activity)?.window
                    if (auto > 0) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                }
                var loaded by remember { mutableStateOf<MdPageKey?>(null) }
                var initialJump by remember { mutableStateOf<Pair<String?, String?>?>(null) }
                LaunchedEffect(state.pageKey, state.assetDir) {
                    val chapterHtml = state.currentHtml ?: return@LaunchedEffect
                    val html = withContext(Dispatchers.Default) { MdHtml.sanitize(chapterHtml) }
                    val current = latestState
                    initialJump = current.jumpAnchor to current.jumpToText
                    web.load(current.currentChapterId, html, current.assetDir, current.theme, current.typography,
                        current.marks, current.anchoredMarks, current.jumpToText, current.jumpAnchor, auto)
                    loaded = current.pageKey
                    web.setAutoScroll(auto)
                }
                LaunchedEffect(state.theme) { web.applyTheme(state.theme) }
                LaunchedEffect(state.typography) { web.applyTypography(state.typography) }
                LaunchedEffect(state.marks) { web.applyMarks(state.marks) }
                LaunchedEffect(state.anchoredMarks) { web.applyRanges(state.anchoredMarks) }
                LaunchedEffect(state.jumpAnchor, state.jumpToText) {
                    val target = state.jumpAnchor to state.jumpToText
                    if (loaded == state.pageKey && target != initialJump) {
                        if (target.first != null) web.jump(target.first!!, target.second)
                        else target.second?.let(web::findText)
                    }
                    initialJump = null
                }
                LaunchedEffect(auto) { web.setAutoScroll(auto) }
                if (state.selectedText != null) {
                    val density = LocalDensity.current
                    val x = with(density) { (state.selectionX.dp - maxWidth / 2).roundToPx() }
                    val y = with(density) {
                        (state.selectionY.dp - 82.dp).coerceIn(0.dp, (maxHeight - 70.dp).coerceAtLeast(0.dp)).roundToPx()
                    }
                    fun run(action: MdSelectionAction) {
                        onAction(action)
                        web.clearSelection()
                    }
                    val explain = stringResource(R.string.md_explain_action)
                    // A phone bar is full at seven icons: the word pushes share and
                    // copy off the edge, and the bar does not scroll. Only a screen
                    // with room for it gets the label.
                    val wide = LocalConfiguration.current.screenWidthDp >= 600
                    val layout = remember(selectionLayout, explain, wide) {
                        val copy = if (selectionLayout.hidden.any { it.action == SelectionAction.COPY }) {
                            selectionLayout.withStyle(SelectionAction.COPY.id, SelectionActionStyle.ICON)
                        } else {
                            selectionLayout
                        }
                        // The Markdown reader explains the passage where the EPUB
                        // reader asks its companion about a character: same action,
                        // different promise, so the button says what it does and
                        // carries the word beside the icon a reader would have to guess.
                        // The layout is the EPUB reader's, and a reader may have put actions
                        // in it that this reader does not do. A button that does nothing
                        // when tapped is worse than one that is not there.
                        UNSUPPORTED.fold(copy) { layout, action ->
                            layout.withStyle(action.id, SelectionActionStyle.HIDDEN)
                        }.withLabel(SelectionAction.COMPANION.id, explain)
                            .withStyle(
                                SelectionAction.COMPANION.id,
                                if (wide) SelectionActionStyle.BOTH else SelectionActionStyle.ICON,
                            )
                    }
                    SelectionPopup(
                        offset = IntOffset(x, y),
                        actions = SelectionActions(
                            onHighlight = { run(MdSelectionAction.Highlight(it)) },
                            onNote = { run(MdSelectionAction.Note) },
                            onSearch = { run(MdSelectionAction.Search) },
                            onLookUp = { run(MdSelectionAction.Dictionary) },
                            onShare = { run(MdSelectionAction.Share) },
                            onCopy = { run(MdSelectionAction.Copy) },
                            onTranslate = { run(MdSelectionAction.Translate) },
                            onCompanion = { run(MdSelectionAction.Explain) },
                            layout = layout,
                        ),
                        activeTint = null,
                        palette = highlightPalette,
                        onDismiss = { run(MdSelectionAction.Dismiss) },
                        dismissOnOutsideTouch = false,
                    )
                }
            }
        }
    }
    if (menuOpen) {
        MdMoreSheet(
            autoScrolling = auto > 0,
            onAutoScroll = { on -> auto = if (on) 42 else 0 },
            onSlower = { auto = (auto - 15).coerceAtLeast(15) },
            onFaster = { auto = (auto + 15).coerceAtMost(180) },
            onRecap = { menuOpen = false; onOpenRecap() },
            onSearch = { menuOpen = false; onOpenSearch() },
            onBookInfo = { menuOpen = false; onOpenBookInfo() },
            onSettings = { menuOpen = false; onOpenTypography() },
            onDismiss = { menuOpen = false },
        )
    }
}