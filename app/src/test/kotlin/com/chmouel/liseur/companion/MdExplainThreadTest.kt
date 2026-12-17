package com.chmouel.liseur.companion

import com.chmouel.liseur.data.settings.CompanionDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the shape of an explanation's conversation: the chapter travels once,
 * a follow-up carries what was already said, and the turns never stop
 * alternating.
 */
class MdExplainThreadTest {

    private val mOpening = MdExplainPrompt.followUpOpening("passage", CompanionDetail.NORMAL)

    private fun thread() = MdExplainThread().apply {
        start(mOpening)
        answered("the first answer")
    }

    @Test
    fun aFollowUpSendsTheFirstExchangeAndTheAsk() {
        val sent = thread().messages(MdFollowUp.PLAINER)

        assertEquals(mOpening, sent.take(2))
        assertEquals("assistant", sent[2].role)
        assertEquals("the first answer", sent[2].content)
        assertEquals("user", sent[3].role)
        assertEquals(MdFollowUp.PLAINER.instruction, sent[3].content)
        assertEquals(4, sent.size)
    }

    @Test
    fun theChapterIsNotSentAgain() {
        val related = listOf(MdRelated(1, "Retries", "earlier chapter context"))
        val first = MdExplainPrompt.messages("passage", "current chapter context", related = related)
        val sent = thread().messages(MdFollowUp.SHORTER)

        assertTrue(first.last().content.contains("current chapter context"))
        assertTrue(first.last().content.contains("earlier chapter context"))
        assertFalse(sent.any { it.content.contains("current chapter context") })
        assertFalse(sent.any { it.content.contains("earlier chapter context") })
        assertTrue(sent[1].content.contains("<selection>\npassage\n</selection>"))
    }

    @Test
    fun theNewestAnswerIsWhatTheNextFollowUpRewrites() {
        val thread = thread()
        thread.followed(MdFollowUp.EXAMPLE, "an example")

        // "shorter" cuts what was said last, not the answer the example illustrates.
        assertEquals("an example", thread.previous)
        assertEquals("an example", thread.messages(MdFollowUp.SHORTER)[4].content)
    }

    @Test
    fun rewritingKeepsEarlierAnswersAndTheLatestQuestion() {
        val first = MdExplainBlock("first answer")
        val panel = MdExplainPanel("passage", listOf(first, MdExplainBlock("long answer", "why?")))
        val rewritten = panel.beginFollowUp("", replaces = true).replacingLast("short answer", MdExplainView.Idle)
        assertEquals(listOf(first, MdExplainBlock("short answer", "why?")), rewritten.blocks)
    }

    @Test
    fun rolesAlternateThroughout() {
        val thread = thread()
        thread.followed(MdFollowUp.PLAINER, "plainer answer")
        thread.followed(MdFollowUp.EXAMPLE, "an example")

        val roles = thread.messages(MdFollowUp.SHORTER).map { it.role }
        // No two roles alike in a row after the system turn, which is what a
        // chat endpoint expects: the answer and the ask never swap places.
        assertEquals(
            listOf("system", "user", "assistant", "user", "assistant", "user", "assistant", "user"),
            roles,
        )
    }

    @Test
    fun theOldestTurnIsDroppedFirst() {
        val thread = thread()
        repeat(MdExplainThread.MAX_TURNS + 1) { index ->
            thread.followed(MdFollowUp.PLAINER, "answer $index")
        }

        val sent = thread.messages(MdFollowUp.SHORTER)
        // The oldest turn fell out of the window; the newest is still there, and
        // the conversation is bounded however long the reader keeps asking.
        assertFalse(sent.any { it.content == "answer 0" })
        assertTrue(sent.any { it.content == "answer 4" })
        assertEquals(2 + 1 + MdExplainThread.MAX_TURNS * 2 + 1, sent.size)
    }

    @Test
    fun startingAgainForgetsTheConversation() {
        val thread = thread()
        thread.followed(MdFollowUp.EXAMPLE, "an example")
        thread.start(mOpening)
        thread.answered("a new answer")

        val sent = thread.messages(MdFollowUp.PLAINER)
        assertEquals(4, sent.size)
        assertEquals("a new answer", sent[2].content)
    }

    @Test
    fun aQuestionInTheReadersOwnWordsIsTheNextTurn() {
        val thread = thread()
        val asked = "why does this need a lock?"

        val sent = thread.messages(asked)

        assertEquals(asked, sent.last().content)
        assertEquals("user", sent.last().role)
        // The chapter was already sent by the first turn, so it is not here again.
        assertFalse(sent.last().content.contains("<document>"))
    }

    @Test
    fun aTypedQuestionKeepsWhatItAnswered() {
        val thread = thread()
        thread.followed("why does this need a lock?", "because two writers share it")
        thread.followed("and on the second writer?", "it waits")

        val sent = thread.messages("what about the third?")

        // Both questions travel with their answers, in order, as a chat expects.
        assertTrue(sent.any { it.content == "why does this need a lock?" })
        assertTrue(sent.any { it.content == "because two writers share it" })
        assertTrue(sent.any { it.content == "and on the second writer?" })
    }
}
