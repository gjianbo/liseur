package com.chmouel.liseur.ui.markdown

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.firstOrNull
import com.chmouel.liseur.R
import com.chmouel.liseur.companion.MdExplainer
import com.chmouel.liseur.companion.MdContextChapter
import com.chmouel.liseur.companion.MdContextIndex
import com.chmouel.liseur.tts.SpeechTranslation
import com.chmouel.liseur.tts.ReadAloudVoiceSheet
import com.chmouel.liseur.tts.SpeechReadAloud
import com.chmouel.liseur.container
import android.graphics.BitmapFactory
import com.chmouel.liseur.data.markdown.MdImporter
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.reader.chrome.ImageViewer
import com.chmouel.liseur.reader.chrome.ViewedImage
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdLanguage
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdPositionGuard
import com.chmouel.liseur.data.markdown.MdProgress
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdReadingState
import com.chmouel.liseur.data.markdown.MdAnchorRef
import com.chmouel.liseur.data.markdown.exportMdNotebookMarkdown
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.anchorRef
import com.chmouel.liseur.data.library.ReadingSessionRecorder
import com.chmouel.liseur.data.liseursync.MdAnnotationNotices
import com.chmouel.liseur.data.remote.ServerKind
import com.chmouel.liseur.data.settings.DefinitionTarget
import com.chmouel.liseur.data.settings.EInkMode
import com.chmouel.liseur.data.settings.MdFooterField
import com.chmouel.liseur.data.settings.PageTurnStyle
import com.chmouel.liseur.data.settings.ReaderPrefs
import com.chmouel.liseur.data.settings.ReaderTheme
import com.chmouel.liseur.data.settings.pageTurnStyleOnScreen
import com.chmouel.liseur.ui.isEInkDevice
import com.chmouel.liseur.ui.rememberMotionRemoved
import com.chmouel.liseur.domain.MdAnchors
import com.chmouel.liseur.vocabulary.VocabularyLookup
import com.chmouel.liseur.vocabulary.VocabularyLookupAction
import com.chmouel.liseur.vocabulary.VocabularyOccurrence
import com.chmouel.liseur.vocabulary.vocabularyLanguage
import com.chmouel.liseur.vocabulary.vocabularyLocationKey
import com.chmouel.liseur.vocabulary.vocabularySentence
import com.chmouel.liseur.domain.DictionaryUrl
import com.chmouel.liseur.reader.annotations.HighlightPalette
import com.chmouel.liseur.reader.annotations.HighlightTint
import com.chmouel.liseur.reader.annotations.NoteEditor
import com.chmouel.liseur.reader.annotations.NoteSheet
import com.chmouel.liseur.reader.annotations.NoteSheetActions
import com.chmouel.liseur.reader.annotations.NoteSheetData
import com.chmouel.liseur.reader.annotations.SelectionActionLayout
import com.chmouel.liseur.reader.annotations.lookUpExternally
import com.chmouel.liseur.reader.annotations.openDictionaryEntry
import com.chmouel.liseur.reader.OpenBookHandle
import com.chmouel.liseur.reader.progress.ExactLocatorAnchor
import com.chmouel.liseur.reader.readAloudAway
import com.chmouel.liseur.reader.annotations.shareText
import com.chmouel.liseur.reader.chrome.UltraDimOverlay
import com.chmouel.liseur.reader.imageDimFactor
import com.chmouel.liseur.reader.chrome.resolveScreenBrightness
import com.chmouel.liseur.reader.dictionary.DefinitionQuery
import com.chmouel.liseur.reader.dictionary.DefinitionSheet
import com.chmouel.liseur.reader.dictionary.altLanguageFor
import com.chmouel.liseur.reader.dictionary.definitionLookupLanguages
import com.chmouel.liseur.reader.dictionary.resolveSelectedDefinitionLanguage
import com.chmouel.liseur.translate.BookFacts
import com.chmouel.liseur.ui.ProvideEInk
import com.chmouel.liseur.ui.reading.rememberCurrentMinutesOfDay
import com.chmouel.liseur.ui.theme.LiseurTheme
import com.chmouel.liseur.ui.theme.SystemBarIcons
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.toUrl
import java.io.File
import kotlin.math.roundToInt

/** Which step gave up when a book could not be narrated. */
private const val READ_ALOUD = "md-read-aloud"

/** How long the page has to answer whether the spoken sentence is on it. */
private const val SPOKEN_PROBE_MS = 400L

/** The chapter id a narration locator names: its href's file name without the extension. */
private fun narrationChapterId(locator: Locator): String? =
    locator.href.toString().substringAfterLast('/').removeSuffix(".xhtml").takeIf { it.isNotEmpty() }

/**
 * Reader for Markdown books. Separate from [com.chmouel.liseur.reader.ReaderActivity]
 * so the EPUB/Readium path stays untouched (see AGENTS.md: Markdown stays isolated).
 */
class MdReaderActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_BOOK_ID = "md_book_id"

        fun intent(context: Context, bookId: String): Intent =
            Intent(context, MdReaderActivity::class.java).putExtra(EXTRA_BOOK_ID, bookId)
    }

    private var session: ReadingSessionRecorder? = null
    private var reading: MdReadingState? = null

    override fun onResume() {
        super.onResume()
        session?.onResumed()
    }

    override fun onPause() {
        session?.onPaused()
        super.onPause()
    }

    override fun onDestroy() {
        reading?.close()
        // A problem this page was showing goes with it, as the EPUB reader's
        // does. Reading aloud itself is not this page's: it carries on in its
        // service, which is the point of listening while walking away.
        container.readAloud.readerClosed(intent.getStringExtra(EXTRA_BOOK_ID).orEmpty())
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val bookId = intent.getStringExtra(EXTRA_BOOK_ID).orEmpty()
        val db = container.mdDatabase
        session = container.readingSessions.recorder(MdShelfBridge.urlFor(bookId)).also {
            reading = MdReadingState(bookId, db, container.database, it, container.applicationScope)
        }
        setContent {
            val appSettings by container.appSettings.settings.collectAsState(initial = null)
            val readerPrefs by container.readerPreferences.prefs.collectAsState(initial = null)
            val userFonts by container.userFonts.fonts.collectAsState(initial = emptyList())
            val settings = appSettings
            val systemDark = isSystemInDarkTheme()
            val appIsDark = settings?.themeMode?.isDark(systemDark) ?: systemDark
            // The page turn is settled the same way the EPUB reader settles
            // it: the reader's choice, unless the screen is electronic paper
            // or the system has animations off, where the answer is no motion
            // at all. What the device is made of is read here, beside the
            // setting that describes it, rather than inside the reader.
            val eInk = remember(settings?.eInkMode) {
                (settings?.eInkMode ?: EInkMode.Default).resolve(isEInkDevice(packageManager))
            }
            val nowMinutes = rememberCurrentMinutesOfDay(readerPrefs?.autoNightMode == true)
            // Same theme resolution as the EPUB reader (ReaderActivity): all
            // presets, custom themes and auto-night apply to Markdown too.
            val theme = readerPrefs?.resolveTheme(
                appIsDark = appIsDark,
                nowMinutes = nowMinutes,
                eInk = eInk,
            ) ?: if (appIsDark) ReaderTheme.DARK else ReaderTheme.LIGHT
            // Same rule as the EPUB reader (ReaderActivity): the status bar
            // icons follow the page's paper, not the app's theme.
            SystemBarIcons(dark = theme.isDarkPage)
            // Size, spacing and margins come from the same preferences the EPUB
            // reader writes; MdTypography converts Readium's units (a font size
            // is a multiplier, not pixels) into the ones a stylesheet wants.
            val typography = MdTypography.of(readerPrefs ?: ReaderPrefs(), userFonts)
            // Same rule as the EPUB reader: a page the reader dimmed must not
            // come back bright just because it is a Markdown book. The slot
            // follows the page's theme, as the EPUB reader's does.
            val activeBrightness = readerPrefs?.effectiveBrightness(theme, eInk)
            val resolvedBrightness = resolveScreenBrightness(activeBrightness, eInk)
            val imageDim = readerPrefs?.let { imageDimFactor(theme, it.dimImagesInDark, eInk) } ?: 1f
            LaunchedEffect(resolvedBrightness.windowBrightness) {
                window.attributes = window.attributes.apply {
                    screenBrightness = resolvedBrightness.windowBrightness
                }
            }
            // readingPage makes every Compose surface under here (the TOC
            // drawer, selection bar and the companion sheet) use the paper's
            // colours — same rule as ReaderActivity, so the sheet matches the
            // page instead of floating in the app's own theme.
            val turnStyle = pageTurnStyleOnScreen(
                chosen = readerPrefs?.pageTurnStyle ?: PageTurnStyle.Default,
                eInk = eInk,
                motionRemoved = rememberMotionRemoved(),
            )
            ProvideEInk(settings?.eInkMode ?: EInkMode.Default) {
                LiseurTheme(
                    darkTheme = appIsDark,
                    dynamicColor = settings?.dynamicColor ?: true,
                    readingPage = theme,
                    customAccent = readerPrefs?.customAccent,
                ) {
                    Box {
                        MdReaderContent(
                            bookId = bookId,
                            db = db,
                            theme = theme,
                            typography = typography,
                            prefs = readerPrefs,
                            turnStyle = turnStyle,
                            footerFields = readerPrefs?.mdFooterFields ?: MdFooterField.Default,
                            imageDim = imageDim,
                        )
                        UltraDimOverlay(dimAlpha = resolvedBrightness.dimAlpha)
                    }
                }
            }
        }
    }

    /**
     * The picture a page asked for, as the viewer wants it.
     *
     * The page serves its images from the book's own assets under their hashed
     * name; nothing comes from outside the book, so the containment the loader
     * uses is the one used here.
     */
    private fun openImage(src: String, alt: String, assets: File): ViewedImage? {
        val name = src.substringAfterLast('/').substringBefore('?')
        if (name.isBlank()) return null
        val file = MdImporter.contained(assets, name) ?: return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return ViewedImage(
            bytes = bytes,
            alt = alt.takeIf { it.isNotBlank() },
            caption = null,
            width = bounds.outWidth.coerceAtLeast(1),
            height = bounds.outHeight.coerceAtLeast(1),
        )
    }


    @Composable
    private fun MdReaderContent(
        bookId: String,
        db: MdDatabase,
        theme: ReaderTheme,
        typography: MdTypography,
        prefs: ReaderPrefs?,
        turnStyle: PageTurnStyle,
        footerFields: Set<MdFooterField>,
        imageDim: Float,
    ) {
        val scope = rememberCoroutineScope()
        val annotations = container.mdAnnotations
        // Visibility follows the connected liseur-sync account: marks owned by
        // another account stay on disk but are not shown here; with no
        // liseur-sync connection every mark on the device is visible.
        val server by container.database.remoteServerDao().observe().collectAsState(initial = null)
        val syncAccount = MdAnnotationNotices.accountKeyFor(
            server?.kind == ServerKind.LISEUR_SYNC,
            server?.accountKey,
        )
        var book by remember { mutableStateOf<MdBook?>(null) }
        val chapters by db.chapters().observe(bookId).collectAsState(initial = emptyList())
        val allNotesFlow = remember(bookId, syncAccount) { annotations.notes(bookId, syncAccount) }
        val allNotes by allNotesFlow.collectAsState(initial = emptyList())
        var currentId by remember { mutableStateOf<String?>(null) }
        var loaded by remember { mutableStateOf(false) }
        var latestPosition by remember { mutableStateOf<MdPagePosition?>(null) }
        var bookProgress by remember { mutableStateOf(0.0) }
        var jumpAnchor by remember { mutableStateOf<String?>(null) }
        var resumeChapterFraction by remember { mutableStateOf<Double?>(null) }
        val positionGuard = remember(bookId) { MdPositionGuard() }
        var pendingRestore by remember { mutableStateOf<MdProgress?>(null) }
        // The words that anchor sits on, when the mark knows them.
        var jumpRef by remember { mutableStateOf(MdAnchorRef()) }
        // Synced-in marks land only on their own anchor or quoted block.
        var jumpExact by remember { mutableStateOf(false) }
        var showSearch by remember { mutableStateOf<String?>(null) }
        var selected by remember { mutableStateOf<String?>(null) }
        var selectedAnchor by remember { mutableStateOf("") }
        // The block and the words around the selection, so a mark made here can
        // still be found after the chapter is rendered again.
        var selectedRef by remember { mutableStateOf(MdAnchorRef()) }
        var selectionX by remember { mutableStateOf(0f) }
        var selectionY by remember { mutableStateOf(0f) }
        // Note editor state: the passage being annotated + its existing note.
        data class NoteTarget(
            val chapter: MdChapter,
            val text: String,
            val anchor: String,
            val existing: MdNote?,
            /** The words the passage sits on; carried through so saving keeps them. */
            val ref: MdAnchorRef = MdAnchorRef(),
        )
        var noteFor by remember { mutableStateOf<NoteTarget?>(null) }
        var showTranslation by remember { mutableStateOf<String?>(null) }
        var showExplanation by remember { mutableStateOf(false) }
        var showBookInfo by remember { mutableStateOf(false) }
        // A picture the reader tapped, opened the way the EPUB reader opens one.
        var viewedImage by remember { mutableStateOf<ViewedImage?>(null) }
        // The passage the explanation is about, so an answer can be kept as a note
        // on it once the selection itself is gone.
        var explainAnchor by remember { mutableStateOf("") }
        // The words the explained passage sits on, so keeping the answer as a
        // note does not make a mark that cannot be found after a re-render.
        var explainRef by remember { mutableStateOf(MdAnchorRef()) }
        // The chapter the question was asked in: a note saved from the answer
        // belongs there even if read-aloud has turned the page since.
        var explainChapter by remember { mutableStateOf<MdChapter?>(null) }
        var readNoteId by remember { mutableStateOf<String?>(null) }
        var showSettings by remember { mutableStateOf(false) }
        var showContents by remember { mutableStateOf(false) }
        // The one action here that cannot be undone, so it asks first.
        var deleteConfirm by remember { mutableStateOf(false) }
        // A passage the page should scroll to, from the notebook. Cleared as
        // soon as the reader has acted on it, so the same mark can be opened
        // twice.
        var jumpToText by remember { mutableStateOf<String?>(null) }
        // Each spoken sentence gets a fresh anchor, so a line repeated later in
        // the chapter still moves the page: the screen keys its jump on this.
        var speechTicks by remember { mutableIntStateOf(0) }
        var spokenRef by remember { mutableStateOf<MdAnchorRef?>(null) }
        // Whether the reader took the page away from the voice: the page stays
        // where they put it until the sentence being read is on screen again.
        var followDetached by remember { mutableStateOf(false) }
        // Whether the voice's sentence is on the page in front while it is
        // paused; null until the page has been asked.
        var pausedShowing by remember { mutableStateOf<Boolean?>(null) }
        // The live page, for the narration's questions about what is on screen.
        var pageWeb by remember { mutableStateOf<MdWebView?>(null) }
        // Which time the passage appears, so a search result opens the one that
        // was tapped rather than the first.
        var jumpOccurrence by remember { mutableIntStateOf(0) }
        val bookmarksFlow = remember(bookId, syncAccount) { annotations.bookmarks(bookId, syncAccount) }
        val bookmarks by bookmarksFlow.collectAsState(initial = emptyList())
        // The notebook's unsynced / needs-reconfirm badges read the sync rows
        // of the signed-in liseur-sync account only; any other connection has
        // no annotation sync and therefore shows no badge.
        // This device's key lets a row restored from backup or a 409 delete
        // conflict be recognised as locally originated (its md1- wire id is
        // derived from this key), so it keeps local fallback behaviour.
        val syncDeviceKey by produceState<String?>(initialValue = null, syncAccount) {
            value = if (syncAccount == null) {
                null
            } else {
                runCatching { container.deviceIdentity.current().id }.getOrNull()
            }
        }
        val syncRows by remember(syncAccount, bookId) {
            if (syncAccount == null) flowOf(emptyList()) else db.annotationSync().observeForBook(syncAccount, bookId)
        }.collectAsState(initial = emptyList())
        var noticeClock by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(showContents) { if (showContents) noticeClock = System.currentTimeMillis() }
        val markNotices = remember(syncRows, chapters, allNotes, bookmarks, syncAccount, noticeClock, syncDeviceKey) {
            MdAnnotationNotices.forBook(
                syncRows, syncAccount, chapters, allNotes, bookmarks, noticeClock, syncDeviceKey,
            )
        }
        // The word the dictionary sheet is open on, with the language the
        // chapter is written in, as far as its script tells.
        var defineWord by remember { mutableStateOf<DefinitionQuery?>(null) }
        val appSettings by container.appSettings.settings.collectAsState(initial = null)
        val highlightPalette = appSettings?.highlightPalette ?: HighlightPalette()
        // Explains a selected passage with the chapter it sits in as context.
        val explainer = remember(bookId) {
            MdExplainer(
                scope = scope,
                server = container.companionServer,
                bookId = bookId,
                store = container.mdExplainAnswers,
            )
        }
        // The book as one set of passages, so a question about a term can be
        // answered from the chapter that defined it. Built off the main thread:
        // a technical book is megabytes of source.
        // What the index actually reads: the number, the title and the source.
        // Keyed on that rather than on the chapter rows, so a chapter whose HTML
        // was rendered again for the same source does not rebuild the index.
        val contextSource = remember(chapters) {
            chapters.map { Triple(it.orderSort, it.title, it.markdown) }
        }
        val contextIndex by produceState<MdContextIndex?>(initialValue = null, contextSource) {
            value = if (contextSource.isEmpty()) {
                null
            } else {
                withContext(Dispatchers.Default) {
                    MdContextIndex.of(
                        // The number the reader sees in the footer: chapters count from 1.
                        contextSource.map { (order, title, markdown) ->
                            MdContextChapter(order + 1, title, markdown)
                        },
                    )
                }
            }
        }

        LaunchedEffect(bookId) {
            val loadedBook = db.books().get(bookId)?.let { container.mdImporter.refreshLegacy(it) }
            book = loadedBook
            if (loadedBook != null) {
                container.mdShelfBridge.markOpened(loadedBook)
                val progress = db.progress().observe(bookId).firstOrNull()?.takeIf {
                    db.chapters().get(it.chapterId)?.bookId == bookId
                }
                positionGuard.opened(progress)
                currentId = progress?.chapterId
                jumpAnchor = progress?.anchor
                jumpRef = progress?.anchorRef() ?: MdAnchorRef()
                resumeChapterFraction = progress?.chapterFraction
                session?.onReaderReady()
            }
            loaded = true
        }
        LaunchedEffect(bookId, loaded) {
            if (!loaded) return@LaunchedEffect
            db.progress().observe(bookId).collect { stored ->
                if (stored == null) return@collect
                if (stored.chapterId.let { id -> db.chapters().get(id)?.bookId } != bookId) return@collect
                val shown = latestPosition
                val alreadyHere = currentId == stored.chapterId && shown != null && when {
                    stored.anchor != null -> shown.anchor == stored.anchor
                    stored.chapterFraction != null -> shown.fraction == stored.chapterFraction
                    else -> false
                }
                if (positionGuard.onStored(stored, alreadyHere)) pendingRestore = stored
            }
        }
        LaunchedEffect(pendingRestore, chapters, loaded) {
            val target = pendingRestore ?: return@LaunchedEffect
            if (chapters.none { it.chapterId == target.chapterId }) return@LaunchedEffect
            pendingRestore = null
            val sameChapter = currentId == target.chapterId
            currentId = target.chapterId
            jumpAnchor = target.anchor
            jumpRef = target.anchorRef()
            resumeChapterFraction = target.chapterFraction
            jumpToText = null
            // Bumping the tick makes the screen jump even when the anchor value did not change.
            jumpOccurrence += 1
            jumpExact = false
            selected = null
            if (sameChapter && target.anchor == null) {
                target.chapterFraction?.let { pageWeb?.scrollToFraction(it) }
            }
        }
        if (!loaded) return
        if (book == null) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { finish() },
                text = { androidx.compose.material3.Text(stringResource(R.string.reader_open_failed)) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { finish() }) {
                        androidx.compose.material3.Text(stringResource(R.string.close))
                    }
                },
            )
            return
        }

        val current = chapters.firstOrNull { it.chapterId == currentId } ?: chapters.firstOrNull()
        val readAloudUi by container.readAloud.session.collectAsState()
        val narrationHere = readAloudUi?.takeIf { it.bookId == bookId }
        val listeningPlaying = narrationHere?.playing == true
        val utterance = narrationHere?.utterance
        val spokenChapterId = utterance?.let(::narrationChapterId)
        /**
         * Says that the narration could not take this book, and why in the log:
         * the reader is told it did not work, and only the log can tell which
         * step gave up.
         */
        fun sayReadAloudUnavailable(why: String) {
            Log.w(READ_ALOUD, "nothing to narrate: $why")
            Toast.makeText(
                this@MdReaderActivity,
                R.string.md_read_aloud_unavailable,
                Toast.LENGTH_SHORT,
            ).show()
        }

        /** Opens the book's narration package, or null after saying why it could not be opened. */
        suspend fun openNarrationPublication(): Publication? {
            val currentBook = book ?: run { sayReadAloudUnavailable("no book open"); return null }
            val packageFile = container.mdPublication.packageOf(currentBook, chapters)
                ?: run { sayReadAloudUnavailable("packaging ${chapters.size} chapters"); return null }
            val asset = container.assetRetriever
                .retrieve(packageFile.toUrl(isDirectory = false))
                .getOrNull() ?: run { sayReadAloudUnavailable("no asset for ${packageFile.name}"); return null }
            return container.publicationOpener
                .open(asset, allowUserInteraction = false)
                .getOrNull() ?: run { sayReadAloudUnavailable("Readium refused ${packageFile.name}"); return null }
        }

        /**
         * Hands the book to the shared narration: packaged as a publication,
         * opened and held, then started at [place] — or at the head of the
         * chapter on screen when the caller has no place in mind.
         */
        suspend fun narrateFrom(place: Locator?, translation: SpeechTranslation?) {
            val publication = openNarrationPublication() ?: return
            val from = place ?: run {
                val here = currentId
                val link = publication.readingOrder
                    .firstOrNull { it.href.toString().endsWith("/$here.xhtml") }
                    ?: publication.readingOrder.firstOrNull()
                link?.let { publication.locatorFromLink(it) }
            } ?: return sayReadAloudUnavailable("no place for chapter $currentId")
            // The handle may outlive this call: the narration takes its own
            // hold, and a start that cannot proceed reports through
            // `readAloud.problem` rather than being guessed at here.
            container.readAloud.start(OpenBookHandle(bookId, publication, onClosed = {}), from, intent, translation)
        }

        /**
         * Reads aloud from the words [ref] names in [chapterId]: the locator's
         * cssSelector starts the narration's content iterator at that block,
         * and its sentence is found again by the quote.
         */
        suspend fun narrateFromRef(chapterId: String, ref: MdAnchorRef) {
            val publication = openNarrationPublication() ?: return
            val link = publication.readingOrder.firstOrNull { it.href.toString().endsWith("/$chapterId.xhtml") }
                ?: return sayReadAloudUnavailable("no place for chapter $chapterId")
            val base = publication.locatorFromLink(link)
                ?: return sayReadAloudUnavailable("no place for chapter $chapterId")
            val locations = ref.selector?.let { selector ->
                base.locations.copy(
                    otherLocations = base.locations.otherLocations + (ExactLocatorAnchor.CSS_SELECTOR to selector),
                )
            } ?: base.locations
            val from = base.copy(
                locations = locations,
                text = Locator.Text(highlight = ref.highlight, before = ref.before, after = ref.after),
            )
            container.readAloud.start(OpenBookHandle(bookId, publication, onClosed = {}), from, intent, null)
        }

        /** Reads aloud from the page in front: its top visible block's words stand in for a selection. */
        suspend fun narrateFromVisible() {
            val position = latestPosition
            val chapterId = current?.chapterId
            if (position != null && chapterId != null && position.chapterId == chapterId && position.ref.hasQuote) {
                narrateFromRef(chapterId, position.ref)
            } else {
                narrateFrom(null, null)
            }
        }

        suspend fun spokenOnPage(ref: MdAnchorRef): Boolean {
            val web = pageWeb ?: return false
            return withTimeoutOrNull(SPOKEN_PROBE_MS) { web.spokenVisibleAwait(ref) } ?: false
        }

        fun openChapter(
            target: String,
            anchor: String? = null,
            text: String? = null,
            ref: MdAnchorRef = MdAnchorRef(),
            occurrence: Int = 0,
            fromVoice: Boolean = false,
            exact: Boolean = false,
        ) {
            val id = target.substringBefore('#')
            if (chapters.none { it.chapterId == id }) return
            val fragment = target.substringAfter('#', "")
            if (!fromVoice && listeningPlaying) followDetached = true
            currentId = id
            resumeChapterFraction = null
            positionGuard.readerMoved()
            jumpAnchor = anchor ?: fragment.takeIf(String::isNotBlank)?.let { "h:$it" }
            jumpToText = text
            jumpOccurrence = occurrence
            jumpRef = ref
            jumpExact = exact
            selected = null
            latestPosition = null
        }
        // Where the voice is, in the page's words: the locator names a chapter
        // and a block, and the reader's own quote anchor already knows how to
        // land on that.
        LaunchedEffect(listeningPlaying) { if (listeningPlaying) followDetached = false }
        LaunchedEffect(utterance, listeningPlaying, pageWeb, selected == null) {
            val spoken = utterance
            if (readAloudUi?.bookId != bookId || spoken == null) {
                spokenRef = null
                followDetached = false
                pausedShowing = null
                return@LaunchedEffect
            }
            val heard = MdAnchorRef(
                selector = spoken.locations.otherLocations[ExactLocatorAnchor.CSS_SELECTOR] as? String,
                before = spoken.text.before,
                highlight = spoken.text.highlight,
                after = spoken.text.after,
            )
            spokenRef = heard
            if (!listeningPlaying) {
                // Paused: nothing follows; whether the reader is away is read
                // off whether the sentence is on the page in front.
                pausedShowing = spokenOnPage(heard)
                return@LaunchedEffect
            }
            pausedShowing = null
            if (selected != null) return@LaunchedEffect
            val onPage = spokenChapterId == currentId && spokenOnPage(heard)
            if (followDetached) {
                // The voice reached the page the reader is on: follow it again.
                if (onPage) followDetached = false
                return@LaunchedEffect
            }
            if (onPage) return@LaunchedEffect
            // The voice moved to a sentence off the page: go after it.
            if (spokenChapterId != null && spokenChapterId != currentId) {
                openChapter(spokenChapterId, fromVoice = true)
            }
            speechTicks++
            jumpAnchor = "speech:$speechTicks"
            jumpToText = spoken.text.highlight
            jumpRef = heard
            jumpOccurrence = 0
        }
        val assetDir = File(book?.rootPath.orEmpty(), "assets")
        // Read outside the action lambda: a Toast is not composed, so its text
        // has to come from here.
        val highlighted = stringResource(R.string.md_highlight_saved)
        val bookmarkUpdated = stringResource(R.string.md_bookmark_updated)
        val noteSaved = stringResource(R.string.md_note_saved)
        val relocateHint = stringResource(R.string.md_sync_relocate_hint)

        // The narration asks which voice when the book's language has none of
        // its own on this device, and waits for an answer: without this sheet a
        // start with no matching voice would hang, and the tap would look
        // ignored. It is the EPUB reader's own sheet, unchanged.
        val narration = remember { container.readAloud as? SpeechReadAloud }
        if (narration != null) {
            val pendingVoice by narration.pendingChoice.collectAsState()
            val asking = pendingVoice?.takeIf { it.bookId == bookId }
            if (asking != null) {
                ReadAloudVoiceSheet(
                    feature = narration,
                    bookId = bookId,
                    pending = asking,
                    start = { place, translation ->
                        scope.launch { narrateFrom(place, translation) }
                    },
                    onDismiss = {
                        // The sheet reports Apply and Cancel the same way. Apply
                        // has already answered the wait, and cancelling then
                        // would kill the session being built; only a wait that
                        // was never answered is a cancel.
                        if (!asking.answer.isCompleted) narration.cancelChoice(bookId)
                    },
                )
            }
        }
        if (deleteConfirm) {
            AlertDialog(
                onDismissRequest = { deleteConfirm = false },
                title = { Text(stringResource(R.string.md_more_delete)) },
                text = { Text(stringResource(R.string.md_more_delete_detail)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            deleteConfirm = false
                            scope.launch {
                                // Rows, files and the shelf row: `forgetBooks` takes
                                // all three apart, so nothing is left behind for the
                                // next reconcile to find.
                                container.mdImporter.forgetBooks(listOf(MdShelfBridge.urlFor(bookId)))
                                finish()
                            }
                        },
                    ) { Text(stringResource(android.R.string.ok)) }
                },
                dismissButton = {
                    TextButton(onClick = { deleteConfirm = false }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                },
            )
        }
        val readAloudConfigured by container.readAloud.configured.collectAsState()
        val awayFromVoice = readAloudAway(
            voice = spokenRef != null,
            playing = listeningPlaying,
            followDetached = followDetached,
            pausedShowing = pausedShowing,
        )
        val returnToVoice: () -> Unit = {
            followDetached = false
            val spoken = utterance
            val heard = spokenRef
            if (spoken != null && heard != null) {
                if (spokenChapterId != null && spokenChapterId != currentId) {
                    openChapter(spokenChapterId, fromVoice = true)
                }
                speechTicks++
                jumpAnchor = "speech:$speechTicks"
                jumpToText = spoken.text.highlight
                jumpRef = heard
                jumpOccurrence = 0
            }
        }
        // The shelf's stub row for this book: what the shared player reads its
        // title and cover from.
        val shelfBook by remember(bookId) {
            container.database.bookDao().observeByUrl(MdShelfBridge.urlFor(bookId))
        }.collectAsState(initial = null)
        MdReaderScreen(
            state = MdReaderUiState(
                title = book?.title ?: "",
                chapters = chapters,
                currentChapterId = current?.chapterId,
                currentTitle = current?.title,
                currentHtml = current?.html,
                assetDir = assetDir,
                typography = typography,
                theme = theme,
                imageDim = imageDim,
                selectedText = selected,
                selectionX = selectionX,
                selectionY = selectionY,
                marks = emptyList(),
                anchoredMarks = allNotes.filter { it.chapterId == current?.chapterId }.mapNotNull { note ->
                    note.selectedText?.let {
                        MdVisualMark(
                            note.anchor, it, note.tint, note.anchorRef(),
                            // A synced-in mark is never painted over the same
                            // words somewhere else in the chapter.
                            exactOnly = MdAnnotationNotices.isInboundNote(note, syncDeviceKey),
                        )
                    }
                },
                jumpToText = jumpToText,
                jumpAnchor = jumpAnchor,
                resumeChapterFraction = resumeChapterFraction,
                jumpRef = jumpRef,
                jumpOccurrence = jumpOccurrence,
                jumpExact = jumpExact,
                spokenRef = spokenRef,
                position = bookProgress,
            ),
            selectionLayout = appSettings?.selectionActionLayout ?: SelectionActionLayout.default,
            // The EPUB reader's own switch: release on a word and the sheet opens.
            // An external dictionary target keeps the action bar instead, because
            // firing it on every long press would launch another app.
            lookUpOnLongPress = appSettings?.dictionaryOnLongPress == true &&
                appSettings?.definitionTarget == DefinitionTarget.BUILT_IN,
            highlightPalette = highlightPalette,
            onBack = { finish() },
            onSelectChapter = { openChapter(it) },
            onPosition = { position ->
                if (position.chapterId == current?.chapterId && latestPosition != position) {
                    latestPosition = position
                    resumeChapterFraction = null
                    val index = chapters.indexOfFirst { it.chapterId == position.chapterId }
                    if (index >= 0) {
                        bookProgress = (index + position.fraction) / chapters.size
                        when (positionGuard.onReport(position.chapterId, position.anchor)) {
                            MdPositionGuard.Report.SAME_PLACE, MdPositionGuard.Report.SETTLED_DEFAULT -> Unit
                            MdPositionGuard.Report.SETTLED_RESTORED -> session?.onPageTurned(bookProgress)
                            MdPositionGuard.Report.RECORD -> reading?.record(
                                position.chapterId, position.anchor, bookProgress, position.fraction, position.ref,
                            )
                        }
                    }
                }
                if (position.chapterId == current?.chapterId) {
                    val ref = spokenRef
                    if (ref != null) {
                        scope.launch {
                            val visible = withTimeoutOrNull(SPOKEN_PROBE_MS) {
                                pageWeb?.spokenVisibleAwait(ref)
                            } ?: false
                            val playingNow = container.readAloud.session.value
                                ?.takeIf { it.bookId == bookId }?.playing == true
                            if (playingNow) {
                                if (visible) followDetached = false
                            } else {
                                pausedShowing = visible
                            }
                        }
                    }
                }
            },
            bookmarked = isBookmarkedHere(bookmarks, current?.chapterId, latestPosition?.anchor),
            onOpenSearch = { showSearch = "" },
            chapterProgress = (latestPosition?.fraction ?: 0.0).toFloat(),
            turnStyle = turnStyle,
            footerFields = footerFields,
            onOpenContents = {
                // A jump is a request for the passage picked next: clearing it
                // here is what lets the reader open the same mark twice.
                jumpToText = null
                jumpAnchor = null
                resumeChapterFraction = null
                showContents = true
            },
            onOpenTypography = { showSettings = true },
            onOpenBookInfo = { showBookInfo = true },
            onReadAloud = {
                // A problem already shown is cleared first: the state does not
                // repeat a value, so asking again after reading the same
                // sentence failed would otherwise answer with the old toast's
                // silence.
                container.readAloud.dismissProblem(bookId)
                scope.launch { narrateFromVisible() }
            },
            readAloudPlayer = { modifier, _ ->
                container.readAloud.Player(
                    bookId = bookId,
                    theme = theme,
                    away = awayFromVoice,
                    onReturnToVoice = returnToVoice,
                    onReadFromHere = { scope.launch { narrateFromVisible() } },
                    settlePlace = {},
                    onChooseNarration = null,
                    book = shelfBook,
                    authors = listOfNotNull(book?.author?.takeIf { it.isNotBlank() }),
                    onBookmark = { locator ->
                        val chapter = chapters.firstOrNull { it.chapterId == narrationChapterId(locator) }
                        val quote = locator.text.highlight.orEmpty()
                        if (chapter != null && quote.isNotBlank()) {
                            val ref = MdAnchorRef(
                                selector = locator.locations.otherLocations[ExactLocatorAnchor.CSS_SELECTOR] as? String,
                                before = locator.text.before,
                                highlight = quote,
                                after = locator.text.after,
                            )
                            scope.launch {
                                annotations.toggleBookmark(
                                    bookId, chapter.chapterId, chapter.title, quote,
                                    ref.selector ?: quote, ref,
                                )
                                Toast.makeText(this@MdReaderActivity, bookmarkUpdated, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onRecap = null,
                    onOpenBookInfo = { showBookInfo = true },
                    modifier = modifier,
                    start = { place, translation -> scope.launch { narrateFrom(place, translation) } },
                )
            },
            readAloudConfigured = readAloudConfigured,
            onReaderScroll = { if (listeningPlaying) followDetached = true },
            onPage = { pageWeb = it },
            onDeleteBook = { deleteConfirm = true },
            onOpenImage = { src, alt -> viewedImage = openImage(src, alt, assetDir) },
            onAction = { action ->
                when (action) {
                    is MdSelectionAction.Selected -> {
                        selected = action.text
                        selectedAnchor = action.anchor
                        selectedRef = action.ref
                        selectionX = action.x
                        selectionY = action.y
                    }
                    MdSelectionAction.Note -> {
                        val text = selected
                        if (text != null && current != null) {
                            val anchor = selectedAnchor
                            val ref = selectedRef
                            scope.launch {
                                // A note cleared to a highlight and filled in again is
                                // still the one row on this passage, whatever kind it
                                // holds right now; filter by kind and the editor would
                                // forget its tint and mint a second annotation.
                                val existing = annotations.existingAt(bookId, current.chapterId, anchor)
                                noteFor = NoteTarget(current, text, anchor, existing, ref)
                            }
                        }
                        selected = null
                    }
                    is MdSelectionAction.Highlight -> {
                        val text = selected
                        val anchor = selectedAnchor
                        val ref = selectedRef
                        if (text != null && current != null) {
                            scope.launch {
                                annotations.saveHighlight(
                                    bookId, current.chapterId, current.title, text, action.tint.name, anchor, ref,
                                )
                                Toast.makeText(this@MdReaderActivity, highlighted, Toast.LENGTH_SHORT).show()
                            }
                        }
                        selected = null
                    }
                    MdSelectionAction.Bookmark -> {
                        val text = selected
                        val anchor = if (text != null) selectedAnchor else latestPosition?.anchor
                        val ref = if (text != null) selectedRef else latestPosition?.ref ?: MdAnchorRef()
                        if (anchor != null && current != null) {
                            scope.launch {
                                annotations.toggleBookmark(bookId, current.chapterId, current.title, text, anchor, ref)
                                Toast.makeText(this@MdReaderActivity, bookmarkUpdated, Toast.LENGTH_SHORT).show()
                            }
                        }
                        selected = null
                    }
                    MdSelectionAction.Copy -> {
                        selected?.let {
                            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(null, it))
                        }
                        selected = null
                    }
                    MdSelectionAction.Share -> {
                        selected?.let {
                            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, it)
                            }, null))
                        }
                        selected = null
                    }
                    MdSelectionAction.Search -> {
                        showSearch = selected.orEmpty()
                        selected = null
                    }
                    MdSelectionAction.Translate -> {
                        selected?.let { showTranslation = it }
                        selected = null
                    }
                    MdSelectionAction.ReadAloud -> {
                        val ref = if (selectedRef.hasQuote) selectedRef else selectedRef.copy(highlight = selected.orEmpty())
                        val chapterId = current?.chapterId
                        selected = null
                        if (chapterId != null) {
                            scope.launch { narrateFromRef(chapterId, ref) }
                        }
                    }
                    MdSelectionAction.Explain -> {
                        val text = selected
                        if (text != null && current != null) {
                            // The whole chapter is the context: Markdown has no
                            // per-paragraph position, and a document's chapter is
                            // what the passage's meaning leans on. Whatever earlier
                            // chapters said about it goes along, labelled.
                            explainer.ask(
                                text,
                                current.markdown,
                                chapterId = current.chapterId,
                                related = contextIndex
                                    ?.related(text, beforeChapter = current.orderSort + 1)
                                    .orEmpty(),
                            )
                            explainAnchor = selectedAnchor
                            explainRef = selectedRef
                            explainChapter = current
                            showExplanation = true
                        }
                        selected = null
                    }
                    MdSelectionAction.Dictionary -> {
                        val text = selected
                        if (text != null && current != null) {
                            // The chapter's script is the only language hint a
                            // Markdown book has; the sheet lets the reader pick
                            // another from inside it.
                            defineWord = DefinitionQuery(text.trim(), MdLanguage.guess(current.markdown))
                        }
                        selected = null
                    }
                    MdSelectionAction.Dismiss -> selected = null
                }
            },
        )

        allNotes.firstOrNull { it.noteId == readNoteId }?.let { note ->
            val passage = note.selectedText.orEmpty()
            NoteSheet(
                note = NoteSheetData(note.note, HighlightTint.fromName(note.tint), note.chapter, note.createdAt,
                    note.updatedAt.takeIf { it != note.createdAt }?.times(1000)),
                passage = passage,
                theme = theme,
                palette = highlightPalette,
                actions = NoteSheetActions(
                    onEdit = {
                        chapters.firstOrNull { it.chapterId == note.chapterId }?.let { chapter ->
                            noteFor = NoteTarget(chapter, passage, note.anchor, note, note.anchorRef())
                        }
                        readNoteId = null
                    },
                    onRecolour = { tint ->
                        scope.launch {
                            annotations.recolour(note, tint.name)
                        }
                    },
                    onShare = {
                        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, note.note.orEmpty())
                        }, null))
                    },
                    onDelete = {
                        readNoteId = null
                        scope.launch { annotations.deleteNote(note.noteId) }
                    },
                ),
                onDismiss = { readNoteId = null },
            )
        }

        // Reuse upstream's NoteEditor (pure UI: only takes text/tint/theme, no locator).
        noteFor?.let { (chapter, passage, anchor, existing, ref) ->
            NoteEditor(
                passage = passage,
                initialNote = existing?.note.orEmpty(),
                initialTint = existing?.tint?.let(HighlightTint::fromName) ?: highlightPalette.passageNoteTint,
                theme = theme,
                palette = highlightPalette,
                titleRes = R.string.annotation_note_title,
                hintRes = R.string.annotation_note_hint,
                clearRes = R.string.annotation_note_remove,
                onSave = { note, tint ->
                    scope.launch {
                        annotations.saveNote(bookId, chapter.chapterId, chapter.title, passage, note, tint?.name, anchor, ref)
                        Toast.makeText(this@MdReaderActivity, noteSaved, Toast.LENGTH_SHORT).show()
                    }
                    noteFor = null
                },
                onDismiss = { noteFor = null },
            )
        }

        showTranslation?.let { passage ->
            val language = MdLanguage.guess(current?.markdown.orEmpty())
            val source = MdLanguage.translationSource(passage, language)
            val title = book?.title
            val author = book?.author
            val chapter = current?.title
            container.translate.Sheet(
                passage = passage,
                declared = listOfNotNull(source),
                onDismiss = { showTranslation = null },
                bookUrl = MdShelfBridge.urlFor(bookId),
                book = {
                    BookFacts(
                        title = title,
                        author = author,
                        chapter = chapter,
                        language = language,
                    )
                },
            )
        }

        // The EPUB reader's definition sheet, on the same dictionary settings
        // and the same offline packs.
        defineWord?.let { query ->
            key(query) {
                val appLanguage = LocalConfiguration.current.locales[0].toLanguageTag()
                val defaultLanguage = query.language
                var pickedLanguage by rememberSaveable(query) { mutableStateOf<String?>(null) }
                val language = pickedLanguage ?: defaultLanguage
                val baseUrl = appSettings?.dictionaryBaseUrl ?: DictionaryUrl.DEFAULT_BASE_URL
                DefinitionSheet(
                    word = query.word,
                    vocabularyAction = { definition, translationLanguage ->
                        val chapter = current
                        if (chapter != null) {
                            val language = vocabularyLanguage(query.language)
                            val place = MdAnchors.locator(bookId, chapter.chapterId, selectedRef)
                                ?.toJSON()?.toString()
                            val occurrence = VocabularyOccurrence(
                                bookUrl = MdShelfBridge.urlFor(bookId),
                                bookTitle = book?.title.orEmpty(),
                                locationKey = vocabularyLocationKey(place ?: "${chapter.chapterId}#$selectedAnchor"),
                                locator = place,
                                sentence = vocabularySentence(selectedRef.before, query.word, selectedRef.after, language),
                                lastSeenAt = 0,
                            )
                            VocabularyLookupAction(
                                repository = container.vocabulary,
                                lookup = VocabularyLookup(query.word, language, occurrence),
                                autoSave = appSettings?.vocabularyAutoSave ?: false,
                                definition = definition,
                                translationLanguage = translationLanguage,
                            )
                        }
                    },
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
                        this@MdReaderActivity.lookUpExternally(it, baseUrl)
                        defineWord = null
                    },
                    onOpenInBrowser = { term, site ->
                        this@MdReaderActivity.openDictionaryEntry(term, site)
                        defineWord = null
                    },
                    onDismiss = { defineWord = null },
                    onLookupSuggestion = { word, suggestionLanguage ->
                        defineWord = DefinitionQuery(word, suggestionLanguage ?: query.language)
                    },
                )
            }
        }

        if (showExplanation) {
            MdExplainSheet(
                explainer = explainer,
                onDismiss = { showExplanation = false },
                onCopy = { text ->
                    getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText(null, text))
                },
                onSaveNote = { text ->
                    val chapter = explainChapter
                    val passage = explainer.panel.value?.selection
                    if (chapter != null && !passage.isNullOrBlank() && explainAnchor.isNotBlank()) {
                        scope.launch {
                            annotations.saveNote(
                                bookId = bookId,
                                chapterId = chapter.chapterId,
                                chapterTitle = chapter.title,
                                selected = passage,
                                note = text,
                                tint = null,
                                anchor = explainAnchor,
                                ref = explainRef,
                            )
                            Toast.makeText(this@MdReaderActivity, noteSaved, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onAskQuestion = explainer::askQuestion,
            )
        }

        viewedImage?.let { image ->
            ImageViewer(image = image, theme = theme, onDismiss = { viewedImage = null })
        }

        if (showBookInfo) {
            // What the shelf knows about this book: a Markdown chapter is a file,
            // so there is no page count or publisher to show here.
            AlertDialog(
                onDismissRequest = { showBookInfo = false },
                confirmButton = {
                    TextButton(onClick = { showBookInfo = false }) { Text(stringResource(R.string.close)) }
                },
                title = { Text(book?.title ?: current?.title.orEmpty()) },
                text = {
                    Column {
                        book?.author?.takeIf { it.isNotBlank() }?.let { author ->
                            Text(stringResource(R.string.sort_author) + ": " + author)
                        }
                        Text(stringResource(R.string.go_to_chapters) + ": " + chapters.size.toString())
                        Text(
                            stringResource(R.string.reader_progress) + ": " +
                                stringResource(R.string.reader_sync_percent, (bookProgress * 100).roundToInt()),
                        )
                    }
                },
            )
        }


        // Everything that moves the reader around the book: contents, bookmarks,
        // highlights and notes, in one screen with four tabs — the same shape as
        // the EPUB reader's contents screen.
        showSearch?.let { initial ->
            MdSearchDialog(chapters, initial, onDismiss = { showSearch = null }) { id, text, occurrence ->
                // No anchor: a search hit lands by its words, and the
                // occurrence says which time. `MD_GO` has nothing to try first.
                openChapter(id, text = text, occurrence = occurrence)
                showSearch = null
            }
        }

        BackHandler(showContents) { showContents = false }
        if (showContents) {
            MdContentsScreen(
                title = book?.title ?: "",
                chapters = chapters,
                currentChapterId = current?.chapterId,
                bookmarks = bookmarks,
                highlights = allNotes.filter { it.kind == "HIGHLIGHT" },
                notes = allNotes.filter { it.kind == "NOTE" },
                onChapterSelected = { id ->
                    openChapter(id)
                    showContents = false
                },
                onBookmarkSelected = { bookmark ->
                    val inbound = MdAnnotationNotices.isInboundBookmark(bookmark, syncDeviceKey)
                    if (inbound && MdAnnotationNotices.chapterMissing(bookmark.chapterId, chapters)) {
                        Toast.makeText(this@MdReaderActivity, relocateHint, Toast.LENGTH_SHORT).show()
                    } else {
                        openChapter(
                            bookmark.chapterId, bookmark.anchor, bookmark.text, bookmark.anchorRef(),
                            exact = inbound,
                        )
                        showContents = false
                    }
                },
                onNoteSelected = { mark ->
                    val inbound = MdAnnotationNotices.isInboundNote(mark, syncDeviceKey)
                    if (inbound && MdAnnotationNotices.chapterMissing(mark.chapterId, chapters)) {
                        // No chapter to open here: say what happened, stay in the list.
                        Toast.makeText(this@MdReaderActivity, relocateHint, Toast.LENGTH_SHORT).show()
                    } else {
                        openChapter(
                            mark.chapterId, mark.anchor, mark.selectedText, mark.anchorRef(),
                            exact = inbound,
                        )
                        if (mark.kind == "NOTE") readNoteId = mark.noteId
                        showContents = false
                    }
                },
                onBookmarkDeleted = { bookmark ->
                    scope.launch { annotations.deleteBookmark(bookmark) }
                },
                onNoteDeleted = { mark ->
                    scope.launch { annotations.deleteNote(mark.noteId) }
                },
                onExport = {
                    shareText(
                        exportMdNotebookMarkdown(
                            title = book?.title.orEmpty(),
                            author = book?.author,
                            chapters = chapters,
                            notes = allNotes,
                            bookmarks = bookmarks,
                        ),
                        book?.title,
                    )
                },
                onClose = { showContents = false },
                noteNotices = markNotices.notes,
                bookmarkNotices = markNotices.bookmarks,
            )
        }

        // One sheet, not the EPUB reader's pair: the appearance sheet and the
        // advanced sections behind it are the same four things here, and two
        // sheets to reach a line height was the wrong shape for a single
        // scrolling column. See MdSettingsSheet.
        if (showSettings && prefs != null) {
            MdSettingsSheet(
                prefs = prefs,
                theme = theme,
                repository = container.readerPreferences,
                onDismiss = { showSettings = false },
            )
        }
    }
}
