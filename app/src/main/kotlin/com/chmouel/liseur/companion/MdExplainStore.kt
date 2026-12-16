package com.chmouel.liseur.companion

import com.chmouel.liseur.data.settings.CompanionDetail
import java.security.MessageDigest

/**
 * Where an answer that was already paid for is kept.
 *
 * The explainer asks this before it sends anything, so a passage explained
 * once is not explained again — the expensive request is the whole chapter,
 * and the reader who reopens the same sentence is asking the same question.
 * Nothing here knows about Room: `MdExplainAnswers` implements it over
 * `mdbooks.db`, and a test can implement it over a map.
 */
interface MdExplainStore {

    /** The answer saved under [key], or null when this passage was never asked about. */
    suspend fun answer(bookId: String, chapterId: String, key: String): String?

    /** Keeps [answer] for [selection] under [key]. */
    suspend fun save(bookId: String, chapterId: String, key: String, selection: String, answer: String)
}

/**
 * What an answer is the answer to: this passage, at this length, from this model,
 * with these earlier passages sent along.
 *
 * The related passages are part of the question: the same words asked before the
 * index was ready and after it are not the same request, and the weaker answer
 * must not stand in for the one with the context. Hashed rather than stored as
 * text because the passage can be a paragraph and it is only ever compared.
 */
internal fun explainCacheKey(
    selection: String,
    model: String,
    detail: CompanionDetail,
    related: List<MdRelated> = emptyList(),
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val context = related.joinToString("\u0001") { "${it.chapter}\u0002${it.title}\u0002${it.text}" }
    val bytes = digest.digest(
        "${detail.name}\u0000$model\u0000${selection.trim()}\u0000$context".toByteArray(Charsets.UTF_8),
    )
    return bytes.joinToString("") { "%02x".format(it) }
}
