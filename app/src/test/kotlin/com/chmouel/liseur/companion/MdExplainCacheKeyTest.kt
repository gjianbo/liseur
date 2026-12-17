package com.chmouel.liseur.companion

import com.chmouel.liseur.data.settings.CompanionDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MdExplainCacheKeyTest {
    private val mChoice = CompanionChoice("server-a", "https://a.example/v1", "model-a", "https://a.example", 0)

    private fun key(
        selection: String = "a passage",
        document: String = "chapter context",
        detail: CompanionDetail = CompanionDetail.NORMAL,
        related: List<MdRelated> = emptyList(),
        choice: CompanionChoice = mChoice,
    ) = explainCacheKey(choice, MdExplainPrompt.messages(selection, document, detail, related))

    @Test
    fun theSameRequestHasAStableKey() {
        assertEquals(64, key().length)
        assertEquals(key(), key(selection = "  a passage  "))
    }

    @Test
    fun aChangedPromptDoesNotReuseAnAnswer() {
        assertNotEquals(key(), key(selection = "another passage"))
        assertNotEquals(key(), key(document = "edited chapter context"))
        assertNotEquals(key(), key(detail = CompanionDetail.DETAILED))
        assertNotEquals(key(), key(related = listOf(MdRelated(1, "Retries", "A retry budget is ..."))))
    }

    @Test
    fun theSameModelIdOnAnotherServerDoesNotReuseAnAnswer() {
        assertNotEquals(key(), key(choice = mChoice.copy(url = "https://b.example/v1")))
        assertNotEquals(key(), key(choice = mChoice.copy(model = "model-b")))
    }
}
