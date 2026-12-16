package com.chmouel.liseur.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins what the index finds: a term defined chapters earlier comes back, the
 * chapter being read does not, and a book written without spaces between
 * words is still searchable.
 */
class MdContextIndexTest {

    private val raft = MdContextChapter(
        number = 1,
        title = "Consensus",
        markdown = "# Raft, briefly\n\n" +
            "Raft is a consensus algorithm in which a leader replicates an append-only log to its followers.\n\n" +
            "## Elections\n\nA follower that hears nothing from the leader starts an election and asks for votes.\n",
    )

    private val harness = MdContextChapter(
        number = 2,
        title = "Harness",
        markdown = "# Harness\n\nThe harness wraps every tool call in a retry budget and a timeout.\n\n" +
            "```kotlin\nval budget = RetryBudget(tries = 3, backoff = 200.milliseconds)\n```\n",
    )

    private val retries = MdContextChapter(
        number = 3,
        title = "Retries",
        markdown = "# Retries\n\nA retry budget is how many times one call may be sent again before it is given up.\n",
    )

    private val index = MdContextIndex.of(listOf(raft, harness, retries))

    @Test
    fun aTermDefinedChaptersEarlierComesBack() {
        val found = index.related("the leader keeps the append-only log", beforeChapter = 3)

        assertTrue(found.isNotEmpty())
        assertEquals(1, found.first().chapter)
        assertTrue(found.first().text.contains("append-only log"))
    }

    @Test
    fun theChapterBeingReadIsNotSentAgain() {
        // It is already the document; sending it twice would spend the window.
        assertEquals(emptyList<MdRelated>(), index.related("append-only log", beforeChapter = 1))
    }

    @Test
    fun aCodeBlockIsAPassageOfItsOwn() {
        val found = index.related("RetryBudget(tries", beforeChapter = 3)

        assertTrue(found.any { it.text.contains("RetryBudget") })
    }

    @Test
    fun whatNothingMatchesSendsNothing() {
        assertEquals(emptyList<MdRelated>(), index.related("π and the orbital period", beforeChapter = 3))
    }

    @Test
    fun theAnswerIsBoundedByCountAndLength() {
        val found = index.related("log leader election votes", beforeChapter = 3, limit = 1)

        assertTrue(found.size <= 1)
        val tight = index.related("log leader election votes", beforeChapter = 3, budget = 30)
        assertTrue(tight.sumOf { it.text.length } <= 30)
    }

    @Test
    fun passagesComeBackInReadingOrder() {
        val found = index.related("log leader retry budget timeout", beforeChapter = 3)

        assertEquals(found.map { it.chapter }.sorted(), found.map { it.chapter })
    }

    @Test
    fun aBookWrittenWithoutSpacesIsStillSearchable() {
        val chinese = listOf(
            MdContextChapter(
                number = 1,
                title = "状态机",
                markdown = "## 状态机\n\n状态机在每一轮把日志复制到多数节点，然后才提交这一条记录。\n",
            ),
            MdContextChapter(number = 2, title = "工具", markdown = "## 工具\n\n工具调用会被包装成一次可重试的请求。\n"),
        )
        val found = MdContextIndex.of(chinese).related("日志复制到多数节点", beforeChapter = 2)

        assertTrue(found.isNotEmpty())
        assertEquals(1, found.first().chapter)
    }
}
