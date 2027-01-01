package com.chmouel.liseur.ui.pdf

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import com.chmouel.liseur.R
import com.chmouel.liseur.container
import com.chmouel.liseur.data.markdown.MdLanguage
import com.chmouel.liseur.data.pdf.PdfShelfBridge
import com.chmouel.liseur.data.settings.AppSettings
import com.chmouel.liseur.data.settings.DefinitionTarget
import com.chmouel.liseur.reader.SelectionLookupGesture
import com.chmouel.liseur.reader.annotations.SelectionAction
import com.chmouel.liseur.reader.annotations.SelectionActionLayout
import com.chmouel.liseur.reader.annotations.SelectionActionStyle
import com.chmouel.liseur.reader.annotations.SelectionActions
import com.chmouel.liseur.reader.annotations.SelectionBookContext
import com.chmouel.liseur.reader.annotations.SelectionPopup
import com.chmouel.liseur.reader.annotations.SheetSelectionActionBar
import com.chmouel.liseur.reader.annotations.askAiPrompt
import com.chmouel.liseur.reader.annotations.asksAi
import com.chmouel.liseur.reader.annotations.canHandleSelectionIntent
import com.chmouel.liseur.reader.annotations.citationText
import com.chmouel.liseur.reader.annotations.copySelection
import com.chmouel.liseur.reader.annotations.launchSelectionIntent
import com.chmouel.liseur.reader.annotations.lookUpExternally
import com.chmouel.liseur.reader.annotations.openDictionaryEntry
import com.chmouel.liseur.reader.annotations.processTextIntent
import com.chmouel.liseur.reader.annotations.rememberSmartSelectionActions
import com.chmouel.liseur.reader.annotations.selectionWebsiteIntent
import com.chmouel.liseur.reader.annotations.shareText
import com.chmouel.liseur.reader.annotations.webSearchIntent
import com.chmouel.liseur.reader.dictionary.DefinitionQuery
import com.chmouel.liseur.reader.dictionary.DefinitionSheet
import com.chmouel.liseur.reader.dictionary.altLanguageFor
import com.chmouel.liseur.reader.dictionary.definitionLookupLanguages
import com.chmouel.liseur.reader.dictionary.resolveSelectedDefinitionLanguage
import com.chmouel.liseur.vocabulary.VocabularyLookup
import com.chmouel.liseur.vocabulary.VocabularyLookupAction
import com.chmouel.liseur.vocabulary.VocabularyOccurrence
import com.chmouel.liseur.vocabulary.vocabularyLanguage
import com.chmouel.liseur.vocabulary.vocabularyLocationKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun pdfSelectionLanguage(text: String, pageLanguage: String?): String? =
    MdLanguage.translationSource(text, pageLanguage)
        ?: "zh-Hans".takeIf { text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN } }

internal fun Context.sharePdfText(text: String, title: String) {
    runCatching { shareText(text, title) }.onFailure {
        Toast.makeText(this, R.string.selection_no_handler, Toast.LENGTH_SHORT).show()
    }
}

@Composable
internal fun PdfSelectionMenu(
    vm: PdfReaderViewModel,
    view: PdfPageView,
    selected: PdfPageView.PdfSelectionState,
    settings: AppSettings,
    offset: IntOffset,
    scope: CoroutineScope,
    onNote: () -> Unit,
    onExplain: () -> Unit,
    onTranslate: (String?) -> Unit,
    onSearch: (String) -> Unit,
    onRead: (() -> Unit)?,
) {
    val context = LocalContext.current
    val container = context.container
    val book = vm.book ?: return
    val locale = LocalConfiguration.current.locales[0]
    val text = selected.text
    val word = text.trim()
    val mark = selected.existing
    val tint = mark?.let { tintOf(it.color) }
    val language = remember(text, view.pageLanguage) { pdfSelectionLanguage(text, view.pageLanguage) }
    val baseUrl = settings.dictionaryBaseUrl
    val external = settings.definitionTarget == DefinitionTarget.EXTERNAL_APP
    val ready by container.translate.ready.collectAsState()
    val translateLabel by container.translate.action.collectAsState()
    val processAvailable = remember { context.canHandleSelectionIntent(processTextIntent()) }
    val webAvailable = remember { context.canHandleSelectionIntent(webSearchIntent()) }
    var query by remember(selected.revision) {
        val auto = selected.autoLookup && !external && settings.dictionaryOnLongPress &&
            SelectionLookupGesture().select(word, locale)
        mutableStateOf(if (auto) DefinitionQuery(word, language) else null)
    }
    val occurrence = remember(selected.revision) {
        VocabularyOccurrence(
            bookUrl = PdfShelfBridge.urlFor(vm.bookId), bookTitle = book.title,
            locationKey = vocabularyLocationKey("${selected.start.page}:${selected.start.rects.first().joinToString()}"),
            locator = null, sentence = text, lastSeenAt = 0,
        )
    }
    val lookup = VocabularyLookup(word, vocabularyLanguage(language), occurrence)
    fun finish() {
        if (view.isCurrent(selected)) view.clearSelection()
    }
    fun act(action: () -> Unit): () -> Unit = {
        if (view.isCurrent(selected)) {
            action()
            finish()
        }
    }
    val actions = SelectionActions(
        // EPUB also has a platform Copy item. This custom view only has this bar.
        layout = if (settings.selectionActionLayout == SelectionActionLayout.default) {
            settings.selectionActionLayout.withStyle(SelectionAction.COPY.id, SelectionActionStyle.ICON)
        } else settings.selectionActionLayout,
        smartActions = rememberSmartSelectionActions(text, language, onActionInvoked = ::finish),
        onHighlight = { colour ->
            if (view.isCurrent(selected)) {
                val argb = colour.color.toArgb()
                if (mark != null) vm.updateColor(mark.id, argb)
                else vm.addHighlight(selected.parts, argb)
                finish()
            }
        },
        onDelete = mark?.let { act { vm.deleteAnnotation(it.id) } },
        onNote = act(onNote),
        onExtend = if (mark == null && query == null) ({
            if (view.isCurrent(selected)) {
                view.extendSelection()
                Toast.makeText(context, R.string.pdf_extend_hint, Toast.LENGTH_LONG).show()
            }
        }) else null,
        onSearch = act { onSearch(word) },
        onLookUp = {
            if (view.isCurrent(selected)) {
                if (external) {
                    context.lookUpExternally(word, baseUrl)
                    finish()
                } else query = DefinitionQuery(word, language)
            }
        },
        onShare = act { context.sharePdfText(text, book.title) },
        onCopy = act { context.copySelection(text) },
        onCitation = act { context.copySelection(citationText(text, book.title, listOfNotNull(book.author))) },
        onOpenWith = if (processAvailable) act { context.launchSelectionIntent(processTextIntent(text), true) } else null,
        onWebSearch = if (webAvailable) act { context.launchSelectionIntent(webSearchIntent(text)) } else null,
        onWebsite = { entry ->
            if (view.isCurrent(selected)) {
                val here = SelectionBookContext(title = book.title, authors = listOfNotNull(book.author),
                    page = selected.page + 1, pages = vm.pageCount,
                    progress = (100.0 * (selected.page + 1) / vm.pageCount).toInt())
                val term = if (entry.action.asksAi) context.askAiPrompt(text, language, here) else text
                selectionWebsiteIntent(entry, term, language, here)?.let { context.launchSelectionIntent(it) }
                finish()
            }
        },
        onSaveVocabulary = if (lookup.normalized != null && query == null) act {
            scope.launch {
                val saved = try {
                    container.vocabulary.collect(lookup, null, null) != null
                } catch (_: android.database.SQLException) {
                    false
                }
                Toast.makeText(context, if (saved) R.string.vocabulary_saved else R.string.vocabulary_error,
                    Toast.LENGTH_SHORT).show()
            }
        } else null,
        onTranslate = if (ready && container.translate.isAvailable) act { onTranslate(language) } else null,
        translateLabel = translateLabel,
        onExplain = act(onExplain),
        onReadAloud = onRead?.let { act(it) },
    )
    val current = query
    if (current == null) {
        SelectionPopup(offset, actions, tint, settings.highlightPalette, ::finish, dismissOnOutsideTouch = false)
        return
    }
    var picked by remember(current) { mutableStateOf<String?>(null) }
    val source = picked ?: current.language
    DefinitionSheet(
        word = current.word,
        fallbackWords = DefinitionQuery(current.word, source).fallbackWords(),
        languages = definitionLookupLanguages(source, picked != null),
        bookLanguage = source,
        strictLanguage = picked != null,
        onLanguageSelected = { picked = resolveSelectedDefinitionLanguage(current.language, it) },
        enabled = settings.dictionaryLookupEnabled,
        baseUrl = baseUrl,
        altLanguage = altLanguageFor(settings.dictionaryAltLanguage, source, locale.toLanguageTag()),
        onEnable = { scope.launch { container.appSettings.setDictionaryLookupEnabled(true) } },
        onOpenInDictionaryApp = { context.lookUpExternally(it, baseUrl); finish() },
        onOpenInBrowser = { term, site -> context.openDictionaryEntry(term, site); finish() },
        onDismiss = ::finish,
        onSelectText = { query = null },
        onOpenSelectionToolbar = { query = null },
        onLookupSuggestion = { suggestion, tag -> query = DefinitionQuery(suggestion, tag ?: source) },
        selectionActions = { SheetSelectionActionBar(actions, tint, settings.highlightPalette) },
        vocabularyAction = { definition, translation ->
            VocabularyLookupAction(container.vocabulary,
                VocabularyLookup(current.word, vocabularyLanguage(source), occurrence),
                settings.vocabularyAutoSave, definition, translation)
        },
    )
}
