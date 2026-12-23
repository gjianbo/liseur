package com.chmouel.liseur.ui.markdown

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.filled.Subject
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.chmouel.liseur.R
import com.chmouel.liseur.data.markdown.MdHtml
import com.chmouel.liseur.data.settings.MdFooterField
import com.chmouel.liseur.data.settings.PageTurnStyle
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.chmouel.liseur.reader.annotations.HighlightPalette
import com.chmouel.liseur.reader.annotations.SelectionAction
import com.chmouel.liseur.reader.annotations.SelectionActionIcon
import com.chmouel.liseur.reader.annotations.SelectionActionLayout
import com.chmouel.liseur.reader.annotations.SelectionActionStyle
import com.chmouel.liseur.reader.annotations.SelectionActions
import com.chmouel.liseur.reader.SelectionLookupGesture
import com.chmouel.liseur.reader.annotations.SelectionPopup
import com.chmouel.liseur.reader.chrome.ChromeEdgeFade
import com.chmouel.liseur.reader.chrome.ImmersiveMode
import com.chmouel.liseur.ui.LocalEInk
/** Actions the selection bar can carry that this reader has no answer for. */
private val UNSUPPORTED = listOf(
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

/**
 * The same unhurried glide the EPUB reader lifts a page with, so a reader
 * who chose LIFT gets the motion they chose in both readers.
 */
/**
 * How long a jump waits for the chapter it names to finish loading.
 *
 * A spoken sentence can name the next chapter, which is still being laid out;
 * long enough for a long chapter, short enough that a jump into a page that
 * never arrives does not hold up the one after it.
 */
private const val JUMP_WAIT_MS = 1_500L

private const val LIFT_MS = 650

/** A slide is one movement of two pages, so it does not want the extra beat. */
private const val SLIDE_MS = 420

/** The least a turn waits for the page it uncovers to be drawn. */
private const val TURN_BASE_MS = 1200L

/**
 * A diagram is drawn one at a time, and a chapter of a technical book can
 * hold dozens of them: the wait grows with what the page still has to draw,
 * or the turn would uncover the raw `graph TD` sources the diagrams replace.
 */
private const val TURN_PER_DIAGRAM_MS = 150L

/** The most a turn waits, however many diagrams the page has to draw. */
private const val TURN_MAX_MS = 6000L

/** The EPUB chrome's slide duration; the Markdown chrome moves with the same beat. */
private const val MD_CHROME_ANIM_MS = 300

/**
 * Photographs [view] as it stands on screen, for a turn to carry away.
 *
 * `PixelCopy` rather than `View.draw`: a WebView keeps what it has on
 * screen in its own surface, which a canvas draw of the view does not
 * reach, and a blank snapshot would be a turn that turns nothing.
 */
private fun copyPage(window: Window, view: View, onCopied: (ImageBitmap?) -> Unit) {
    if (view.width <= 0 || view.height <= 0) { onCopied(null); return }
    val location = IntArray(2)
    view.getLocationInWindow(location)
    val bounds = Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    // A window that has gone away refuses the copy by throwing, and a turn
    // that never hears back would leave itself in hand forever: every one
    // after it would be dropped. No photograph, no motion.
    val requested = runCatching {
        PixelCopy.request(
            window,
            bounds,
            bitmap,
            { result -> onCopied(bitmap.takeIf { result == PixelCopy.SUCCESS }?.asImageBitmap()) },
            Handler(Looper.getMainLooper()),
        )
    }.isSuccess
    if (!requested) onCopied(null)
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MdReaderScreen(
    state: MdReaderUiState,
    selectionLayout: SelectionActionLayout,
    /** Long-press and release defines the word, as the EPUB reader does. */
    lookUpOnLongPress: Boolean = false,
    highlightPalette: HighlightPalette,
    onBack: () -> Unit,
    onSelectChapter: (String) -> Unit,
    onOpenContents: () -> Unit,
    onOpenTypography: () -> Unit,
    onOpenBookInfo: () -> Unit,
    /** Deletes the book and its marks from this device. */
    /** Reads the chapter aloud, and on through the book. */
    onReadAloud: () -> Unit,
    /**
     * The narration's player, drawn over the page: its cards whether the chrome
     * is up or not, its controls only with the chrome. A slot so this screen
     * stays out of the shared narration's types, the way the dictionary's
     * action already is.
     */
    readAloudPlayer: @Composable (Modifier, Boolean) -> Unit = { _, _ -> },
    /** Whether the narration is set up, so a selection can read aloud from the chosen words. */
    readAloudConfigured: Boolean = false,
    /** A drag, a scrubber move: the reader took the page, so the voice stops following it. */
    onReaderScroll: () -> Unit = {},
    /** The live page, for the narration's questions about what is on screen. */
    onPage: (MdWebView?) -> Unit = {},
    onDeleteBook: () -> Unit,
    /** A tapped picture, by its source in the page and its alternative text. */
    onOpenImage: (String, String) -> Unit,
    onOpenSearch: () -> Unit,
    /** How far through the chapter on screen, 0..1. */
    chapterProgress: Float,
    onAction: (MdSelectionAction) -> Unit,
    onPosition: (MdPagePosition) -> Unit,
    bookmarked: Boolean,
    /** How the reader asked a page to move, already settled by the screen it is on. */
    turnStyle: PageTurnStyle,
    /** Which of the footer's figures the reader kept; empty draws no footer. */
    footerFields: Set<MdFooterField>,
) {
    var auto by remember { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    // The bars are the reader's to hide: a tap on the text toggles them, so the page
    // gets the whole screen the way the EPUB reader does. They start hidden, as the
    // EPUB reader starts them: the page comes first.
    var chrome by remember { mutableStateOf(false) }
    ImmersiveMode(hideSystemBars = !chrome)
    // The footer's slider moves the page, and only the page can: it is built below.
    val seek = remember { mutableStateOf<((Float) -> Unit)?>(null) }
    val latestReaderScroll by rememberUpdatedState(onReaderScroll)
    BackHandler(auto > 0) { auto = 0 }

    // The turn: the chapter being left is photographed and carried off the
    // one replacing it. Nothing between the two chapters is a state of its
    // own — the reader asked for a fast turn, so what is drawn is one motion
    // and then the next chapter, and never a page held halfway.
    //
    // Every value the web view's callbacks read goes through a state
    // delegate: the view is remembered once, so a captured value would be
    // the chapter it was built on forever (see `onSwipe` below).
    val host = LocalContext.current
    val turnScope = rememberCoroutineScope()
    val latestScreen by rememberUpdatedState(state)
    val latestTurnStyle by rememberUpdatedState(turnStyle)
    val latestTurnTarget by rememberUpdatedState(onSelectChapter)
    var turnWeb by remember { mutableStateOf<MdWebView?>(null) }
    var turnShot by remember { mutableStateOf<ImageBitmap?>(null) }
    var turnForward by remember { mutableStateOf(true) }
    var turnMotion by remember { mutableStateOf(PageTurnStyle.NONE) }
    var turnWaiting by remember { mutableStateOf<String?>(null) }
    var turnBusy by remember { mutableStateOf(false) }
    // What the page being waited on still has to draw, as a wait: a chapter
    // of a technical book renders its diagrams one at a time, so the wait
    // for its first report grows with them (see [TURN_PER_DIAGRAM_MS]).
    var turnPatience by remember { mutableLongStateOf(TURN_BASE_MS) }
    val turnProgress = remember { Animatable(0f) }

    fun endTurn() {
        turnShot = null
        turnWaiting = null
        turnBusy = false
    }

    /** The chapter asked for has been drawn: let the page it replaces leave. */
    fun playTurn() {
        if (turnWaiting == null || turnProgress.isRunning) return
        val motion = turnMotion
        // Off the waiting list before the motion starts, so the page's next
        // report, or the watchdog below waking in the same frame, finds
        // nothing to play and cannot start the motion twice.
        turnWaiting = null
        turnScope.launch {
            turnProgress.snapTo(0f)
            turnProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = if (motion == PageTurnStyle.LIFT) LIFT_MS else SLIDE_MS,
                    easing = FastOutSlowInEasing,
                ),
            )
            endTurn()
        }
    }

    /**
     * Turns to the chapter beside this one, or replaces it outright when the
     * reader asked for no motion.
     *
     * A snapshot that cannot be taken jumps instead of borrowing another
     * style's motion, and one taken over a selection bar would photograph it,
     * so that jumps too — the same two rules the EPUB reader keeps (ADR 25).
     */
    fun beginTurn(forward: Boolean) {
        if (turnBusy) return
        val current = latestScreen
        val from = current.chapters.indexOfFirst { it.chapterId == current.currentChapterId }
        if (from < 0) return
        val target = current.chapters.getOrNull(from + if (forward) 1 else -1) ?: return
        val motion = latestTurnStyle
        val window = (host as? android.app.Activity)?.window
        val view = turnWeb?.view
        if (motion == PageTurnStyle.NONE || window == null || view == null || current.selectedText != null) {
            latestTurnTarget(target.chapterId)
            return
        }
        turnBusy = true
        copyPage(window, view) { copied ->
            if (copied == null) {
                turnBusy = false
                latestTurnTarget(target.chapterId)
                return@copyPage
            }
            turnShot = copied
            turnForward = forward
            turnMotion = motion
            turnWaiting = target.chapterId
            latestTurnTarget(target.chapterId)
        }
    }

    // A chapter whose page never reports still has to arrive: the turn waits
    // for the new page to be drawn so that the motion uncovers a page and not
    // a blank, but it will not wait on it forever — and "forever" is longer
    // for a page with diagrams to draw than for one without, because the
    // page reports only once its last diagram is in.
    LaunchedEffect(turnWaiting, turnPatience) {
        if (turnWaiting == null) return@LaunchedEffect
        delay(turnPatience)
        playTurn()
    }

    // The same for a photograph that never comes back. A turn holds the next
    // one off while it is in hand, so one that silently died would take every
    // turn after it with it; nothing in hand after two seconds means nothing
    // is coming.
    LaunchedEffect(turnBusy, turnShot, turnWaiting) {
        if (!turnBusy || turnShot != null || turnWaiting != null) return@LaunchedEffect
        delay(2000)
        if (turnBusy && turnShot == null && turnWaiting == null) turnBusy = false
    }

    Box(Modifier.fillMaxSize().background(state.theme.background)) {
        // The page runs edge to edge, so the top has to keep its safe area
        // itself: the display cutout is a physical hole the system never
        // takes away, and the reading margin is a band the page keeps while
        // it scrolls — a document margin scrolls away with the first line.
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.displayCutout)
                .padding(top = state.typography.padTopDp.dp),
        ) {
            val context = LocalContext.current
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            val latestState by rememberUpdatedState(state)
            val currentAction by rememberUpdatedState(onAction)
            val currentLink by rememberUpdatedState(onSelectChapter)
            val positionChanged by rememberUpdatedState(onPosition)
            val latestPage by rememberUpdatedState(onPage)
            val touchSlop = remember { android.view.ViewConfiguration.get(context).scaledTouchSlop }
            // Mirrors the EPUB reader: a selection short enough to be a word or an
            // idiom defines itself when the finger lifts, and a longer one keeps
            // the action bar. The gesture is one-shot, re-armed on the next touch.
            val lookupGesture = remember { SelectionLookupGesture() }
            var releaseTick by remember { mutableIntStateOf(0) }
            val selectionLocale = LocalConfiguration.current.locales[0]
            val touchStart = remember { floatArrayOf(0f, 0f) }
            var renderer by remember { mutableIntStateOf(0) }
            key(renderer) {
                val web = remember(context) {
                    MdWebView(
                        context,
                        onSelection = { text, anchor, ref, x, y ->
                            if (text.isBlank()) currentAction(MdSelectionAction.Dismiss)
                            else currentAction(MdSelectionAction.Selected(text, anchor, x, y, ref))
                        },
                        onLink = { currentLink(it) },
                        onPosition = { position ->
                            positionChanged(position)
                            // The first report from a freshly loaded page is
                            // what a turn waits for: the motion has to uncover
                            // a chapter, not a blank. Every later report (a
                            // scroll settling) finds nothing waiting on it.
                            if (position.chapterId == turnWaiting) playTurn()
                        },
                        // While the page scrolls by itself, a tap means "stop", not
                        // "show me the bars": the reader reached for the page.
                        onTap = { if (auto > 0) auto = 0 else chrome = !chrome },
                        onImage = { src, alt -> onOpenImage(src, alt) },
                        // A chapter is the unit this reader turns: a sideways
                        // drag goes to the one beside it, the way the two
                        // arrows in the footer do, and lands where they land.
                        onSwipe = { forward -> beginTurn(forward) },
                        onRenderGone = { renderer++ },
                    ).also { built ->
                        turnWeb = built
                        seek.value = { fraction -> built.scrollToFraction(fraction.toDouble()) }
                        latestPage(built)
                    }
                }
                val onTouch = rememberUpdatedState { if (auto > 0) auto = 0 }
                // A turn holds the page it is turning: while the frozen
                // photograph of the chapter being left covers the one
                // arriving, the page beneath it takes no input — a tap would
                // toggle bars nobody can see yet, and a drag would move a
                // page that is on its way out.
                val turnHoldsPage = rememberUpdatedState(turnBusy)
                // Only a slide moves the chapter coming in, and only while it
                // does: the lifted one uncovers it where it already is. The
                // layer is added for the turn rather than carried by the page,
                // so a WebView that is not turning is drawn the plain way.
                val sliding = turnShot != null && turnMotion == PageTurnStyle.SLIDE
                Box(Modifier.fillMaxSize().clipToBounds()) {
                    AndroidView(
                        factory = {
                            web.view.apply {
                                setOnTouchListener { _, event ->
                                    when (event.actionMasked) {
                                        android.view.MotionEvent.ACTION_DOWN -> {
                                            onTouch.value()
                                            lookupGesture.clear()
                                            touchStart[0] = event.x
                                            touchStart[1] = event.y
                                        }
                                        android.view.MotionEvent.ACTION_UP,
                                        android.view.MotionEvent.ACTION_CANCEL -> releaseTick++
                                        android.view.MotionEvent.ACTION_MOVE -> {
                                            val dx = kotlin.math.abs(event.x - touchStart[0])
                                            val dy = kotlin.math.abs(event.y - touchStart[1])
                                            if (dx > touchSlop || dy > touchSlop) latestReaderScroll()
                                        }
                                    }
                                    turnHoldsPage.value
                                }
                            }
                        },
                        modifier = if (sliding) {
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val side = if (turnForward) 1f else -1f
                                    translationX = side * (1f - turnProgress.value) * size.width
                                }
                        } else {
                            Modifier.fillMaxSize()
                        },
                        onRelease = { it.destroy() },
                    )
                    // The chapter being left, on its way out over the one
                    // replacing it. Drawn last so it covers the page, and
                    // clipped so its own shadow falls on that page alone.
                    turnShot?.let { shot ->
                        Image(
                            bitmap = shot,
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier
                                .fillMaxSize()
                                .clipToBounds()
                                .graphicsLayer {
                                    val side = if (turnForward) -1f else 1f
                                    translationX = side * turnProgress.value * size.width
                                    if (turnMotion == PageTurnStyle.LIFT) shadowElevation = 24.dp.toPx()
                                },
                        )
                    }
                }
                DisposableEffect(web, lifecycle) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_PAUSE) web.checkpoint()
                    }
                    lifecycle.addObserver(observer)
                    onDispose {
                        lifecycle.removeObserver(observer)
                    }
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
                    // How long a turn may wait for this page's first report
                    // grows with the diagrams it has to draw: the page
                    // reports once its last diagram is in, and a turn that
                    // stops waiting early uncovers their raw sources.
                    turnPatience = (TURN_BASE_MS + MdHtml.mermaidCount(html) * TURN_PER_DIAGRAM_MS)
                        .coerceAtMost(TURN_MAX_MS)
                    val current = latestState
                    initialJump = current.jumpAnchor to current.jumpToText
                    web.load(current.currentChapterId, html, current.assetDir, current.theme, current.typography,
                        current.marks, current.anchoredMarks, current.jumpToText, current.jumpAnchor, auto,
                        current.jumpRef, current.jumpOccurrence, current.imageDim, current.spokenRef,
                        current.jumpExact, current.resumeChapterFraction)
                    loaded = current.pageKey
                    web.setAutoScroll(auto)
                }
                LaunchedEffect(state.theme) { web.applyTheme(state.theme) }
                LaunchedEffect(state.typography) { web.applyTypography(state.typography) }
                LaunchedEffect(state.imageDim) { web.applyImageDim(state.imageDim) }
                LaunchedEffect(state.marks) { web.applyMarks(state.marks) }
                // The sentence being read is tinted where it sits: scrolling
                // alone leaves the listener hunting for the line the voice is
                // on, which is the whole point of following it. Only the move
                // from sentence to sentence is handled here — a page that is
                // rebuilt is given the sentence with the rest of the page, and
                // paints it once it is laid out.
                LaunchedEffect(state.spokenRef) { web.speak(state.spokenRef) }
                LaunchedEffect(state.anchoredMarks) { web.applyRanges(state.anchoredMarks) }
                LaunchedEffect(state.jumpAnchor, state.jumpToText, state.jumpOccurrence) {
                    val target = state.jumpAnchor to state.jumpToText
                    if (target != initialJump) {
                        // A jump asked for while the chapter is still arriving
                        // has nothing to land on yet, and the voice reads on
                        // meanwhile: a search hit or a spoken sentence that
                        // crosses into the next chapter would scroll nowhere.
                        // Wait for the page, but not forever.
                        if (loaded != state.pageKey) {
                            withTimeoutOrNull(JUMP_WAIT_MS) {
                                snapshotFlow { loaded }.first { it == state.pageKey }
                            }
                        }
                        if (loaded == state.pageKey) {
                            if (target.first != null) {
                                // An exact jump on a freshly loaded page is made
                                // by the page itself once it is laid out; asking
                                // again from here could run before it renders.
                                if (!(state.jumpExact && target == initialJump)) {
                                    web.jump(target.first!!, target.second, state.jumpRef, state.jumpExact)
                                }
                            } else {
                                target.second?.let { web.findText(it, state.jumpOccurrence) }
                            }
                        }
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
                    LaunchedEffect(releaseTick, state.selectedText) {
                        if (releaseTick == 0 || !lookUpOnLongPress) return@LaunchedEffect
                        val text = state.selectedText ?: return@LaunchedEffect
                        // select() refuses a second time until the next touch, and
                        // refuses a passage longer than a lookup should take.
                        if (!lookupGesture.select(text, selectionLocale)) return@LaunchedEffect
                        run(MdSelectionAction.Dictionary)
                    }
                    val explain = stringResource(R.string.md_explain_action)
                    val layout = remember(selectionLayout, explain) {
                        val copy = if (selectionLayout.hidden.any { it.action == SelectionAction.COPY }) {
                            selectionLayout.withStyle(SelectionAction.COPY.id, SelectionActionStyle.ICON)
                        } else {
                            selectionLayout
                        }
                        // The Markdown reader explains the passage where the EPUB
                        // reader asks its companion about a character: same action,
                        // different icon. A reader may have put actions in the layout
                        // that this reader does not do; hide them instead of leaving
                        // a button that does nothing when tapped.
                        UNSUPPORTED.fold(copy) { layout, action ->
                            layout.withStyle(action.id, SelectionActionStyle.HIDDEN)
                        }.withLabel(SelectionAction.COMPANION.id, explain)
                            .withIcon(SelectionAction.COMPANION.id, SelectionActionIcon.PERSON_AI)
                            .withStyle(SelectionAction.COMPANION.id, SelectionActionStyle.ICON)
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
                            onReadAloud = if (readAloudConfigured) {
                                { run(MdSelectionAction.ReadAloud) }
                            } else null,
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

        val eInk = LocalEInk.current
        val chromeEnter = if (eInk) {
            EnterTransition.None
        } else {
            slideInVertically(tween(MD_CHROME_ANIM_MS)) { -it } +
                fadeIn(tween(MD_CHROME_ANIM_MS))
        }
        val chromeExit = if (eInk) {
            ExitTransition.None
        } else {
            slideOutVertically(tween(MD_CHROME_ANIM_MS)) { -it } +
                fadeOut(tween(MD_CHROME_ANIM_MS))
        }
        AnimatedVisibility(
            visible = chrome,
            enter = chromeEnter,
            exit = chromeExit,
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Column {
                TopAppBar(
                    title = {
                        Text(
                            text = state.title,
                            // The EPUB reader names the book in titleMedium. The
                            // default title is a size larger and squeezes the
                            // actions, which is most of why the two bars did not
                            // look like the same app.
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                        }
                    },
                    actions = {
                        IconButton(onClick = onOpenSearch) {
                            Icon(Icons.Outlined.Search, stringResource(R.string.reader_search))
                        }
                        // "Aa" is what a reader looks for and what the EPUB reader
                        // draws here: two letters, the size they set. TalkBack would
                        // announce "Aa", which describes nothing, so the button says
                        // what it opens instead.
                        val typographyLabel = stringResource(R.string.reader_typography)
                        IconButton(
                            onClick = onOpenTypography,
                            modifier = Modifier.semantics { contentDescription = typographyLabel },
                        ) {
                            Text(
                                text = "Aa",
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                        IconButton(onClick = onOpenContents) {
                            Icon(
                                Icons.AutoMirrored.Outlined.List,
                                stringResource(R.string.reader_contents),
                            )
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
                            Icon(Icons.Outlined.MoreVert, stringResource(R.string.more_options))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = state.theme.background,
                        titleContentColor = state.theme.chromeForeground,
                        navigationIconContentColor = state.theme.chromeForeground,
                        actionIconContentColor = state.theme.chromeForeground,
                    ),
                )
                ChromeEdgeFade(theme = state.theme, solidAtTop = true)
            }
        }
        AnimatedVisibility(
            visible = chrome,
            enter = chromeEnter,
            exit = chromeExit,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column {
                // Above the footer, so a reader who paused finds play
                // where they left it, as the EPUB reader does.
                readAloudPlayer(Modifier.fillMaxWidth().padding(horizontal = 12.dp), true)
                MdReaderScrubber(
                    state = state,
                    chapterProgress = chapterProgress,
                    footerFields = footerFields,
                    onSeekFraction = { fraction -> latestReaderScroll(); seek.value?.invoke(fraction) },
                    onSelectChapter = onSelectChapter,
                    onChapterTurn = { forward -> beginTurn(forward) },
                    onGoTo = { onOpenContents() },
                )
            }
        }
        // With the chrome down the player's cards (a problem, a wait) still
        // show, as the EPUB reader's do; only its controls wait for the chrome.
        if (!chrome) {
            readAloudPlayer(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp),
                false,
            )
        }
    }
    if (menuOpen) {
        MdMoreSheet(
            autoScrolling = auto > 0,
            onAutoScroll = { on -> auto = if (on) 42 else 0 },
            onSlower = { auto = (auto - 15).coerceAtLeast(15) },
            onFaster = { auto = (auto + 15).coerceAtMost(180) },
            onSearch = { menuOpen = false; onOpenSearch() },
            onBookInfo = { menuOpen = false; onOpenBookInfo() },
            onReadAloud = { menuOpen = false; onReadAloud() },
            onDelete = { menuOpen = false; onDeleteBook() },
            onSettings = { menuOpen = false; onOpenTypography() },
            onDismiss = { menuOpen = false },
        )
    }
}
