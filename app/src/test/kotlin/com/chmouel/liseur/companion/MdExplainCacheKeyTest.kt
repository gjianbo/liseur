package com.chmouel.liseur.companion

import com.chmouel.liseur.data.settings.CompanionDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Pins what counts as the same question: the passage, the model and the answer
 * length. Anything else would hand the reader an answer to a question they did
 * not ask.
 */
class MdExplainCacheKeyTest {

    @Test
    fun theSameQuestionOnTheSameModelIsTheSameKey() {
        assertEquals(
            explainCacheKey("a passage", "model-a", CompanionDetail.NORMAL),
            explainCacheKey("  a passage  ", "model-a", CompanionDetail.NORMAL),
        )
    }

    @Test
    fun anotherPassageIsAnotherQuestion() {
        assertNotEquals(
            explainCacheKey("a passage", "model-a", CompanionDetail.NORMAL),
            explainCacheKey("another passage", "model-a", CompanionDetail.NORMAL),
        )
    }

    @Test
    fun anotherModelIsAnotherQuestion() {
        assertNotEquals(
            explainCacheKey("a passage", "model-a", CompanionDetail.NORMAL),
            explainCacheKey("a passage", "model-b", CompanionDetail.NORMAL),
        )
    }

    @Test
    fun aLongerAnswerIsAnotherQuestion() {
        assertNotEquals(
            explainCacheKey("a passage", "model-a", CompanionDetail.BRIEF),
            explainCacheKey("a passage", "model-a", CompanionDetail.DETAILED),
        )
    }

    @Test
    fun theSameEarlierPassagesAreTheSameQuestion() {
        val related = listOf(MdRelated(1, "The retry budget", "A retry budget is ..."))
        assertEquals(
            explainCacheKey("a passage", "model-a", CompanionDetail.NORMAL, related),
            explainCacheKey("a passage", "model-a", CompanionDetail.NORMAL, related),
        )
    }

    @Test
    fun differentEarlierPassagesAreAnotherQuestion() {
        val one = listOf(MdRelated(1, "The retry budget", "A retry budget is ..."))
        assertNotEquals(
            explainCacheKey("a passage", "model-a", CompanionDetail.NORMAL),
            explainCacheKey("a passage", "model-a", CompanionDetail.NORMAL, one),
        )
    }

    @Test
    fun theKeyIsStableAndShortEnoughForAColumn() {
        val key = explainCacheKey("a passage", "model-a", CompanionDetail.NORMAL)

        assertEquals(64, key.length)
        assertEquals(key, explainCacheKey("a passage", "model-a", CompanionDetail.NORMAL))
    }
}
