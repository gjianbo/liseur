package com.chmouel.liseur.data.liseursync

import com.chmouel.liseur.data.markdown.MdAnnotationRepository
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdLocator
import com.chmouel.liseur.data.markdown.MdLocatorCodec
import com.chmouel.liseur.data.markdown.MdLocatorQuote
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdWireId
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale

/**
 * What a Markdown highlight, paragraph note or ribbon looks like on the
 * liseur-sync wire, and how a record that comes back lands on a local row.
 *
 * Mirrors the EPUB [AnnotationWire] rules (same colours, limits, timestamp
 * shape and compare-and-swap fingerprint) for the Markdown package, without
 * importing any Android type or changing the EPUB object. Everything here is
 * deterministic on purpose: the server recognises a repeated write only when
 * the whole payload matches byte for byte, so the bytes produced once are the
 * ones stored and replayed, never rebuilt.
 *
 * Three local marks map to two wire kinds:
 * - a highlight (`MdNote.kind = HIGHLIGHT`) is a `highlight` carrying its
 *   locator, excerpt and colour, with no body;
 * - a paragraph note (`MdNote.kind = NOTE`) is a `highlight` carrying its
 *   locator, excerpt, optional colour and the note text as `body` (sent whole,
 *   never truncated);
 * - a bookmark (`MdBookmark`) is a `bookmark` carrying its locator and an
 *   optional excerpt, with neither `color` nor `body`.
 */
object MdAnnotationWire {

    /** The six colour tokens the server accepts. */
    val COLORS = setOf("yellow", "green", "blue", "pink", "purple", "orange")

    const val KIND_HIGHLIGHT = "highlight"
    const val KIND_NOTE = "note"
    const val KIND_BOOKMARK = "bookmark"

    const val MAX_EXCERPT_BYTES = 1 shl 10
    const val MAX_BODY_BYTES = 16 shl 10
    const val MAX_LOCATOR_BYTES = MdLocatorCodec.MAX_BYTES
    const val MAX_BATCH = 100
    const val MAX_ID_BYTES = 64
    const val MAX_WORK_BYTES = 128
    const val MAX_EDITION_BYTES = 128
    const val MAX_CLIENT_TS_BYTES = 64

    /** One annotation as a request item, ready to be stored and replayed verbatim. */
    data class Item(
        val id: String,
        val workId: String,
        val baseRev: Long,
        val fingerprint: String,
        /** The exact JSON text that goes on the wire. */
        val json: String,
    )

    /**
     * Why a local mark cannot be offered to the server.
     *
     * The local row is never changed for these: the reason is the local marker
     * the notebook shows and the sync pass reads before it builds a request.
     * [code] is a stable machine spelling; user-facing text belongs to the UI.
     */
    enum class LocalReason(val code: String) {
        UNKNOWN_KIND("invalid_kind"),
        MISSING_WIRE_ID("missing_wire_id"),
        INVALID_WIRE_ID("invalid_wire_id"),
        MISSING_CHAPTER_PATH("missing_chapter_path"),
        LEGACY_ANCHOR("legacy_anchor"),
        LOCATOR_TOO_LONG("locator_too_large"),
        EXCERPT_TOO_LONG("excerpt_too_large"),
        BODY_TOO_LONG("body_too_large"),
    }

    /** The result of trying to turn a local mark into a request item. */
    sealed interface Offer {
        /** The item is sendable; [Item.json] is final wire bytes. */
        data class Sendable(val item: Item) : Offer

        /** Not sendable, with the local reason to show beside the mark. */
        data class Blocked(val reason: LocalReason) : Offer
    }

    /**
     * An anchor that names a real place in the rendered chapter.
     *
     * `r:<start>:<end>` for a selection, `b:<block>:<fraction>` for a block,
     * `h:<id>` for a heading. A legacy 16-hex text hash is not one of these
     * and stays on the device until this build can re-anchor it.
     */
    fun isMarkAnchor(anchor: String): Boolean =
        anchor.length > 2 &&
            (anchor.startsWith("r:") || anchor.startsWith("b:") || anchor.startsWith("h:"))

    // -- Outbound ---------------------------------------------------------

    /**
     * The wire item for a note (a highlight or a paragraph note), or how it is
     * blocked.
     *
     * [chapterIndex] is the chapter's zero-based position in the book and
     * [chapterCount] the number of chapters; together with the anchor's
     * fraction they make `progression = (chapterIndex + fraction) / count`.
     * [deviceKey] is only consulted when the row has no `wire_id` yet — it is
     * derived from the same rule as [MdWireId] — but persistence of that id is
     * the repository's job ([com.chmouel.liseur.data.markdown.MdAnnotationRepository.ensureWireId]).
     *
     * The excerpt is cut on a code-point boundary at 1 KiB. The body is sent
     * whole: over 16 KiB the offer is [Offer.Blocked] with
     * [LocalReason.BODY_TOO_LONG] rather than silently shortened.
     */
    fun offer(
        note: MdNote,
        workId: String,
        editionSha: String?,
        baseRev: Long,
        chapterIndex: Int,
        chapterCount: Int,
        deviceKey: String? = null,
    ): Offer {
        val content = when (val projection = projectNote(note, chapterIndex, chapterCount)) {
            is Projection.Failed -> return Offer.Blocked(projection.reason)
            is Projection.Ok -> projection.content
        }
        if (content.body.toByteArray(Charsets.UTF_8).size > MAX_BODY_BYTES) {
            return Offer.Blocked(LocalReason.BODY_TOO_LONG)
        }
        val wireId = note.wireId ?: deviceKey?.takeIf { it.isNotBlank() }?.let { MdWireId.forNote(it, note.noteId) }
            ?: return Offer.Blocked(LocalReason.MISSING_WIRE_ID)
        if (!usableId(wireId)) return Offer.Blocked(LocalReason.INVALID_WIRE_ID)
        return Offer.Sendable(buildItem(wireId, workId, editionSha, baseRev, content))
    }

    /** Same contract as [offer] for a bookmark: `bookmark` kind, optional excerpt, no colour or body. */
    fun offer(
        bookmark: MdBookmark,
        workId: String,
        editionSha: String?,
        baseRev: Long,
        chapterIndex: Int,
        chapterCount: Int,
        deviceKey: String? = null,
    ): Offer {
        val content = when (val projection = projectBookmark(bookmark, chapterIndex, chapterCount)) {
            is Projection.Failed -> return Offer.Blocked(projection.reason)
            is Projection.Ok -> projection.content
        }
        val wireId = bookmark.wireId ?: deviceKey?.takeIf { it.isNotBlank() }
            ?.let { MdWireId.forBookmark(it, bookmark.bookId, bookmark.chapterId, bookmark.anchor) }
            ?: return Offer.Blocked(LocalReason.MISSING_WIRE_ID)
        if (!usableId(wireId)) return Offer.Blocked(LocalReason.INVALID_WIRE_ID)
        return Offer.Sendable(buildItem(wireId, workId, editionSha, baseRev, content))
    }

    /** Convenience for callers that only need the item: [offer] with the blocked case folded to null. */
    fun item(
        note: MdNote,
        workId: String,
        editionSha: String?,
        baseRev: Long,
        chapterIndex: Int,
        chapterCount: Int,
        deviceKey: String? = null,
    ): Item? = (offer(note, workId, editionSha, baseRev, chapterIndex, chapterCount, deviceKey) as? Offer.Sendable)?.item

    /** Convenience for callers that only need the item; see the note overload. */
    fun item(
        bookmark: MdBookmark,
        workId: String,
        editionSha: String?,
        baseRev: Long,
        chapterIndex: Int,
        chapterCount: Int,
        deviceKey: String? = null,
    ): Item? = (offer(bookmark, workId, editionSha, baseRev, chapterIndex, chapterCount, deviceKey) as? Offer.Sendable)?.item

    /**
     * The content fingerprint of a note: `sha256(workId \0 kind \0 locator \0
     * progression \0 excerpt \0 color \0 body \0 client_ts)`.
     *
     * `base_rev` and `edition_sha` are deliberately absent: a confirmation
     * changes the rev, and an edition is which file each device holds, so
     * neither says the reader changed anything. Returns null when the row
     * cannot be projected at all (missing chapter path, legacy anchor, locator
     * that will not encode).
     */
    fun fingerprint(
        note: MdNote,
        workId: String,
        chapterIndex: Int,
        chapterCount: Int,
    ): String? = when (val projection = projectNote(note, chapterIndex, chapterCount)) {
        is Projection.Failed -> null
        is Projection.Ok -> fingerprintOf(workId, projection.content)
    }

    /** Same contract as the note overload for a bookmark. */
    fun fingerprint(
        bookmark: MdBookmark,
        workId: String,
        chapterIndex: Int,
        chapterCount: Int,
    ): String? = when (val projection = projectBookmark(bookmark, chapterIndex, chapterCount)) {
        is Projection.Failed -> null
        is Projection.Ok -> fingerprintOf(workId, projection.content)
    }

    /** Wraps items into a push body without reparsing any of them. */
    fun batchBody(items: List<Item>): String = batchBodyOf(items.map { it.json })

    /** The same envelope around item texts read back out of the database. */
    fun batchBodyOf(jsons: List<String>): String =
        jsons.joinToString(",", "{\"annotations\":[", "]}")

    // -- Palette ----------------------------------------------------------

    /**
     * The lowercase wire token for a stored tint (`YELLOW` -> `yellow`), or
     * null when the tint is empty or not one of the six, in which case the
     * `color` key is omitted.
     */
    fun wireColor(tint: String?): String? {
        val lower = tint?.lowercase(Locale.ROOT) ?: return null
        return lower.takeIf { it in COLORS }
    }

    /**
     * The stored tint (`YELLOW`) for a wire colour token, or null for an empty
     * token. Unknown tokens map to null as well; validation rejects them
     * before a record gets here.
     */
    fun tintFromWire(color: String?): String? {
        val token = color?.takeIf { it.isNotEmpty() } ?: return null
        return token.takeIf { it in COLORS }?.uppercase(Locale.ROOT)
    }

    // -- Bounds -----------------------------------------------------------

    /** The excerpt of a passage: its UTF-8 prefix that fits in 1 KiB, cut at a code point. */
    fun excerptOf(text: String?): String = truncate(text.orEmpty(), MAX_EXCERPT_BYTES)

    /**
     * Cuts [value] to at most [maxBytes] UTF-8 bytes on a code-point boundary.
     *
     * Never splits a multi-byte character or a surrogate pair, so the result
     * is always valid UTF-8 with no replacement character.
     */
    fun truncate(value: String, maxBytes: Int): String {
        if (value.isEmpty()) return value
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return value
        var end = 0
        var used = 0
        while (end < value.length) {
            val point = value.codePointAt(end)
            val width = Character.charCount(point)
            val size = String(Character.toChars(point)).toByteArray(Charsets.UTF_8).size
            if (used + size > maxBytes) break
            used += size
            end += width
        }
        return value.substring(0, end)
    }

    // -- Time -------------------------------------------------------------

    /**
     * Microseconds since the epoch as UTC RFC3339 with exactly six fractional
     * digits, the shape the server stores and compares. Local milliseconds are
     * always multiplied by 1000 first, so a device's stamp never has a finer
     * part than a millisecond.
     */
    fun clientTs(micros: Long): String {
        val seconds = Math.floorDiv(micros, 1_000_000L)
        val fraction = Math.floorMod(micros, 1_000_000L)
        val date = Instant.ofEpochSecond(seconds).atOffset(ZoneOffset.UTC)
        return String.format(
            Locale.ROOT,
            "%04d-%02d-%02dT%02d:%02d:%02d.%06dZ",
            date.year, date.monthValue, date.dayOfMonth,
            date.hour, date.minute, date.second, fraction,
        )
    }

    /** Reads an RFC3339 stamp back into microseconds, or 0 when it cannot be parsed. */
    fun micros(text: String?): Long = parseMicros(text) ?: 0L

    /** Parses RFC3339 with an optional fractional part and offset; null when unreadable. */
    private fun parseMicros(text: String?): Long? {
        if (text.isNullOrEmpty()) return null
        if (text.toByteArray(Charsets.UTF_8).size > MAX_CLIENT_TS_BYTES) return null
        val instant = runCatching { Instant.parse(text) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
            ?: return null
        return instant.epochSecond * 1_000_000L + instant.nano / 1_000L
    }

    // -- Projection -------------------------------------------------------

    private data class Content(
        val wireKind: String,
        val locatorJson: String,
        /** The progression spelled as it goes on the wire, or "" when not computable. */
        val progression: String,
        val excerpt: String,
        val color: String,
        val body: String,
        val clientTs: String,
    )

    private sealed interface Projection {
        data class Ok(val content: Content) : Projection

        data class Failed(val reason: LocalReason) : Projection
    }

    private fun projectNote(note: MdNote, chapterIndex: Int, chapterCount: Int): Projection {
        val kind = when (note.kind) {
            MdAnnotationRepository.HIGHLIGHT, MdAnnotationRepository.NOTE -> note.kind
            else -> return Projection.Failed(LocalReason.UNKNOWN_KIND)
        }
        val passage = note.selectedText.orEmpty()
        val locator = locatorFor(
            path = note.chapterPath,
            anchor = note.anchor,
            selector = note.selector,
            before = note.quoteBefore,
            passage = passage,
            after = note.quoteAfter,
        )
        val content = when (locator) {
            is LocatorProjection.Failed -> return Projection.Failed(locator.reason)
            is LocatorProjection.Ok -> buildContent(
                wireKind = KIND_HIGHLIGHT,
                locatorJson = locator.json,
                progression = progressionText(locator.locator, chapterIndex, chapterCount),
                excerpt = truncate(passage, MAX_EXCERPT_BYTES),
                color = wireColor(note.tint).orEmpty(),
                body = if (kind == MdAnnotationRepository.NOTE) note.note.orEmpty() else "",
                clientTs = clientTs(note.updatedAt * 1000L),
            )
        }
        if (content.excerpt.toByteArray(Charsets.UTF_8).size > MAX_EXCERPT_BYTES) {
            return Projection.Failed(LocalReason.EXCERPT_TOO_LONG)
        }
        return Projection.Ok(content)
    }

    private fun projectBookmark(bookmark: MdBookmark, chapterIndex: Int, chapterCount: Int): Projection {
        val passage = bookmark.text.orEmpty()
        val locator = locatorFor(
            path = bookmark.chapterPath,
            anchor = bookmark.anchor,
            selector = bookmark.selector,
            before = bookmark.quoteBefore,
            passage = passage,
            after = bookmark.quoteAfter,
        )
        val content = when (locator) {
            is LocatorProjection.Failed -> return Projection.Failed(locator.reason)
            is LocatorProjection.Ok -> buildContent(
                wireKind = KIND_BOOKMARK,
                locatorJson = locator.json,
                progression = progressionText(locator.locator, chapterIndex, chapterCount),
                excerpt = truncate(passage, MAX_EXCERPT_BYTES),
                color = "",
                body = "",
                // A bookmark has only its creation time; it is this row's client_ts.
                clientTs = clientTs(bookmark.createdAt * 1000L),
            )
        }
        if (content.excerpt.toByteArray(Charsets.UTF_8).size > MAX_EXCERPT_BYTES) {
            return Projection.Failed(LocalReason.EXCERPT_TOO_LONG)
        }
        return Projection.Ok(content)
    }

    private fun buildContent(
        wireKind: String,
        locatorJson: String,
        progression: String,
        excerpt: String,
        color: String,
        body: String,
        clientTs: String,
    ): Content = Content(wireKind, locatorJson, progression, excerpt, color, body, clientTs)

    private sealed interface LocatorProjection {
        data class Ok(val locator: MdLocator, val json: String) : LocatorProjection

        data class Failed(val reason: LocalReason) : LocatorProjection
    }

    private fun locatorFor(
        path: String?,
        anchor: String,
        selector: String?,
        before: String?,
        passage: String,
        after: String?,
    ): LocatorProjection {
        val chapterPath = path?.takeIf { it.isNotBlank() }
            ?: return LocatorProjection.Failed(LocalReason.MISSING_CHAPTER_PATH)
        if (!isMarkAnchor(anchor)) return LocatorProjection.Failed(LocalReason.LEGACY_ANCHOR)
        val locator = MdLocator(
            path = chapterPath,
            anchor = anchor,
            chapterFraction = chapterFractionFor(anchor),
            selector = selector?.takeIf { it.isNotBlank() },
            quote = passage.takeIf { it.isNotBlank() }?.let { highlight ->
                MdLocatorQuote(before = before.orEmpty(), highlight = highlight, after = after.orEmpty())
            },
        )
        val json = MdLocatorCodec.encode(locator, MAX_LOCATOR_BYTES)
            ?: return LocatorProjection.Failed(LocalReason.LOCATOR_TOO_LONG)
        return LocatorProjection.Ok(locator, json)
    }

    private fun buildItem(
        wireId: String,
        workId: String,
        editionSha: String?,
        baseRev: Long,
        content: Content,
    ): Item {
        // Assembled by hand: JSONObject key order is not guaranteed across
        // runtimes, and an order that shifts between runs is a different payload.
        val fields = buildList {
            add("\"id\":" + quote(wireId))
            add("\"base_rev\":$baseRev")
            add("\"work_id\":" + quote(workId))
            if (editionSha != null) add("\"edition_sha\":" + quote(editionSha))
            add("\"kind\":" + quote(content.wireKind))
            add("\"locator\":${content.locatorJson}")
            if (content.progression.isNotEmpty()) add("\"progression\":${content.progression}")
            if (content.excerpt.isNotEmpty()) add("\"excerpt\":" + quote(content.excerpt))
            if (content.color.isNotEmpty()) add("\"color\":" + quote(content.color))
            if (content.body.isNotEmpty()) add("\"body\":" + quote(content.body))
            add("\"client_ts\":" + quote(content.clientTs))
        }
        return Item(
            id = wireId,
            workId = workId,
            baseRev = baseRev,
            fingerprint = fingerprintOf(workId, content),
            json = fields.joinToString(",", "{", "}"),
        )
    }

    private fun fingerprintOf(workId: String, content: Content): String = sha256(
        listOf(
            workId,
            content.wireKind,
            content.locatorJson,
            content.progression,
            content.excerpt,
            content.color,
            content.body,
            content.clientTs,
        ).joinToString("\u0000"),
    )

    /**
     * How far into the chapter an anchor says the mark is.
     *
     * Only `b:<block>:<fraction>` carries a fraction; `r:`/`h:` anchors start
     * the chapter, following the M2 locator convention.
     */
    private fun chapterFractionFor(anchor: String): Double {
        if (!anchor.startsWith("b:")) return 0.0
        val parts = anchor.split(':')
        if (parts.size != 3 || parts[0] != "b") return 0.0
        val raw = parts[2].toDoubleOrNull() ?: return 0.0
        if (!raw.isFinite()) return 0.0
        val clamped = raw.coerceIn(0.0, 1.0)
        return Math.round(clamped * 1_000_000.0) / 1_000_000.0
    }

    private fun progressionText(locator: MdLocator, chapterIndex: Int, chapterCount: Int): String {
        if (chapterCount <= 0) return ""
        val value = MdLocatorCodec.progression(locator, chapterIndex, chapterCount)
        if (!value.isFinite() || value !in 0.0..1.0) return ""
        return number(value)
    }

    // -- Inbound ----------------------------------------------------------

    /**
     * A record as the server hands it back, already checked.
     *
     * On a live record [locator] is the decoded md locator and [locatorJson]
     * its canonical text. [clientTsMicros] is the parsed `client_ts`. A
     * tombstone ([deleted]) carries only identity and clock fields.
     */
    data class Record(
        val id: String,
        val rev: Long,
        val seq: Long,
        val workId: String?,
        val editionSha: String?,
        val kind: String?,
        val locatorJson: String?,
        val locator: MdLocator?,
        val progression: Double?,
        val excerpt: String,
        val color: String,
        val body: String,
        val deviceId: String,
        val clientTsMicros: Long,
        val deleted: Boolean,
    )

    /** Why an inbound record is not one this build can land. */
    enum class RejectReason(val code: String) {
        MALFORMED("malformed"),
        INVALID_ID("invalid_id"),
        INVALID_REV("invalid_rev"),
        INVALID_SEQ("invalid_seq"),
        UNKNOWN_KIND("unknown_kind"),
        NOTE_UNSUPPORTED("note_not_supported"),
        INVALID_WORK_ID("invalid_work_id"),
        INVALID_EDITION_SHA("invalid_edition_sha"),
        LOCATOR_MISSING("locator_missing"),
        LOCATOR_NOT_ALLOWED("locator_not_allowed"),
        LOCATOR_TOO_LONG("locator_too_large"),
        LOCATOR_UNREADABLE("locator_unreadable"),
        PROGRESSION_INVALID("progression_invalid"),
        COLOR_INVALID("color_invalid"),
        COLOR_NOT_ALLOWED("color_not_allowed"),
        EXCERPT_TOO_LONG("excerpt_too_large"),
        BODY_TOO_LONG("body_too_large"),
        BODY_NOT_ALLOWED("body_not_allowed"),
        BODY_REQUIRED("body_required"),
        CLIENT_TS_INVALID("client_ts_invalid"),
    }

    /** Either an accepted record or the reason this one is skipped whole. */
    sealed interface RecordOutcome {
        data class Accepted(val record: Record) : RecordOutcome

        data class Rejected(val reason: RejectReason) : RecordOutcome
    }

    /**
     * Validates one record from the feed or a conflict body.
     *
     * Checked as though it were hostile, and skipped whole when anything does
     * not hold — a partially landed mark is worse than a skipped one. The rules
     * mirror the server's write validation (SPEC §6.2): usable id, rev/seq ≥ 1,
     * a supported kind, required locator for highlight/bookmark and forbidden
     * locator for note, no colour on non-highlight, palette or empty, excerpt
     * ≤ 1 KiB, body ≤ 16 KiB and only on highlight, progression finite in
     * [0, 1], a parseable `client_ts`, and a locator that is a decodable md v1
     * payload within 16 KiB. `kind = note` is recognised and skipped with
     * [RejectReason.NOTE_UNSUPPORTED] (the first version never lands book
     * notes). Tombstones need only a usable id and positive rev/seq.
     */
    fun record(json: JSONObject): RecordOutcome {
        val id = json.optString("id")
        if (!usableId(id)) return RecordOutcome.Rejected(RejectReason.INVALID_ID)
        val rev = json.optLong("rev")
        if (rev < 1) return RecordOutcome.Rejected(RejectReason.INVALID_REV)
        val seq = json.optLong("seq")
        if (seq < 1) return RecordOutcome.Rejected(RejectReason.INVALID_SEQ)

        if (json.optBoolean("deleted")) {
            return RecordOutcome.Accepted(
                Record(
                    id = id, rev = rev, seq = seq, workId = null, editionSha = null,
                    kind = null, locatorJson = null, locator = null, progression = null,
                    excerpt = "", color = "", body = "", deviceId = "", clientTsMicros = 0,
                    deleted = true,
                ),
            )
        }

        val kind = json.optString("kind")
        if (kind != KIND_HIGHLIGHT && kind != KIND_NOTE && kind != KIND_BOOKMARK) {
            return RecordOutcome.Rejected(RejectReason.UNKNOWN_KIND)
        }
        val workId = json.optString("work_id")
        if (workId.isEmpty() || workId.toByteArray(Charsets.UTF_8).size > MAX_WORK_BYTES) {
            return RecordOutcome.Rejected(RejectReason.INVALID_WORK_ID)
        }
        val editionSha = json.optString("edition_sha").takeIf { it.isNotEmpty() }
        if (editionSha != null && editionSha.toByteArray(Charsets.UTF_8).size > MAX_EDITION_BYTES) {
            return RecordOutcome.Rejected(RejectReason.INVALID_EDITION_SHA)
        }

        val locatorValue = json.opt("locator")
        val locatorRaw = if (locatorValue == null || locatorValue == JSONObject.NULL) "" else locatorValue.toString()
        if (locatorRaw.toByteArray(Charsets.UTF_8).size > MAX_LOCATOR_BYTES) {
            return RecordOutcome.Rejected(RejectReason.LOCATOR_TOO_LONG)
        }
        val locatorJson = canonicalLocator(locatorValue)
        val locator: MdLocator?
        if (kind == KIND_NOTE) {
            if (locatorJson != null) return RecordOutcome.Rejected(RejectReason.LOCATOR_NOT_ALLOWED)
            locator = null
        } else {
            if (locatorJson == null) return RecordOutcome.Rejected(RejectReason.LOCATOR_MISSING)
            locator = MdLocatorCodec.decode(locatorJson)
                ?: return RecordOutcome.Rejected(RejectReason.LOCATOR_UNREADABLE)
        }

        val progression = if (json.isNull("progression")) {
            null
        } else {
            val raw = json.opt("progression")
            if (raw !is Number) return RecordOutcome.Rejected(RejectReason.PROGRESSION_INVALID)
            val value = raw.toDouble()
            if (!value.isFinite() || value !in 0.0..1.0) {
                return RecordOutcome.Rejected(RejectReason.PROGRESSION_INVALID)
            }
            value
        }

        val color = json.optString("color")
        if (color.isNotEmpty()) {
            if (kind != KIND_HIGHLIGHT) return RecordOutcome.Rejected(RejectReason.COLOR_NOT_ALLOWED)
            if (color !in COLORS) return RecordOutcome.Rejected(RejectReason.COLOR_INVALID)
        }

        val excerpt = json.optString("excerpt")
        if (excerpt.toByteArray(Charsets.UTF_8).size > MAX_EXCERPT_BYTES) {
            return RecordOutcome.Rejected(RejectReason.EXCERPT_TOO_LONG)
        }

        val rawBody = json.optString("body")
        if (rawBody.toByteArray(Charsets.UTF_8).size > MAX_BODY_BYTES) {
            return RecordOutcome.Rejected(RejectReason.BODY_TOO_LONG)
        }
        // The server only treats the empty string as "no body"; a whitespace
        // body is a legitimate highlight body and must not be folded away.
        val body = rawBody.takeIf { it.isNotEmpty() }.orEmpty()
        if (kind == KIND_BOOKMARK && body.isNotEmpty()) {
            return RecordOutcome.Rejected(RejectReason.BODY_NOT_ALLOWED)
        }
        if (kind == KIND_NOTE && body.isEmpty()) {
            return RecordOutcome.Rejected(RejectReason.BODY_REQUIRED)
        }

        val clientTsMicros = parseMicros(json.optString("client_ts"))
            ?: return RecordOutcome.Rejected(RejectReason.CLIENT_TS_INVALID)

        if (kind == KIND_NOTE) return RecordOutcome.Rejected(RejectReason.NOTE_UNSUPPORTED)

        return RecordOutcome.Accepted(
            Record(
                id = id,
                rev = rev,
                seq = seq,
                workId = workId,
                editionSha = editionSha,
                kind = kind,
                locatorJson = locatorJson,
                locator = locator,
                progression = progression,
                excerpt = excerpt,
                color = color,
                body = body,
                deviceId = json.optString("device_id"),
                clientTsMicros = clientTsMicros,
                deleted = false,
            ),
        )
    }

    /** Every outcome in a feed page, in order, so the caller can log why one was skipped. */
    fun outcomes(array: JSONArray?): List<RecordOutcome> {
        if (array == null) return emptyList()
        return (0 until array.length()).map { index ->
            val item = array.optJSONObject(index)
                ?: return@map RecordOutcome.Rejected(RejectReason.MALFORMED)
            record(item)
        }
    }

    /** Every acceptable record in a feed page, skipping the ones that will not do. */
    fun records(array: JSONArray?): List<Record> =
        outcomes(array).mapNotNull { (it as? RecordOutcome.Accepted)?.record }

    /**
     * Whether the server's copy is, field for field, the request this device
     * sent. Used after a conflict caused only by device-token rotation: the
     * payload is ours even though the token named another device. Like the
     * EPUB rule, reparsing here is safe because nothing goes back on the wire.
     */
    fun sameContent(pendingJson: String?, record: Record): Boolean {
        if (pendingJson == null || record.deleted) return false
        val sent = runCatching { JSONObject(pendingJson) }.getOrNull() ?: return false
        if (sent.optString("kind") != record.kind) return false
        if (sent.optString("work_id") != record.workId) return false
        if (canonicalLocator(sent.opt("locator")) != record.locatorJson) return false
        if (sent.optString("excerpt") != record.excerpt) return false
        if (sent.optString("color") != record.color) return false
        if (sent.optString("body") != record.body) return false
        val sentTs = parseMicros(sent.optString("client_ts")) ?: return false
        if (sentTs != record.clientTsMicros) return false
        val sentProgression = if (sent.isNull("progression")) {
            null
        } else {
            (sent.opt("progression") as? Number)?.toDouble() ?: return false
        }
        return sentProgression == record.progression
    }

    /** The chapter an inbound locator resolved to on this device, or null when its path is unknown here. */
    data class ResolvedChapter(val chapterId: String, val title: String?)

    /**
     * Lays a highlight record over the local note it becomes.
     *
     * `body` non-empty is a paragraph note ([MdAnnotationRepository.NOTE]);
     * empty is a plain highlight ([MdAnnotationRepository.HIGHLIGHT]). An
     * empty `color` leaves `tint` null (the page falls back to yellow); a
     * token becomes the uppercase tint name. The excerpt keeps the local
     * `selectedText` when it is that text's 1 KiB prefix — a truncated excerpt
     * is this device's own doing, so the whole passage is restored — and
     * takes the inbound excerpt otherwise (empty clears it).
     *
     * [chapter] is the caller's lookup of `locator.path` in `md_chapter`. Null
     * means the path is not a chapter here: the row still lands with
     * `chapter_id = ""` (the empty sentinel), `chapter = null`, and
     * `chapter_path = locator.path` kept for display and later diagnostics.
     * [existing] is the row already holding this wire id, if any; its local key
     * and creation time stay, while [newNoteId] names a new row (the caller
     * applies the `wire_id` / `w-` collision rule). Returns null for anything
     * that is not a live highlight record.
     */
    fun noteFrom(
        record: Record,
        bookId: String,
        existing: MdNote? = null,
        chapter: ResolvedChapter? = null,
        newNoteId: String = record.id,
    ): MdNote? {
        if (record.deleted || record.kind != KIND_HIGHLIGHT) return null
        val locator = record.locator ?: return null
        val body = record.body.takeIf { it.isNotEmpty() }
        val kind = if (body != null) MdAnnotationRepository.NOTE else MdAnnotationRepository.HIGHLIGHT
        return MdNote(
            noteId = existing?.noteId ?: newNoteId,
            bookId = bookId,
            chapterId = chapter?.chapterId ?: "",
            anchor = locator.anchor.orEmpty(),
            kind = kind,
            selectedText = resolvedExcerpt(record.excerpt, existing?.selectedText),
            note = body,
            tint = tintFromWire(record.color),
            chapter = chapter?.title,
            createdAt = existing?.createdAt ?: record.clientTsMicros / 1000L,
            updatedAt = record.clientTsMicros / 1000L,
            selector = locator.selector,
            quoteBefore = locator.quote?.before?.takeIf { it.isNotEmpty() },
            quoteAfter = locator.quote?.after?.takeIf { it.isNotEmpty() },
            wireId = record.id,
            chapterPath = locator.path,
        )
    }

    /**
     * Lays a bookmark record over the local ribbon it becomes, with the same
     * excerpt and chapter rules as [noteFrom].
     *
     * A bookmark has no colour or body on the wire, and its only local
     * timestamp is `created_at`: it is taken from the record's `client_ts`
     * (whole milliseconds) so a landed row fingerprints as acknowledged and
     * does not look edited the instant it arrives.
     */
    fun bookmarkFrom(
        record: Record,
        bookId: String,
        existing: MdBookmark? = null,
        chapter: ResolvedChapter? = null,
        newBookmarkId: String = record.id,
    ): MdBookmark? {
        if (record.deleted || record.kind != KIND_BOOKMARK) return null
        val locator = record.locator ?: return null
        return MdBookmark(
            bookId = bookId,
            chapterId = chapter?.chapterId ?: "",
            anchor = locator.anchor.orEmpty(),
            createdAt = record.clientTsMicros / 1000L,
            text = resolvedExcerpt(record.excerpt, existing?.text),
            chapter = chapter?.title,
            selector = locator.selector,
            quoteBefore = locator.quote?.before?.takeIf { it.isNotEmpty() },
            quoteAfter = locator.quote?.after?.takeIf { it.isNotEmpty() },
            wireId = record.id,
            chapterPath = locator.path,
            bookmarkId = existing?.bookmarkId ?: newBookmarkId,
        )
    }

    private fun resolvedExcerpt(inbound: String, local: String?): String? {
        if (inbound.isEmpty()) return null
        if (local != null && truncate(local, MAX_EXCERPT_BYTES) == inbound) return local
        return inbound
    }

    // -- Shapes -----------------------------------------------------------

    /**
     * Whether an id can be sent or stored at all: non-empty, at most 64 UTF-8
     * bytes, and no control character. Everything else (dots, slashes) is
     * opaque data; addressing `.`/`..` is the HTTP layer's decision.
     */
    fun usableId(id: String): Boolean = id.isNotEmpty() &&
        id.none { it.isISOControl() } &&
        id.toByteArray(Charsets.UTF_8).size <= MAX_ID_BYTES

    /**
     * The canonical text of a locator value (an object, or a string holding
     * one), with keys sorted, or null when it is absent, JSON null, empty or
     * not JSON at all. An empty object names no locator.
     */
    private fun canonicalLocator(value: Any?): String? {
        if (value == null || value == JSONObject.NULL) return null
        val raw = when (value) {
            is JSONObject -> value.toString()
            is String -> value
            else -> return null
        }
        if (raw.isBlank()) return null
        val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (parsed.length() == 0) return null
        return canonical(parsed)
    }

    private fun canonical(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") { key ->
            quote(key) + ":" + canonical(value.opt(key))
        }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.opt(it)) }
        is String -> quote(value)
        is Boolean -> value.toString()
        is Int, is Long, is Short, is Byte -> value.toString()
        is Number -> number(value.toDouble())
        else -> quote(value.toString())
    }

    /** A number without a trailing `.0` where it is really an integer. */
    private fun number(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()

    private fun quote(value: String): String {
        val out = StringBuilder(value.length + 2)
        out.append('"')
        for (ch in value) {
            when {
                ch == '"' -> out.append("\\\"")
                ch == '\\' -> out.append("\\\\")
                ch == '\n' -> out.append("\\n")
                ch == '\r' -> out.append("\\r")
                ch == '\t' -> out.append("\\t")
                ch < ' ' -> out.append(String.format(Locale.ROOT, "\\u%04x", ch.code))
                else -> out.append(ch)
            }
        }
        out.append('"')
        return out.toString()
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
