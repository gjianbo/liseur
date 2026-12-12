package com.chmouel.liseur.companion

import android.util.Log
import com.chmouel.liseur.data.settings.CompanionDetail
import com.chmouel.liseur.translate.TranslationError
import com.chmouel.liseur.translate.TranslationPrompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the Markdown explain sheet shows. */
sealed interface MdExplainView {
    /** No server or model is chosen for the reading companion yet. */
    data object Setup : MdExplainView

    data object Loading : MdExplainView

    /** The explanation, as plain prose in the document's own language. */
    data class Streaming(val text: String) : MdExplainView

    data class Done(val text: String) : MdExplainView

    data class Failed(val failure: CompanionFailure, val details: FailureDetails? = null) : MdExplainView
}

/** One explanation, kept whole while the reader retries it. */
data class MdExplainPanel(val selection: String, val view: MdExplainView)

/**
 * Explains a selected passage of a Markdown book.
 *
 * Unlike [CompanionLookups], which looks a name up in the chapters read so
 * far and answers with a cited profile or term, this asks one question
 * about one passage: the chapter it sits in travels as context, and the
 * answer is prose. There is no catalogue, no search round and no cache —
 * a document's chapter is cheap to send and an explanation is read once.
 */
class MdExplainer(
    private val scope: CoroutineScope,
    private val server: CompanionServer,
) {
    /** What to ask again on [retry], kept with the panel. */
    private data class Asked(val selection: String, val chapter: String, val text: String)

    private val _panel = MutableStateFlow<MdExplainPanel?>(null)
    val panel: StateFlow<MdExplainPanel?> = _panel.asStateFlow()

    private var job: Job? = null
    private var asked: Asked? = null
    @Volatile private var turn = 0

    /** Explains [selection] with [chapter]'s [text] as its context; [chapter] only labels the panel. */
    fun ask(selection: String, chapter: String, text: String) {
        val picked = selection.trim()
        if (picked.isEmpty()) return
        job?.cancel()
        asked = Asked(picked, chapter, text)
        _panel.value = MdExplainPanel(picked, MdExplainView.Loading)
        val current = ++turn
        job = scope.launch { explain(current, picked, chapter, text) }
    }

    fun retry() {
        val last = asked ?: return
        job?.cancel()
        _panel.value = MdExplainPanel(last.selection, MdExplainView.Loading)
        val current = ++turn
        job = scope.launch { explain(current, last.selection, last.chapter, last.text) }
    }

    fun close() {
        turn++
        job?.cancel()
        _panel.value = null
    }

    private fun show(current: Int, view: MdExplainView) {
        _panel.update { if (current == turn) it?.copy(view = view) else it }
    }

    private suspend fun explain(current: Int, selection: String, chapter: String, text: String) {
        var chosen: CompanionChoice? = null
        var requests = 0
        try {
            chosen = server.current()
            if (chosen == null) {
                show(current, MdExplainView.Setup)
                return
            }
            val detail = server.detail.firstOrNull() ?: CompanionDetail.NORMAL
            val reply = server.streamReply(
                chosen,
                MdExplainPrompt.messages(selection, text, detail),
                beforeRequest = { requests++ },
                onPartial = { partial ->
                    val clean = partial.trimStart()
                    if (clean.isNotEmpty() && listOf("<think>", "<thinking>").none { it.startsWith(clean, ignoreCase = true) }) {
                        // An opening reasoning tag can arrive several events before its closing tag.
                        runCatching { TranslationPrompt.withoutReasoning(clean) }.getOrNull()
                            ?.takeIf(String::isNotBlank)?.let { show(current, MdExplainView.Streaming(it)) }
                    }
                },
            )
            // A thinking model may leave its reasoning in front of the answer.
            val answer = TranslationPrompt.withoutReasoning(reply.trim()).trim()
            if (answer.isEmpty()) throw TranslationError.Empty()
            show(current, MdExplainView.Done(answer))
        } catch (e: CancellationException) {
            throw e
        } catch (e: TranslationError.NotSetUp) {
            show(current, MdExplainView.Setup)
        } catch (e: Exception) {
            Log.w(TAG, "Markdown explanation failed: ${e.javaClass.simpleName}")
            show(current, MdExplainView.Failed(CompanionError.failureOf(e), FailureDetails.of(e, chosen, requests)))
        }
    }

    private companion object {
        const val TAG = "MdExplainer"
    }
}
