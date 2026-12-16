package com.chmouel.liseur.companion

import kotlin.math.ln

/** A chapter as the index reads it: its place in the book, its title and its source. */
data class MdContextChapter(val number: Int, val title: String, val markdown: String)

/**
 * Where a technical book already said what the reader is asking about.
 *
 * A chapter of prose is enough context for "what does this sentence mean", but
 * a technical book defines its terms three chapters early and reuses them
 * afterwards: without those earlier passages the model answers from general
 * knowledge and quietly contradicts the book. The index keeps the passages that
 * carry definitions and examples — a heading with what follows it, and a code
 * block — and hands back the few that share words with the passage being read.
 *
 * No database, no Android, no network: this is text in, ranked text out, so it
 * can be tested as what it is (`MdContextIndexTest`).
 */
class MdContextIndex private constructor(private val entries: List<Entry>) {

    /**
     * One passage worth sending beside the chapter: a heading with the prose
     * under it, or a fenced code block, with the words it can be found by.
     */
    class Entry internal constructor(
        val chapter: Int,
        val title: String,
        val text: String,
        /** How often each term occurs here. */
        internal val terms: Map<String, Int>,
        /** The terms of the heading, which weigh more than the prose below it. */
        internal val headingTerms: Set<String>,
    )

    /** How many entries there are, for tests and for logs. */
    val size: Int get() = entries.size

    /**
     * The passages of the chapters before [beforeChapter] that share the most
     * words with [selection], at most [limit] of them and never more than
     * [budget] characters in total.
     *
     * The asking chapter is left out on purpose: it travels as the document, and
     * sending it twice would only spend the window on text the model already has.
     */
    fun related(
        selection: String,
        beforeChapter: Int,
        limit: Int = DEFAULT_LIMIT,
        budget: Int = DEFAULT_BUDGET,
    ): List<MdRelated> {
        val wanted = terms(selection).take(MAX_QUERY_TERMS)
        if (wanted.isEmpty() || entries.isEmpty()) return emptyList()
        val before = entries.filter { it.chapter < beforeChapter }
        if (before.isEmpty()) return emptyList()
        val weighted = wanted.mapNotNull { term ->
            val seen = before.count { it.terms.containsKey(term) }
            if (seen == 0) null else term to ln(1.0 + before.size.toDouble() / seen)
        }
        if (weighted.isEmpty()) return emptyList()
        val ranked = before
            .map { entry -> entry to score(entry, weighted) }
            .filter { (_, scored) -> scored > 0.0 }
            .sortedByDescending { (_, scored) -> scored }
        val picked = mutableListOf<MdRelated>()
        var used = 0
        for ((entry, _) in ranked) {
            if (picked.size >= limit) break
            if (used + entry.text.length > budget) continue
            picked += MdRelated(entry.chapter, entry.title, entry.text)
            used += entry.text.length
        }
        return picked.sortedBy { it.chapter }
    }

    private fun score(entry: Entry, weighted: List<Pair<String, Double>>): Double =
        weighted.sumOf { (term, weight) ->
            val count = entry.terms[term] ?: return@sumOf 0.0
            val inHeading = if (term in entry.headingTerms) HEADING_WEIGHT else 1.0
            weight * inHeading * (1.0 + ln(count.toDouble()))
        }

    companion object {

        /** Passages sent at most, whatever else scores. */
        const val DEFAULT_LIMIT = 3

        /** Characters of earlier chapters sent at most, all of them together. */
        const val DEFAULT_BUDGET = 6_000

        /** Characters one entry may hold; enough for a definition or a snippet. */
        const val MAX_ENTRY = 700

        /** Characters one code block may hold. */
        const val MAX_CODE = 600

        /** Distinct words of the selection used to look for it. */
        const val MAX_QUERY_TERMS = 60

        /** Shortest entry worth sending: shorter ones say nothing on their own. */
        const val MIN_ENTRY = 20

        private const val HEADING_WEIGHT = 3.0

        /** Terms this short are everywhere and would match every chapter. */
        private const val MIN_TERM = 3

        private val HEADING = Regex("^#{1,6}\\s+(.+?)\\s*$")
        private val FENCE = Regex("^(`{3,}|~{3,})\\s*([^\\s`]*)")

        /** Words that carry no meaning on their own in any chapter of any book. */
        private val STOPWORDS = setOf(
            "the", "and", "for", "with", "that", "this", "these", "those", "from",
            "into", "are", "was", "were", "has", "have", "had", "not", "but", "you",
            "your", "can", "will", "would", "should", "then", "than", "when", "what",
            "which", "while", "there", "their", "them", "they", "它", "这个", "那个",
            "可以", "如果", "因为", "所以", "就是", "一个", "我们", "你们",
        )

        /** Reads every chapter of a book once, on the IO thread that loaded it. */
        fun of(chapters: List<MdContextChapter>): MdContextIndex =
            MdContextIndex(chapters.sortedBy { it.number }.flatMap { extract(it) })

        /**
         * The words [text] can be looked up by.
         *
         * Latin words are runs of letters and digits; languages written without
         * spaces contribute overlapping character pairs, which is what makes a
         * Chinese heading match a Chinese sentence.
         */
        internal fun terms(text: String): List<String> {
            val found = LinkedHashSet<String>()
            val lower = text.lowercase()
            val latin = StringBuilder()
            val run = StringBuilder()
            fun flushLatin() {
                val word = latin.toString()
                latin.setLength(0)
                if (word.length >= MIN_TERM && word !in STOPWORDS) found += word
            }
            fun flushRun() {
                val chars = run.toString()
                run.setLength(0)
                if (chars.length == 1) {
                    found += chars
                } else {
                    for (index in 0 until chars.length - 1) {
                        val pair = chars.substring(index, index + 2)
                        if (pair !in STOPWORDS) found += pair
                    }
                }
            }
            for (char in lower) {
                when {
                    char.isLetterOrDigit() && char.code < 0x2E80 -> {
                        flushRun()
                        latin.append(char)
                    }
                    isWide(char) -> {
                        flushLatin()
                        run.append(char)
                    }
                    else -> {
                        flushLatin()
                        flushRun()
                    }
                }
            }
            flushLatin()
            flushRun()
            return found.toList()
        }

        /** Whether [char] belongs to a script written without spaces between words. */
        private fun isWide(char: Char): Boolean {
            val code = char.code
            return code in 0x3040..0x30FF || code in 0x3400..0x4DBF ||
                code in 0x4E00..0x9FFF || code in 0xAC00..0xD7AF || code in 0xF900..0xFAFF
        }

        /** The passages of one chapter: each heading with what follows it, and each code block. */
        private fun extract(chapter: MdContextChapter): List<Entry> {
            val out = mutableListOf<Entry>()
            val lines = chapter.markdown.lines()
            var heading: String? = null
            var body = StringBuilder()
            fun flush() {
                val text = buildString {
                    heading?.let { append("## ").append(it).append("\n\n") }
                    append(body.toString().trim())
                }.trim()
                if (text.length >= MIN_ENTRY) out += entry(chapter, heading ?: chapter.title, text)
                body = StringBuilder()
            }
            var index = 0
            while (index < lines.size) {
                val line = lines[index]
                val headingMatch = HEADING.find(line)
                val fenceMatch = FENCE.find(line)
                when {
                    headingMatch != null -> {
                        flush()
                        heading = headingMatch.groupValues[1].trim()
                    }
                    fenceMatch != null -> {
                        flush()
                        val fence = fenceMatch.groupValues[1]
                        val language = fenceMatch.groupValues[2]
                        val code = StringBuilder()
                        index++
                        while (index < lines.size && !lines[index].trimStart().startsWith(fence)) {
                            if (code.length < MAX_CODE) code.append(lines[index]).append("\n")
                            index++
                        }
                        val text = buildString {
                            append("```").append(language).append("\n")
                            append(code.toString().trimEnd()).append("\n```")
                        }
                        if (text.length >= MIN_ENTRY) {
                            out += entry(chapter, heading ?: chapter.title, text.trim())
                        }
                    }
                    else -> if (body.length < MAX_ENTRY) body.append(line).append("\n")
                }
                index++
            }
            flush()
            return out
        }

        private fun entry(chapter: MdContextChapter, title: String, text: String): Entry {
            val headingTerms = terms(title).toSet()
            return Entry(
                chapter = chapter.number,
                title = title,
                text = text.take(MAX_ENTRY),
                terms = terms("$title\n$text").groupingBy { it }.eachCount(),
                headingTerms = headingTerms,
            )
        }
    }
}
