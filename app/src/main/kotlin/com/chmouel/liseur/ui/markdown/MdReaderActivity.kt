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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.flow.firstOrNull
import com.chmouel.liseur.R
import com.chmouel.liseur.tts.SpeechTranslation
import com.chmouel.liseur.tts.ReadAloudVoiceSheet
import com.chmouel.liseur.tts.SpeechReadAloud
import com.chmouel.liseur.container
import android.graphics.BitmapFactory
import com.chmouel.liseur.data.markdown.MdImporter
import com.chmouel.liseur.reader.chrome.ImageViewer
import com.chmouel.liseur.reader.chrome.ViewedImage
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdLanguage
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.data.markdown.MdReadingState
import com.chmouel.liseur.data.markdown.MdAnchorRef
import com.chmouel.liseur.data.markdown.exportMdNotebookMarkdown
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.anchorRef
import com.chmouel.liseur.data.library.ReadingSessionRecorder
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
import com.chmouel.liseur.reader.annotations.shareText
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
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.toUrl
import java.io.File
import kotlin.math.roundToInt

/** Which step gave up when a book could not be narrated. */
private const val READ_ALOUD = "md-read-aloud"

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
            // come back bright just because it is a Markdown book.
            LaunchedEffect(readerPrefs?.brightness) {
                window.attributes = window.attributes.apply {
                    screenBrightness =
                        resolveScreenBrightness(readerPrefs?.brightness).windowBrightness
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
                    MdReaderContent(
                        bookId = bookId,
                        db = db,
                        theme = theme,
                        typography = typography,
                        prefs = readerPrefs,
                        turnStyle = turnStyle,
                        footerFields = readerPrefs?.mdFooterFields ?: MdFooterField.Default,
                    )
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
        db: com.chmouel.liseur.data.markdown.MdDatabase,
        theme: ReaderTheme,
        typography: MdTypography,
        prefs: ReaderPrefs?,
        turnStyle: PageTurnStyle,
        footerFields: Set<MdFooterField>,
    ) {
        val scope = rememberCoroutineScope()
        val annotations = container.mdAnnotations
        var book by remember { mutableStateOf<MdBook?>(null) }
        val chapters by db.chapters().observe(bookId).collectAsState(initial = emptyList())
        val allNotes by db.notes().observe(bookId).collectAsState(initial = emptyList())
        var currentId by remember { mutableStateOf<String?>(null) }
        var loaded by remember { mutableStateOf(false) }
        var latestPosition by remember { mutableStateOf<MdPagePosition?>(null) }
        var bookProgress by remember { mutableStateOf(0.0) }
        var jumpAnchor by remember { mutableStateOf<String?>(null) }
        // The words that anchor sits on, when the mark knows them.
        var jumpRef by remember { mutableStateOf(MdAnchorRef()) }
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
        var showRecap by remember { mutableStateOf(false) }
        var showBookInfo by remember { mutableStateOf(false) }
        // A picture the reader tapped, opened the way the EPUB reader opens one.
        var viewedImage by remember { mutableStateOf<ViewedImage?>(null) }
        // The passage the explanation is about, so an answer can be kept as a note
        // on it once the selection itself is gone.
        var explainAnchor by remember { mutableStateOf("") }
        // The words the explained passage sits on, so keeping the answer as a
        // note does not make a mark that cannot be found after a re-render.
        var explainRef by remember { mutableStateOf(MdAnchorRef()) }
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
        // Which time the passage appears, so a search result opens the one that
        // was tapped rather than the first.
        var jumpOccurrence by remember { mutableIntStateOf(0) }
        val bookmarks by annotations.bookmarks(bookId).collectAsState(initial = emptyList())
        // The word the dictionary sheet is open on, with the language the
        // chapter is written in, as far as its script tells.
        var defineWord by remember { mutableStateOf<DefinitionQuery?>(null) }
        val appSettings by container.appSettings.settings.collectAsState(initial = null)
        val highlightPalette = appSettings?.highlightPalette ?: HighlightPalette()
        // Explains a selected passage with the chapter it sits in as context.
        val explainer = remember(bookId) {
            com.chmouel.liseur.companion.MdExplainer(
                scope = scope,
                server = container.companionServer,
            )
        }
        // Summarises the chapter on screen, once, when the reader asks.
        val recap = remember(bookId) {
            com.chmouel.liseur.companion.MdRecap(
                scope = scope,
                server = container.companionServer,
            )
        }

        LaunchedEffect(bookId) {
            val loadedBook = db.books().get(bookId)?.let { container.mdImporter.refreshLegacy(it) }
            book = loadedBook
            if (loadedBook != null) {
                container.mdShelfBridge.markOpened(loadedBook)
                val progress = db.progress().observe(bookId).firstOrNull()
                currentId = progress?.chapterId
                jumpAnchor = progress?.anchor
                jumpRef = progress?.anchorRef() ?: MdAnchorRef()
                session?.onReaderReady()
            }
            loaded = true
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

        /**
         * Hands the book to the shared narration: packaged as a publication,
         * opened and held, then started at [place] — or at the head of the
         * chapter on screen when the caller has no place in mind.
         */
        suspend fun narrateFrom(place: Locator?, translation: SpeechTranslation?) {
            val currentBook = book ?: return sayReadAloudUnavailable("no book open")
            val packageFile = container.mdPublication.packageOf(currentBook, chapters)
                ?: return sayReadAloudUnavailable("packaging ${chapters.size} chapters")
            val asset = container.assetRetriever
                .retrieve(packageFile.toUrl(isDirectory = false))
                .getOrNull() ?: return sayReadAloudUnavailable("no asset for ${packageFile.name}")
            val publication = container.publicationOpener
                .open(asset, allowUserInteraction = false)
                .getOrNull() ?: return sayReadAloudUnavailable("Readium refused ${packageFile.name}")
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

        fun openChapter(
            target: String,
            anchor: String? = null,
            text: String? = null,
            ref: MdAnchorRef = MdAnchorRef(),
            occurrence: Int = 0,
        ) {
            val id = target.substringBefore('#')
            if (chapters.none { it.chapterId == id }) return
            val fragment = target.substringAfter('#', "")
            currentId = id
            jumpAnchor = anchor ?: fragment.takeIf(String::isNotBlank)?.let { "h:$it" }
            jumpToText = text
            jumpOccurrence = occurrence
            jumpRef = ref
            selected = null
            latestPosition = null
        }
        // Where the voice is, in the page's words: the locator names a chapter
        // and a block, and the reader's own quote anchor already knows how to
        // land on that.
        LaunchedEffect(bookId) {
            // The session emits for every change of state, not only for a new
            // sentence: pausing, resuming and the wait before the first word all
            // repeat the sentence that is already on screen. Following those
            // again would scroll a reader who paused and moved on back to the
            // voice, so only a sentence that differs is followed.
            var lastHeard: Locator? = null
            container.readAloud.session.collect { spoken ->
                // Another book may be the one being read, or this one's voice
                // may have stopped. Either way this page keeps no tint: the
                // tint says "being read now", and that would be a lie.
                if (spoken?.bookId != bookId) {
                    spokenRef = null
                    lastHeard = null
                    return@collect
                }
                val utterance = spoken.utterance ?: return@collect
                if (utterance == lastHeard) return@collect
                lastHeard = utterance
                val chapterOf = utterance.href.toString().substringAfterLast('/')
                    .removeSuffix(".xhtml")
                if (chapterOf.isNotEmpty() && chapterOf != currentId) openChapter(chapterOf)
                speechTicks++
                jumpAnchor = "speech:$speechTicks"
                jumpToText = utterance.text.highlight
                val heard = MdAnchorRef(
                    selector = utterance.locations.otherLocations[ExactLocatorAnchor.CSS_SELECTOR] as? String,
                    before = utterance.text.before,
                    highlight = utterance.text.highlight,
                    after = utterance.text.after,
                )
                jumpRef = heard
                spokenRef = heard
                jumpOccurrence = 0
            }
        }
        val assetDir = File(book?.rootPath.orEmpty(), "assets")
        // Read outside the action lambda: a Toast is not composed, so its text
        // has to come from here.
        val highlighted = stringResource(R.string.md_highlight_saved)
        val bookmarkUpdated = stringResource(R.string.md_bookmark_updated)
        val noteSaved = stringResource(R.string.md_note_saved)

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
                selectedText = selected,
                selectionX = selectionX,
                selectionY = selectionY,
                marks = emptyList(),
                anchoredMarks = allNotes.filter { it.chapterId == current?.chapterId }.mapNotNull { note ->
                    note.selectedText?.let { MdVisualMark(note.anchor, it, note.tint, note.anchorRef()) }
                },
                jumpToText = jumpToText,
                jumpAnchor = jumpAnchor,
                jumpRef = jumpRef,
                jumpOccurrence = jumpOccurrence,
                spokenRef = spokenRef,
                position = bookProgress,
            ),
            selectionLayout = appSettings?.selectionActionLayout ?: SelectionActionLayout.default,
            highlightPalette = highlightPalette,
            onBack = { finish() },
            onSelectChapter = { openChapter(it) },
            onPosition = { position ->
                if (position.chapterId == current?.chapterId && latestPosition != position) {
                    latestPosition = position
                    val index = chapters.indexOfFirst { it.chapterId == position.chapterId }
                    if (index >= 0) {
                        bookProgress = (index + position.fraction) / chapters.size
                        reading?.record(position.chapterId, position.anchor, bookProgress, position.ref)
                    }
                }
            },
            bookmarked = isBookmarkedHere(bookmarks, current?.chapterId, latestPosition?.anchor),
            onOpenSearch = { showSearch = "" },
            chapterProgress = (latestPosition?.fraction ?: 0.0).toFloat(),
            turnStyle = turnStyle,
            footerFields = footerFields,
            onOpenRecap = {
                // The chapter's own Markdown, not the HTML: a summary of the
                // prose is what the reader asked for, and tags are noise to it.
                current?.let { chapter ->
                    showRecap = recap.ask(chapter.title, chapter.markdown)
                }
            },
            onOpenContents = {
                // A jump is a request for the passage picked next: clearing it
                // here is what lets the reader open the same mark twice.
                jumpToText = null
                jumpAnchor = null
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
                scope.launch { narrateFrom(null, null) }
            },
            readAloudPlayer = { modifier ->
                container.readAloud.Player(
                    bookId = bookId,
                    theme = theme,
                    controls = true,
                    // This page is the only one reading it, so it is never away
                    // from the voice it is following.
                    away = false,
                    onReturnToVoice = {},
                    // Both are for a reader who has scrolled away from the
                    // voice. This page follows the voice itself and never
                    // reports being away, so the narration would never draw
                    // them; saying so with null beats a callback that cannot
                    // run. Reading from here is the menu's Read aloud.
                    onReadFromHere = null,
                    modifier = modifier,
                    start = { place, translation -> scope.launch { narrateFrom(place, translation) } },
                )
            },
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
                                val existing = annotations.existing(bookId, current.chapterId, anchor, "NOTE")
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
                    MdSelectionAction.Explain -> {
                        val text = selected
                        if (text != null && current != null) {
                            // The whole chapter is the context: Markdown has no
                            // per-paragraph position, and a document's chapter is
                            // what the passage's meaning leans on.
                            explainer.ask(text, current.markdown)
                            explainAnchor = selectedAnchor
                            explainRef = selectedRef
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

        // Reuse upstream's translation sheet — it asks the reader's own
        // configured service, so no provider/model is hardcoded here. A
        // Markdown book declares no languages, so the chapter's script stands
        // in for them, and the book's own url is what per-book translation
        // preferences and glossaries are keyed by.
        showTranslation?.let { passage ->
            val language = MdLanguage.guess(current?.markdown.orEmpty())
            val title = book?.title
            val author = book?.author
            val chapter = current?.title
            container.translate.Sheet(
                passage = passage,
                declared = listOfNotNull(language),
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
                    val chapter = current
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

        if (showRecap) {
            MdRecapSheet(
                recap = recap,
                onDismiss = { showRecap = false },
                onCopy = { text ->
                    getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText(null, text))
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
                    openChapter(bookmark.chapterId, bookmark.anchor, bookmark.text, bookmark.anchorRef())
                    showContents = false
                },
                onNoteSelected = { mark ->
                    openChapter(mark.chapterId, mark.anchor, mark.selectedText, mark.anchorRef())
                    if (mark.kind == "NOTE") readNoteId = mark.noteId
                    showContents = false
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
