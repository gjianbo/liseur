package com.chmouel.liseur.data.markdown

import org.json.JSONObject

/**
 * A reading position, in the words another device can act on.
 *
 * The EPUB reader syncs a Readium `Locator`. Markdown has no equivalent: its
 * position is a character offset into HTML this device rendered, and chapter
 * ids are derived from the local book id — so neither travels. What does
 * travel is the source path (both devices name the same file the same way), the
 * offset as an anchor string, and the words around it, which is how a paragraph
 * is found again after a re-render.
 *
 * The server carries this as opaque JSON. It never parses it, which is why the
 * shape is defined here and only here: the pull side has to recognise it by
 * [MdLocatorCodec.TYPE] before it hands the payload to anything that expects a
 * Readium locator.
 */
data class MdLocator(
    /** The chapter's source path relative to the book root; the same on every device. */
    val path: String,
    /** The reader's own anchor — `b:<block>:<fraction>`, `h:<id>` — or null at the top of a chapter. */
    val anchor: String? = null,
    /** How far into the chapter, 0..1, used both to place the reader and to score the book. */
    val chapterFraction: Double = 0.0,
    /** CSS selector of the block the position sits in. */
    val selector: String? = null,
    /** The words at the position, so a re-rendered chapter still opens here. */
    val quote: MdLocatorQuote? = null,
)

/** The passage and its surroundings, capped by the reader at 64/32/32 code points. */
data class MdLocatorQuote(
    val before: String = "",
    val highlight: String = "",
    val after: String = "",
)

/**
 * Which of this device's chapters a locator names.
 *
 * The path is the chapter's own source path, which is the one name two devices
 * agree on — chapter ids are derived from the local book id and differ. A path
 * the book no longer has (a chapter deleted in a newer version) resolves to
 * nothing rather than to the nearest thing: landing the reader in a different
 * chapter is worse than not moving them.
 */
fun MdLocator.chapterIn(chapters: List<MdChapter>): MdChapter? =
    chapters.firstOrNull { it.ident == path }

/**
 * The wire format for [MdLocator].
 *
 * Hand-written for the same reason the bundle manifest is: the payload has to
 * fit a byte limit the server enforces, and the only way to know it does is to
 * measure the bytes this code produces, not the size of an object graph.
 */
object MdLocatorCodec {

    const val TYPE = "md"
    const val VERSION = 1

    /**
     * The payload has to arrive under the server's `max_locator_bytes`.
     *
     * That setting defaults to 16 KiB and a deployment may lower it; this is the
     * default, and the degradations below are what keep an ordinary position far
     * under it — a position with a full quote is a few hundred bytes.
     */
    const val MAX_BYTES = 16 * 1024

    /**
     * The payload for [locator], or null when it cannot be said within [maxBytes].
     *
     * A position that does not fit is refined rather than refused: the words
     * beside the passage go first, then the passage shortens, then the CSS
     * selector goes. What must survive is `path` — without it the other device
     * cannot tell which chapter — and `anchor`, which is what actually opens the
     * book in the right place. If even that does not fit, the position is not
     * sent: a truncated path would land the reader in a different chapter, which
     * is worse than not moving them at all.
     */
    fun encode(locator: MdLocator, maxBytes: Int = MAX_BYTES): String? {
        if (locator.path.isBlank()) return null
        for (candidate in refinements(locator)) {
            val json = render(candidate)
            if (json.toByteArray(Charsets.UTF_8).size <= maxBytes) return json
        }
        return null
    }

    /**
     * The locator in [json], or null when this build cannot read it.
     *
     * Null is the answer for anything unexpected — another type, a version this
     * build does not know, a payload with no path. The caller keeps the event
     * untouched: a position written by a later build is not a position to guess
     * at, and dropping it would lose it for every device.
     */
    fun decode(json: String?): MdLocator? {
        if (json.isNullOrBlank()) return null
        val root = try {
            JSONObject(json)
        } catch (_: Exception) {
            return null
        }
        if (root.optString("type") != TYPE) return null
        if (root.optInt("v", 0) != VERSION) return null
        val path = root.optString("path")
        if (path.isBlank()) return null

        val selector = root.optString("selector").takeIf { it.isNotBlank() }
        val anchor = root.optString("anchor").takeIf { it.isNotBlank() }
        val quote = root.optJSONObject("quote")?.let { quoted ->
            val highlight = quoted.optString("highlight")
            // A quote with no passage names nothing: the selector alone is the
            // position, and pretending otherwise makes the reader search for an
            // empty string, which matches the first block.
            if (highlight.isBlank()) null else MdLocatorQuote(
                before = quoted.optString("before"),
                highlight = highlight,
                after = quoted.optString("after"),
            )
        }
        return MdLocator(
            path = path,
            anchor = anchor,
            chapterFraction = fractionOf(root.opt("chapter_fraction")),
            selector = selector,
            quote = quote,
        )
    }

    /**
     * Where in the book this is, on the same scale the shelf and the session
     * recorder use.
     *
     * `(chapter index + fraction inside it) / chapter count` is the reader's own
     * formula, and a second one here would put the shelf at 40% while the reader
     * says 43%. The caller passes the index because only it knows the order the
     * chapters were laid out in.
     */
    fun progression(locator: MdLocator, chapterIndex: Int, chapterCount: Int): Double {
        if (chapterCount <= 0) return 0.0
        val inside = locator.chapterFraction.coerceIn(0.0, 1.0)
        return ((chapterIndex.coerceAtLeast(0) + inside) / chapterCount).coerceIn(0.0, 1.0)
    }

    /** A stored position, said as a locator, once its chapter's path is known. */
    fun of(progress: MdProgress, path: String): MdLocator = MdLocator(
        path = path,
        anchor = progress.anchor,
        chapterFraction = progress.fractionFromAnchor(),
        selector = progress.selector,
        quote = progress.anchorRef().let { ref ->
            if (!ref.hasQuote) null else MdLocatorQuote(
                before = ref.before.orEmpty(),
                highlight = ref.highlight.orEmpty(),
                after = ref.after.orEmpty(),
            )
        },
    )

    /**
     * How far into its chapter a position is.
     *
     * The stored anchor is `b:<block>:<fraction>` and the number after the second
     * colon is the only per-chapter progress recorded; an anchor that is not a
     * block (a heading, a selection) says nothing about it and starts the chapter.
     */
    private fun MdProgress.fractionFromAnchor(): Double {
        val parts = (anchor ?: return 0.0).split(':')
        if (parts.size != 3 || parts[0] != "b") return 0.0
        return parts[2].toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: 0.0
    }

    /**
     * The same position with less and less in it.
     *
     * Ordered by what costs the least to lose: the words after the passage, then
     * the words before it, then the passage itself (shortened, never emptied),
     * then the selector. Everything up to [locator] itself is tried, in order, so
     * the first candidate that fits is the most precise one that does.
     */
    private fun refinements(locator: MdLocator): List<MdLocator> {
        val out = mutableListOf(locator)
        val quote = locator.quote
        if (quote != null) {
            if (quote.after.isNotEmpty()) out += locator.copy(quote = quote.copy(after = ""))
            if (quote.before.isNotEmpty()) out += locator.copy(quote = quote.copy(before = "", after = ""))
            for (limit in intArrayOf(64, 32, 16, 8)) {
                val shortened = quote.highlight.codePoints(limit)
                if (shortened.length < quote.highlight.length || quote.before.isNotEmpty() || quote.after.isNotEmpty()) {
                    out += locator.copy(quote = MdLocatorQuote(highlight = shortened))
                }
            }
            out += locator.copy(quote = null)
        }
        if (locator.selector != null) out += locator.copy(selector = null, quote = null)
        return out
    }

    private fun render(locator: MdLocator): String {
        val json = JSONObject()
        json.put("type", TYPE)
        json.put("v", VERSION)
        json.put("path", locator.path)
        if (!locator.anchor.isNullOrBlank()) json.put("anchor", locator.anchor)
        json.put("chapter_fraction", rounded(locator.chapterFraction))
        if (!locator.selector.isNullOrBlank()) json.put("selector", locator.selector)
        locator.quote?.let { quote ->
            json.put(
                "quote",
                JSONObject()
                    .put("before", quote.before)
                    .put("highlight", quote.highlight)
                    .put("after", quote.after),
            )
        }
        return json.toString()
    }

    /**
     * A fraction with six decimals, so two devices encode the same position the
     * same way and a re-send is byte-identical — the digest of an op does not
     * matter, but a value that reads the same in a log does.
     */
    private fun rounded(value: Double): Double {
        if (value.isNaN() || value.isInfinite()) return 0.0
        return Math.round(value.coerceIn(0.0, 1.0) * 1_000_000.0) / 1_000_000.0
    }

    private fun fractionOf(value: Any?): Double = when (value) {
        is Number -> rounded(value.toDouble())
        // A fraction written as a string is a payload from something that did not
        // have a number type. Reading it is cheap and refusing it would lose a
        // position over a formatting detail; the validator's job is the shape,
        // not the JSON type.
        is String -> rounded(value.toDoubleOrNull() ?: 0.0)
        else -> 0.0
    }

    /**
     * The first [limit] code points of [text].
     *
     * Code points, not chars: half a surrogate pair is not a string, and a
     * payload cut mid-character is not decodable UTF-8 at the far end.
     */
    private fun String.codePoints(limit: Int): String {
        if (limit <= 0) return ""
        val iterator = codePoints().iterator()
        val builder = StringBuilder()
        var taken = 0
        while (iterator.hasNext() && taken < limit) {
            builder.appendCodePoint(iterator.nextInt())
            taken++
        }
        return builder.toString()
    }
}
