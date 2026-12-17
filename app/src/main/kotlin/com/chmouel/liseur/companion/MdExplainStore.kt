package com.chmouel.liseur.companion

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

/** Hashes the provider, model and opening messages. */
internal fun explainCacheKey(choice: CompanionChoice, messages: List<ChatMessage>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun add(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        digest.update("${bytes.size}:".toByteArray(Charsets.US_ASCII))
        digest.update(bytes)
    }
    listOf(choice.service, choice.serverId, choice.url, choice.model).forEach(::add)
    messages.forEach {
        add(it.role)
        add(it.content)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
