package com.chmouel.liseur.companion

import android.util.Log
import com.chmouel.liseur.data.settings.CompanionDetail
import com.chmouel.liseur.translate.TranslationError
import com.chmouel.liseur.translate.TranslationPrompt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    val blocks: List<MdExplainBlock> = emptyList(),
    val view: MdExplainView = MdExplainView.Working,
) {
    /** The first visible answer. */
    val answer: String get() = blocks.firstOrNull()?.text.orEmpty()

    /** True while a request runs, so the sheet can hold its buttons. */
    val busy: Boolean get() = view == MdExplainView.Working

    internal fun beginFollowUp(question: String, replaces: Boolean): MdExplainPanel {
        val next = if (replaces) {
            blocks.dropLast(1) + MdExplainBlock("", blocks.lastOrNull()?.question.orEmpty())
        } else {
            blocks + MdExplainBlock("", question)
        }
        return copy(blocks = next, view = MdExplainView.Working)
    }

    /** The block being written, set to [text]: streaming into it, or settling it. */
    fun replacingLast(text: String, view: MdExplainView = this.view): MdExplainPanel {
        val tail = (blocks.lastOrNull() ?: MdExplainBlock("")).copy(text = text)
        return copy(blocks = blocks.dropLast(1) + tail, view = view)
    }
}

/**
 * One block of an answer, and the question it answers.
 *
 * [question] is blank for the answer to the selected passage, which the sheet
 * already shows above it, and for the three chips, whose labels say what they
 * asked. A question the reader typed is shown, because an answer with nothing
 * above it reads as if it answered the passage.
 */
data class MdExplainBlock(val text: String, val question: String = "")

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
        messages(kind.instruction)

    /** The turns any ask sends, whether a chip or a question the reader typed. */
    fun messages(instruction: String): List<ChatMessage> =
        first + history() + ChatMessage("user", instruction)

    /** Records a follow-up and what it answered, dropping the oldest turn first. */
    fun followed(kind: MdFollowUp, text: String) {
        followed(kind.instruction, text)
    }

    /** Records any ask and what it answered, dropping the oldest turn first. */
    fun followed(instruction: String, text: String) {
        turns = (turns + (instruction to text)).takeLast(MAX_TURNS)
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
        const val MAX_TURNS = 8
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
 * Only the first request includes chapter context. Follow-ups carry the selection and recent exchanges.
 */
class MdExplainer(
    private val scope: CoroutineScope,
    private val server: CompanionServer,
    /** The book these passages belong to, which is how an answer is found again. */
    private val bookId: String = "",
    /** Where answers already paid for are kept; null asks the model every time. */
    private val store: MdExplainStore? = null,
) {
    private val _panel = MutableStateFlow<MdExplainPanel?>(null)
    val panel: StateFlow<MdExplainPanel?> = _panel.asStateFlow()

    private var job: Job? = null
    @Volatile private var turn = 0

    /** The passage and its chapter, kept so [retry] can ask the first question again. */
    private var asked: MdAsked? = null

    /** The conversation: the chapter is sent by its first turn, never again. */
    private val thread = MdExplainThread()
    private var mThreadChoice: CompanionChoice? = null

    /** What [retry] asks again: null for the first question, else the last ask. */
    private var lastAsk: MdAsk? = null

    /** The blocks to put back if the request in flight fails. */
    private var before: List<MdExplainBlock> = emptyList()

    /** Explains [selection] with the chapter [document] as its context. */
    fun ask(
        selection: String,
        document: String,
        chapterId: String = "",
        /** Passages of earlier chapters that bear on the selection; empty when none matched. */
        related: List<MdRelated> = emptyList(),
    ) {
        val picked = selection.trim()
        if (picked.isEmpty()) return
        job?.cancel()
        mThreadChoice = null
        val question = MdAsked(picked, document, chapterId, related)
        asked = question
        lastAsk = null
        before = emptyList()
        _panel.value = MdExplainPanel(picked, blocks = listOf(MdExplainBlock("")), view = MdExplainView.Working)
        val current = ++turn
        job = scope.launch { askFirst(current, question) }
    }

    /** Continues the conversation: rewrites the answer, or adds to it. */
    fun followUp(kind: MdFollowUp) {
        send(MdAsk(kind.instruction, question = "", replaces = kind.replaces))
    }

    /**
     * Asks the reader's own question about the passage, and adds the answer below.
     *
     * The question is a turn of the same conversation, so the chapter the first
     * answer was given stays in context and is not sent again. It appends rather
     * than replaces: the answer it joins is what the reader was reading when the
     * question came to them.
     */
    fun askQuestion(question: String) {
        val text = question.trim()
        if (text.isEmpty()) return
        send(MdAsk(text, question = text, replaces = false))
    }

    /** Sends one ask over the conversation that is already open. */
    private fun send(ask: MdAsk) {
        val panel = _panel.value ?: return
        val choice = mThreadChoice ?: return
        if (panel.busy) return
        val previous = thread.previous
        if (previous.isBlank()) return
        job?.cancel()
        lastAsk = ask
        before = panel.blocks
        _panel.value = panel.beginFollowUp(ask.question, ask.replaces)
        val current = ++turn
        job = scope.launch { askFollowUp(current, choice, ask.instruction) }
    }

    fun retry() {
        val ask = lastAsk
        if (ask != null) {
            send(ask)
            return
        }
        val question = asked ?: return
        job?.cancel()
        before = emptyList()
        _panel.value = MdExplainPanel(
            question.selection,
            blocks = listOf(MdExplainBlock("")),
            view = MdExplainView.Working,
        )
        val current = ++turn
        job = scope.launch { askFirst(current, question) }
    }

    fun close() {
        turn++
        job?.cancel()
        mThreadChoice = null
        _panel.value = null
    }

    private suspend fun askFirst(current: Int, question: MdAsked) {
        var chosen: CompanionChoice? = null
        var requests = 0
        try {
            chosen = server.current()
            if (chosen == null) {
                show(current, MdExplainView.Setup)
                return
            }
            val detail = server.detail.firstOrNull() ?: CompanionDetail.NORMAL
            val questions = MdExplainPrompt.messages(
                question.selection,
                question.document,
                detail,
                question.related,
            )
            val key = explainCacheKey(chosen, questions)
            // A cache that cannot answer is not a failure: the request below is
            // what the reader asked for, and a database problem must not stand
            // between them and the answer.
            val kept = runCatching { store?.answer(bookId, question.chapterId, key) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
            currentCoroutineContext().ensureActive()
            if (current != turn) return
            thread.start(MdExplainPrompt.followUpOpening(question.selection, detail))
            if (kept != null) {
                // Asking again is asking what was already answered: the chapter
                // stays where it was, and the follow-ups continue from it.
                thread.answered(kept)
                mThreadChoice = chosen
                settle(current, kept)
                return
            }
            val reply = server.streamReply(
                chosen,
                questions,
                beforeRequest = { requests++ },
                onPartial = { partial -> stream(current, partial) },
                noThinking = true,
            )
            val answer = cleaned(reply)
            currentCoroutineContext().ensureActive()
            if (current != turn) return
            thread.answered(answer)
            mThreadChoice = chosen
            settle(current, answer)
            // Kept after the answer is on screen, and never allowed to fail it:
            // the reader has their explanation either way.
            runCatching { store?.save(bookId, question.chapterId, key, question.selection, answer) }
                .onFailure { if (it is CancellationException) throw it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TranslationError.NotSetUp) {
            show(current, MdExplainView.Setup)
        } catch (e: Exception) {
            failed(current, e, chosen, requests, restore = emptyList())
        }
    }

    private suspend fun askFollowUp(current: Int, chosen: CompanionChoice, instruction: String) {
        var requests = 0
        try {
            val reply = server.streamReply(
                chosen,
                thread.messages(instruction),
                beforeRequest = { requests++ },
                onPartial = { partial -> stream(current, partial) },
                noThinking = true,
            )
            val answer = cleaned(reply)
            currentCoroutineContext().ensureActive()
            if (current != turn) return
            thread.followed(instruction, answer)
            settle(current, answer)
        } catch (e: CancellationException) {
            throw e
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
        _panel.update { panel -> if (current == turn && panel != null) panel.replacingLast(shown) else panel }
    }

    private fun settle(current: Int, answer: String) {
        _panel.update { panel ->
            if (current == turn && panel != null) panel.replacingLast(answer, MdExplainView.Idle) else panel
        }
    }

    private fun failed(
        current: Int,
        error: Exception,
        chosen: CompanionChoice?,
        requests: Int,
        restore: List<MdExplainBlock>,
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

/**
 * One ask over an open conversation: what to send, the question to show above
 * its answer, and whether it rewrites the block on screen or joins it.
 */
private data class MdAsk(val instruction: String, val question: String, val replaces: Boolean)

/** The first question: the passage, its chapter, the chapter's id, and any earlier passage. */
private data class MdAsked(
    val selection: String,
    val document: String,
    val chapterId: String,
    val related: List<MdRelated>,
)
