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

/**
 * Recaps one chapter of a Markdown book, on demand.
 *
 * The companion's own recaps are queued and stored; this is the reader asking
 * "what did that chapter say" and reading the answer once, so there is no
 * queue, no ticket and nothing saved. [MdExplainPanel] is reused for the
 * answer: a recap is one block of prose, which is what the panel already is.
 */
class MdRecap(
    private val scope: CoroutineScope,
    private val server: CompanionServer,
) {
    private val _panel = MutableStateFlow<MdExplainPanel?>(null)
    val panel: StateFlow<MdExplainPanel?> = _panel.asStateFlow()

    private var job: Job? = null
    @Volatile private var turn = 0

    /** The chapter last asked about, so [retry] can ask again. */
    private var asked: Pair<String?, String>? = null

    /**
     * Recaps [text], titled [title], which only labels the panel.
     *
     * False when there is nothing to recap, so the reader is not shown a sheet
     * that would wait forever: a chapter of links alone has no prose to summarise.
     */
    fun ask(title: String?, text: String): Boolean {
        if (text.isBlank()) return false
        job?.cancel()
        asked = title to text
        _panel.value = MdExplainPanel(title.orEmpty(), blocks = listOf(""), view = MdExplainView.Working)
        val current = ++turn
        job = scope.launch { recap(current, title, text) }
        return true
    }

    fun retry() {
        val (title, text) = asked ?: return
        ask(title, text)
    }

    fun close() {
        turn++
        job?.cancel()
        _panel.value = null
    }

    private suspend fun recap(current: Int, title: String?, text: String) {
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
                MdRecapPrompt.messages(title, text, detail),
                beforeRequest = { requests++ },
                onPartial = { partial ->
                    explainPartial(partial)?.let { shown ->
                        _panel.update { panel ->
                            if (current != turn || panel == null) {
                                panel
                            } else {
                                panel.copy(blocks = listOf(shown), view = MdExplainView.Working)
                            }
                        }
                    }
                },
            )
            val answer = TranslationPrompt.withoutReasoning(reply.trim()).trim()
            if (answer.isEmpty()) throw TranslationError.Empty()
            _panel.update { panel ->
                if (current != turn || panel == null) panel else panel.copy(blocks = listOf(answer), view = MdExplainView.Idle)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TranslationError.NotSetUp) {
            show(current, MdExplainView.Setup)
        } catch (e: Exception) {
            Log.w(TAG, "Markdown recap failed: ${e.javaClass.simpleName}")
            val failure = CompanionError.failureOf(e)
            _panel.update { panel ->
                if (current != turn || panel == null) {
                    panel
                } else {
                    panel.copy(
                        blocks = emptyList(),
                        view = MdExplainView.Failed(failure, FailureDetails.of(e, chosen, requests)),
                    )
                }
            }
        }
    }

    private fun show(current: Int, view: MdExplainView) {
        _panel.update { if (current == turn) it?.copy(view = view) else it }
    }

    private companion object {
        const val TAG = "MdRecap"
    }
}
