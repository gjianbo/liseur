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

    /** A request is running; [MdExplainPanel.blocks] grows as the answer arrives. */
    data object Working : MdExplainView

    /** Nothing is running: what [MdExplainPanel.blocks] holds is the whole answer. */
    data object Idle : MdExplainView

    data class Failed(val failure: CompanionFailure, val details: FailureDetails? = null) : MdExplainView
}

/**
 * One explanation and whatever joined it.
 *
 * [blocks] is the answer first, then every follow-up that added to it instead of
 * rewriting it: "plainer" and "shorter" replace the block they rewrite, "example"
 * appends one. The last block is the one being written while [view] is
 * [MdExplainView.Working].
 */
data class MdExplainPanel(
    val selection: String,
    val blocks: List<String> = emptyList(),
    val view: MdExplainView = MdExplainView.Working,
) {
    /** The answer itself, which is what a follow-up rewrites. */
    val answer: String get() = blocks.firstOrNull().orEmpty()

    /** True while a request runs, so the sheet can hold its buttons. */
    val busy: Boolean get() = view == MdExplainView.Working
}

/**
 * What a partially streamed answer shows, or null when it shows nothing yet.
 *
 * A thinking model's opening tag can arrive several events before its closing
 * one, and printing it would flash the reasoning before the answer.
 */
internal fun explainPartial(partial: String): String? {
    val clean = partial.trimStart()
    if (clean.isEmpty()) return null
    if (listOf("<think>", "<thinking>").any { it.startsWith(clean, ignoreCase = true) }) return null
    return runCatching { TranslationPrompt.withoutReasoning(clean) }.getOrNull()?.takeIf(String::isNotBlank)
}

/**
 * The turns of one explanation: the first exchange, then the follow-ups.
 *
 * Kept apart from [MdExplainer] because the shape of the messages is the part
 * that has to be right. A follow-up that resent the chapter would cost as much
 * as the first question, and messages that stop alternating (user, assistant,
 * user) are refused outright by most servers.
 */
internal class MdExplainThread {

    private var first: List<ChatMessage> = emptyList()
    private var answer: String = ""
    private var turns: List<Pair<String, String>> = emptyList()

    /** Whether there is an exchange to follow up on. */
    val started: Boolean get() = first.isNotEmpty()

    /** What a follow-up acts on: the newest answer, which is the last thing said. */
    val previous: String get() = turns.lastOrNull()?.second ?: answer

    /** Begins a new explanation; the previous conversation is forgotten. */
    fun start(questions: List<ChatMessage>) {
        first = questions
        answer = ""
        turns = emptyList()
    }

    /** Records the answer to the first question. */
    fun answered(text: String) {
        answer = text
    }

    /** The turns a follow-up sends: the first exchange, then the ones since. */
    fun messages(kind: MdFollowUp): List<ChatMessage> =
        first + history() + MdExplainPrompt.followUp(kind)

    /** Records a follow-up and what it answered, dropping the oldest turn first. */
    fun followed(kind: MdFollowUp, text: String) {
        turns = (turns + (kind.instruction to text)).takeLast(MAX_TURNS)
    }

    private fun history(): List<ChatMessage> = buildList {
        if (answer.isNotBlank()) add(ChatMessage("assistant", answer))
        turns.forEach { (instruction, replied) ->
            add(ChatMessage("user", instruction))
            add(ChatMessage("assistant", replied))
        }
    }

    companion object {
        /**
         * Follow-ups kept in the conversation. An explanation is a question about
         * one passage, not a chat: beyond a few rewrites the chapter context has
         * been squeezed out of the window and the turns only cost tokens.
         */
        const val MAX_TURNS = 4
    }
}

/**
 * Explains a selected passage of a Markdown book, and keeps answering.
 *
 * Unlike [CompanionLookups], which looks a name up in the chapters read so
 * far and answers with a cited profile or term, this asks one question
 * about one passage: the chapter it sits in travels as context, and the
 * answer is prose. There is no catalogue and no search round.
 *
 * The chapter is sent once. A follow-up travels as the previous answer plus
 * one instruction, so asking "plainer?" costs a turn rather than a second
 * request with the whole chapter in it.
 */
class MdExplainer(
    private val scope: CoroutineScope,
    private val server: CompanionServer,
) {
    private val _panel = MutableStateFlow<MdExplainPanel?>(null)
    val panel: StateFlow<MdExplainPanel?> = _panel.asStateFlow()

    private var job: Job? = null
    @Volatile private var turn = 0

    /** The passage and its chapter, kept so [retry] can ask the first question again. */
    private var asked: Pair<String, String>? = null

    /** The conversation: the chapter is sent by its first turn, never again. */
    private val thread = MdExplainThread()

    /** What [retry] asks again: null for the first question, else the follow-up. */
    private var lastKind: MdFollowUp? = null

    /** The blocks to put back if the request in flight fails. */
    private var before: List<String> = emptyList()

    /** Explains [selection] with the chapter [document] as its context. */
    fun ask(selection: String, document: String) {
        val picked = selection.trim()
        if (picked.isEmpty()) return
        job?.cancel()
        asked = picked to document
        lastKind = null
        before = emptyList()
        _panel.value = MdExplainPanel(picked, blocks = listOf(""), view = MdExplainView.Working)
        val current = ++turn
        job = scope.launch { askFirst(current, picked, document) }
    }

    /** Continues the conversation: rewrites the answer, or adds to it. */
    fun followUp(kind: MdFollowUp) {
        val panel = _panel.value ?: return
        if (!thread.started || panel.busy) return
        val previous = thread.previous
        if (previous.isBlank()) return
        job?.cancel()
        lastKind = kind
        before = panel.blocks
        // An empty block is opened at the end and filled as the answer streams:
        // replacing drops the old answer, appending keeps it above the new one.
        val base = if (kind.replaces) emptyList() else panel.blocks
        _panel.value = panel.copy(blocks = base + "", view = MdExplainView.Working)
        val current = ++turn
        job = scope.launch { askFollowUp(current, kind, previous) }
    }

    fun retry() {
        val kind = lastKind
        if (kind != null) {
            followUp(kind)
            return
        }
        val (selection, document) = asked ?: return
        job?.cancel()
        before = emptyList()
        _panel.value = MdExplainPanel(selection, blocks = listOf(""), view = MdExplainView.Working)
        val current = ++turn
        job = scope.launch { askFirst(current, selection, document) }
    }

    fun close() {
        turn++
        job?.cancel()
        _panel.value = null
    }

    private suspend fun askFirst(current: Int, selection: String, document: String) {
        var chosen: CompanionChoice? = null
        var requests = 0
        try {
            chosen = server.current()
            if (chosen == null) {
                show(current, MdExplainView.Setup)
                return
            }
            val detail = server.detail.firstOrNull() ?: CompanionDetail.NORMAL
            val questions = MdExplainPrompt.messages(selection, document, detail)
            thread.start(questions)
            val reply = server.streamReply(
                chosen,
                questions,
                beforeRequest = { requests++ },
                onPartial = { partial -> stream(current, partial) },
            )
            val answer = cleaned(reply)
            thread.answered(answer)
            settle(current, answer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TranslationError.NotSetUp) {
            show(current, MdExplainView.Setup)
        } catch (e: Exception) {
            failed(current, e, chosen, requests, restore = emptyList())
        }
    }

    private suspend fun askFollowUp(current: Int, kind: MdFollowUp, previous: String) {
        var chosen: CompanionChoice? = null
        var requests = 0
        try {
            chosen = server.current()
            if (chosen == null) {
                show(current, MdExplainView.Setup)
                return
            }
            val reply = server.streamReply(
                chosen,
                thread.messages(kind),
                beforeRequest = { requests++ },
                onPartial = { partial -> stream(current, partial) },
            )
            val answer = cleaned(reply)
            thread.followed(kind, answer)
            settle(current, answer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TranslationError.NotSetUp) {
            show(current, MdExplainView.Setup)
        } catch (e: Exception) {
            // The answer being rewritten stays on screen: losing it would make a
            // failed "plainer?" worse than not asking.
            failed(current, e, chosen, requests, restore = before)
        }
    }

    /** The reply as prose, with a thinking model's reasoning stripped off its front. */
    private fun cleaned(reply: String): String {
        val answer = TranslationPrompt.withoutReasoning(reply.trim()).trim()
        if (answer.isEmpty()) throw TranslationError.Empty()
        return answer
    }

    private fun stream(current: Int, partial: String) {
        val shown = explainPartial(partial) ?: return
        _panel.update { panel ->
            if (current != turn || panel == null) {
                panel
            } else {
                panel.copy(blocks = panel.blocks.dropLast(1) + shown, view = MdExplainView.Working)
            }
        }
    }

    private fun settle(current: Int, answer: String) {
        _panel.update { panel ->
            if (current != turn || panel == null) {
                panel
            } else {
                panel.copy(blocks = panel.blocks.dropLast(1) + answer, view = MdExplainView.Idle)
            }
        }
    }

    private fun failed(
        current: Int,
        error: Exception,
        chosen: CompanionChoice?,
        requests: Int,
        restore: List<String>,
    ) {
        Log.w(TAG, "Markdown explanation failed: ${error.javaClass.simpleName}")
        val failure = CompanionError.failureOf(error)
        _panel.update { panel ->
            if (current != turn || panel == null) {
                panel
            } else {
                panel.copy(
                    blocks = restore,
                    view = MdExplainView.Failed(failure, FailureDetails.of(error, chosen, requests)),
                )
            }
        }
    }

    private fun show(current: Int, view: MdExplainView) {
        _panel.update { if (current == turn) it?.copy(view = view) else it }
    }

    private companion object {
        const val TAG = "MdExplainer"
    }
}
