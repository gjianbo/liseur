package com.chmouel.liseur.data.liseursync

import com.chmouel.liseur.data.markdown.MdAnnotationRepository
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdWireId
import com.chmouel.liseur.reader.annotations.HighlightTint
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * The Markdown wire rules: what a highlight, paragraph note and bookmark look
 * like on the liseur-sync wire, how a long passage and a long body are bounded,
 * which inbound records are trusted, and how a record lands on a local row.
 *
 * Pure JVM: no Android runtime, no database. The Room half of these rules is
 * covered by `MdAnnotationRepositoryTest`.
 */
class MdAnnotationWireTest {

    private val work = "work-1"
    private val edition = "edition-sha-1"
    private val wire = "md1-0123456789abcdef0123456789abcdef"
    private val wireB = "md1-abcdef0123456789abcdef0123456789"

    private val highlightAt = 1_700_000_000_123L
    private val highlightTs = "2023-11-14T22:13:20.123000Z"
    private val bookmarkAt = 1_700_000_001_250L
    private val bookmarkTs = "2023-11-14T22:13:21.250000Z"
    private val inboundTs = "2023-11-14T22:13:20.123456Z"
    private val inboundMicros = 1_700_000_000_123_456L

    // -- Fixtures ----------------------------------------------------------

    private fun note(
        noteId: String = "n_local1",
        kind: String = MdAnnotationRepository.HIGHLIGHT,
        selected: String? = "selected passage",
        body: String? = null,
        tint: String? = "YELLOW",
        anchor: String = "r:10:22",
        chapterPath: String? = "chapters/01.md",
        selector: String? = "body > p:nth-of-type(3)",
        before: String? = "before ",
        after: String? = " after",
        updatedAt: Long = highlightAt,
        createdAt: Long = 1_600_000_000_000L,
        wireId: String? = wire,
    ): MdNote = MdNote(
        noteId = noteId,
        bookId = "b1",
        chapterId = "c1",
        anchor = anchor,
        kind = kind,
        selectedText = selected,
        note = body,
        tint = tint,
        chapter = "Chapter One",
        createdAt = createdAt,
        updatedAt = updatedAt,
        selector = selector,
        quoteBefore = before,
        quoteAfter = after,
        wireId = wireId,
        chapterPath = chapterPath,
    )

    private fun bookmark(
        bookmarkId: String = "b_local1",
        anchor: String = "b:2:0.5",
        text: String? = "bookmarked passage",
        chapterPath: String? = "chapters/02.md",
        selector: String? = "table",
        before: String? = null,
        after: String? = null,
        createdAt: Long = bookmarkAt,
        wireId: String? = wireB,
    ): MdBookmark = MdBookmark(
        bookId = "b1",
        chapterId = "c2",
        anchor = anchor,
        createdAt = createdAt,
        text = text,
        chapter = "Chapter Two",
        selector = selector,
        quoteBefore = before,
        quoteAfter = after,
        wireId = wireId,
        chapterPath = chapterPath,
        bookmarkId = bookmarkId,
    )

    private fun locatorObject(
        path: String = "chapters/01.md",
        anchor: String = "r:10:22",
        chapterFraction: Double = 0.0,
        selector: String? = "body > p:nth-of-type(3)",
        quote: JSONObject? = JSONObject()
            .put("before", "before ")
            .put("highlight", "selected passage")
            .put("after", " after"),
    ): JSONObject {
        val locator = JSONObject()
        locator.put("type", "md")
        locator.put("v", 1)
        locator.put("path", path)
        locator.put("anchor", anchor)
        locator.put("chapter_fraction", chapterFraction)
        if (selector != null) locator.put("selector", selector)
        if (quote != null) locator.put("quote", quote)
        return locator
    }

    private fun validRecord(): JSONObject = JSONObject()
        .put("id", wire)
        .put("rev", 2)
        .put("seq", 10)
        .put("work_id", work)
        .put("edition_sha", edition)
        .put("kind", "highlight")
        .put("locator", locatorObject())
        .put("progression", 0.25)
        .put("excerpt", "selected passage")
        .put("color", "yellow")
        .put("body", "")
        .put("device_id", "device-a")
        .put("client_ts", inboundTs)

    private fun accepted(json: JSONObject): MdAnnotationWire.Record {
        val outcome = MdAnnotationWire.record(json)
        assertTrue("expected accepted, got $outcome", outcome is MdAnnotationWire.RecordOutcome.Accepted)
        return (outcome as MdAnnotationWire.RecordOutcome.Accepted).record
    }

    private fun rejected(json: JSONObject, reason: MdAnnotationWire.RejectReason) {
        val outcome = MdAnnotationWire.record(json)
        assertEquals("unexpected outcome $outcome", MdAnnotationWire.RecordOutcome.Rejected(reason), outcome)
    }

    private fun itemOf(note: MdNote, baseRev: Long = 0, chapterIndex: Int = 0, chapterCount: Int = 4): MdAnnotationWire.Item {
        val offer = MdAnnotationWire.offer(note, work, edition, baseRev, chapterIndex, chapterCount)
        assertTrue("expected sendable, got $offer", offer is MdAnnotationWire.Offer.Sendable)
        return (offer as MdAnnotationWire.Offer.Sendable).item
    }

    private fun itemOf(bookmark: MdBookmark, baseRev: Long = 0, chapterIndex: Int = 0, chapterCount: Int = 4): MdAnnotationWire.Item {
        val offer = MdAnnotationWire.offer(bookmark, work, edition, baseRev, chapterIndex, chapterCount)
        assertTrue("expected sendable, got $offer", offer is MdAnnotationWire.Offer.Sendable)
        return (offer as MdAnnotationWire.Offer.Sendable).item
    }

    // -- M3-4: three kinds -> wire fields ---------------------------------

    @Test
    fun `a highlight is a highlight with locator excerpt and colour and no body`() {
        val item = itemOf(note(anchor = "r:10:22", updatedAt = highlightAt), baseRev = 3)
        assertEquals(wire, item.id)
        assertEquals(work, item.workId)
        assertEquals(3, item.baseRev)

        val sent = JSONObject(item.json)
        assertEquals("highlight", sent.getString("kind"))
        assertEquals("selected passage", sent.getString("excerpt"))
        assertEquals("yellow", sent.getString("color"))
        assertEquals(edition, sent.getString("edition_sha"))
        assertEquals(highlightTs, sent.getString("client_ts"))
        assertEquals(0.0, sent.getDouble("progression"), 0.0)
        assertFalse(sent.has("body"))

        val locator = sent.getJSONObject("locator")
        assertEquals("md", locator.getString("type"))
        assertEquals(1, locator.getInt("v"))
        assertEquals("chapters/01.md", locator.getString("path"))
        assertEquals("r:10:22", locator.getString("anchor"))
        assertEquals("body > p:nth-of-type(3)", locator.getString("selector"))
        val quote = locator.getJSONObject("quote")
        assertEquals("before ", quote.getString("before"))
        assertEquals("selected passage", quote.getString("highlight"))
        assertEquals(" after", quote.getString("after"))

        val raw = item.json
        val order = listOf(
            "\"id\":", "\"base_rev\":", "\"work_id\":", "\"edition_sha\":", "\"kind\":", "\"locator\":",
            "\"progression\":", "\"excerpt\":", "\"color\":", "\"client_ts\":",
        ).map { raw.indexOf(it) }
        assertTrue(order.toString(), order.all { it >= 0 })
        assertTrue(order.toString(), order.zipWithNext().all { (a, b) -> a < b })
        assertFalse(raw.contains("\"body\":"))
    }

    @Test
    fun `a paragraph note is a highlight carrying the note whole`() {
        val body = "my thought\nsecond line with \"quotes\" and 中文"
        val item = itemOf(
            note(
                kind = MdAnnotationRepository.NOTE,
                noteId = "n_note1",
                body = body,
                tint = "BLUE",
                anchor = "b:3:0.4",
                selected = "the noted passage",
            ),
            baseRev = 1,
            chapterIndex = 1,
            chapterCount = 4,
        )
        val sent = JSONObject(item.json)
        assertEquals("highlight", sent.getString("kind"))
        assertEquals(body, sent.getString("body"))
        assertEquals("blue", sent.getString("color"))
        assertEquals("the noted passage", sent.getString("excerpt"))
        assertEquals(0.35, sent.getDouble("progression"), 1e-12)
        assertEquals("b:3:0.4", sent.getJSONObject("locator").getString("anchor"))
        assertEquals(0.4, sent.getJSONObject("locator").getDouble("chapter_fraction"), 1e-12)
        assertEquals("my thought\nsecond line with \"quotes\" and 中文", JSONObject(item.json).getString("body"))

        val raw = item.json
        assertTrue(raw.indexOf("\"color\":") < raw.indexOf("\"body\":"))
        assertTrue(raw.indexOf("\"body\":") < raw.indexOf("\"client_ts\":"))
    }

    @Test
    fun `a bookmark is a bookmark with an optional excerpt and neither colour nor body`() {
        val item = itemOf(bookmark(), baseRev = 7, chapterIndex = 2, chapterCount = 5)
        assertEquals(wireB, item.id)
        val sent = JSONObject(item.json)
        assertEquals("bookmark", sent.getString("kind"))
        assertEquals("bookmarked passage", sent.getString("excerpt"))
        assertEquals(bookmarkTs, sent.getString("client_ts"))
        assertEquals(0.5, sent.getDouble("progression"), 1e-12)
        assertFalse(sent.has("color"))
        assertFalse(sent.has("body"))
        val locator = sent.getJSONObject("locator")
        assertEquals("chapters/02.md", locator.getString("path"))
        assertEquals("b:2:0.5", locator.getString("anchor"))
        assertEquals(0.5, locator.getDouble("chapter_fraction"), 1e-12)
        assertEquals("table", locator.getString("selector"))

        // No excerpt and no edition: both keys are omitted, not empty.
        val bare = itemOf(bookmark(text = null, selector = null, wireId = wireB), baseRev = 0)
        val bareSent = JSONObject(bare.json)
        assertFalse(bareSent.has("excerpt"))
        assertFalse(bareSent.has("color"))
        assertFalse(bareSent.has("body"))
        val bareLocator = JSONObject(bare.json).getJSONObject("locator")
        assertFalse(bareLocator.has("quote"))
        assertFalse(bareLocator.has("selector"))

        val noEdition = MdAnnotationWire.offer(bookmark(), work, null, 0, 0, 4)
        assertFalse(JSONObject((noEdition as MdAnnotationWire.Offer.Sendable).item.json).has("edition_sha"))
    }

    @Test
    fun `the request item is stable across calls and escapes every control character`() {
        val tricky = "line1\n\"quoted\" \\ slash\ttab\remoji 😀 中文 \u0007"
        val first = itemOf(note(body = tricky, kind = MdAnnotationRepository.NOTE, selected = tricky), baseRev = 2)
        val second = itemOf(note(body = tricky, kind = MdAnnotationRepository.NOTE, selected = tricky), baseRev = 2)
        assertEquals(first.json, second.json)
        assertEquals(first.fingerprint, second.fingerprint)
        assertEquals(first, second)

        val raw = first.json
        assertTrue(raw.contains("\\n"))
        assertTrue(raw.contains("\\\""))
        assertTrue(raw.contains("\\\\"))
        assertTrue(raw.contains("\\t"))
        assertTrue(raw.contains("\\r"))
        assertTrue(raw.contains("\\u0007"))
        assertTrue(raw.none { it < ' ' })
        val parsed = JSONObject(raw)
        assertEquals(tricky, parsed.getString("body"))
        assertEquals(tricky, parsed.getString("excerpt"))
        assertEquals(tricky, parsed.getJSONObject("locator").getJSONObject("quote").getString("highlight"))
    }

    @Test
    fun `fingerprint is stable for the same content and ignores base rev and edition`() {
        val base = note(kind = MdAnnotationRepository.NOTE, body = "first thought", selected = "passage", tint = "GREEN")
        val item = itemOf(base, baseRev = 3)
        val fp = item.fingerprint
        assertEquals(64, fp.length)
        assertTrue(fp.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(fp, itemOf(base, baseRev = 3).fingerprint)
        assertEquals(fp, itemOf(base, baseRev = 0).fingerprint)
        assertNotEquals(itemOf(base, baseRev = 3).json, itemOf(base, baseRev = 4).json)
        val otherEdition = MdAnnotationWire.offer(base, work, "another-edition", 3, 0, 4) as MdAnnotationWire.Offer.Sendable
        assertEquals(fp, otherEdition.item.fingerprint)
        assertNotEquals(item.json, otherEdition.item.json)

        val changed = listOf(
            base.copy(tint = "ORANGE"),
            base.copy(note = "second thought"),
            base.copy(selectedText = "another passage"),
            base.copy(updatedAt = base.updatedAt + 1),
            base.copy(anchor = "r:10:23"),
            base.copy(chapterPath = "chapters/99.md"),
        )
        for (variant in changed) {
            val other = MdAnnotationWire.fingerprint(variant, work, 0, 4)
            assertNotNull(other)
            assertNotEquals(fp, other)
        }
        // Progression is part of the payload, so moving the chapter changes it.
        assertNotEquals(fp, MdAnnotationWire.fingerprint(base, work, 1, 4))
    }

    @Test
    fun `client ts is utc micros with six digits and parses back`() {
        assertEquals("1970-01-01T00:00:00.000000Z", MdAnnotationWire.clientTs(0))
        assertEquals(highlightTs, MdAnnotationWire.clientTs(1_700_000_000_123_000L))
        assertEquals("2023-11-14T22:13:20.123456Z", MdAnnotationWire.clientTs(inboundMicros))
        assertEquals(inboundMicros, MdAnnotationWire.micros(inboundTs))
        assertEquals(highlightAt * 1000L, MdAnnotationWire.micros(highlightTs))
        // Sub-microsecond digits sent by another client are cut, not stored.
        assertEquals(inboundMicros, MdAnnotationWire.micros("2023-11-14T22:13:20.123456789Z"))
        assertEquals(inboundMicros, MdAnnotationWire.micros("2023-11-14T22:13:20.123456+00:00"))
        assertEquals(0L, MdAnnotationWire.micros("not a timestamp"))
        assertEquals(0L, MdAnnotationWire.micros(null))
    }

    @Test
    fun `progression follows the locator codec formula`() {
        val block = itemOf(bookmark(anchor = "b:5:0.4"), chapterIndex = 1, chapterCount = 4)
        assertEquals(0.35, JSONObject(block.json).getDouble("progression"), 1e-12)
        val selection = itemOf(note(anchor = "r:1:9", updatedAt = highlightAt), chapterIndex = 2, chapterCount = 5)
        assertEquals(0.4, JSONObject(selection.json).getDouble("progression"), 1e-12)
        val heading = itemOf(note(anchor = "h:intro", updatedAt = highlightAt), chapterIndex = 1, chapterCount = 3)
        assertEquals(1.0 / 3.0, JSONObject(heading.json).getDouble("progression"), 1e-12)
        val clamped = itemOf(note(anchor = "b:1:1.5", updatedAt = highlightAt), chapterIndex = 0, chapterCount = 4)
        assertEquals(0.25, JSONObject(clamped.json).getDouble("progression"), 1e-12)
        val below = itemOf(note(anchor = "b:4:-0.25", updatedAt = highlightAt), chapterIndex = 0, chapterCount = 4)
        assertEquals(0.0, JSONObject(below.json).getDouble("progression"), 0.0)

        // No chapter count: progression cannot be computed and is omitted.
        val unknown = itemOf(note(), chapterIndex = 0, chapterCount = 0)
        assertFalse(JSONObject(unknown.json).has("progression"))

        val codecValue = com.chmouel.liseur.data.markdown.MdLocatorCodec.progression(
            com.chmouel.liseur.data.markdown.MdLocator(
                path = "chapters/02.md",
                anchor = "b:2:0.5",
                chapterFraction = 0.5,
            ),
            2,
            5,
        )
        assertEquals(codecValue, JSONObject(itemOf(bookmark(), chapterIndex = 2, chapterCount = 5).json).getDouble("progression"), 0.0)
    }

    // -- M3-6: excerpt truncation -----------------------------------------

    @Test
    fun `excerpt cuts a long chinese and emoji selection at a code point boundary`() {
        val selected = "汉".repeat(300) + "😀".repeat(100) + "tail"
        val cut = MdAnnotationWire.truncate(selected, MdAnnotationWire.MAX_EXCERPT_BYTES)
        val bytes = cut.toByteArray(Charsets.UTF_8)
        assertTrue(bytes.size <= 1024)
        assertEquals(1024, bytes.size)
        assertEquals("汉".repeat(300) + "😀".repeat(31), cut)
        assertTrue(selected.startsWith(cut))
        assertEquals(
            cut.codePoints().toArray().toList(),
            selected.codePoints().limit(cut.codePointCount(0, cut.length).toLong()).toArray().toList(),
        )
        assertFalse(cut.contains('\uFFFD'))
        assertWellFormedSurrogates(cut)

        // At a boundary that would split a three-byte character, the whole
        // character is left out instead of being cut in half.
        val chineseOnly = "汉".repeat(400)
        val chineseCut = MdAnnotationWire.truncate(chineseOnly, 1024)
        assertEquals("汉".repeat(341), chineseCut)
        assertEquals(1023, chineseCut.toByteArray(Charsets.UTF_8).size)
        assertWellFormedSurrogates(chineseCut)

        val emojiOnly = "😀".repeat(300)
        val emojiCut = MdAnnotationWire.truncate(emojiOnly, 1024)
        assertEquals("😀".repeat(256), emojiCut)
        assertEquals(1024, emojiCut.toByteArray(Charsets.UTF_8).size)
        assertWellFormedSurrogates(emojiCut)

        val item = itemOf(note(kind = MdAnnotationRepository.NOTE, body = "thoughts", selected = selected))
        val excerpt = JSONObject(item.json).getString("excerpt")
        assertEquals(cut, excerpt)
        assertEquals(excerpt, MdAnnotationWire.excerptOf(selected))
        assertTrue(excerpt.toByteArray(Charsets.UTF_8).size <= 1024)

        // Short passages come through untouched.
        assertEquals("short", MdAnnotationWire.truncate("short", 1024))
        assertEquals("", MdAnnotationWire.truncate("", 1024))
    }

    @Test
    fun `an inbound excerpt that is the truncated prefix keeps the full local selection`() {
        val selected = "汉".repeat(300) + "😀".repeat(100) + "tail"
        val prefix = MdAnnotationWire.truncate(selected, 1024)
        val fullLocal = note(selected = selected, wireId = wire)
        val chapter = MdAnnotationWire.ResolvedChapter("c1", "Chapter One")

        val accepting = accepted(validRecord().put("excerpt", prefix).put("client_ts", highlightTs))
        val kept = MdAnnotationWire.noteFrom(accepting, "b1", existing = fullLocal, chapter = chapter)!!
        assertEquals(selected, kept.selectedText)

        val edited = accepted(validRecord().put("excerpt", "different excerpt").put("client_ts", highlightTs))
        val replaced = MdAnnotationWire.noteFrom(edited, "b1", existing = fullLocal, chapter = chapter)!!
        assertEquals("different excerpt", replaced.selectedText)

        // A new row has no local selection to restore: it takes the inbound excerpt.
        val fresh = MdAnnotationWire.noteFrom(accepting, "b1", existing = null, chapter = chapter)!!
        assertEquals(prefix, fresh.selectedText)

        // The same prefix rule applies to a bookmark's text.
        val bmLocal = bookmark(text = selected)
        val bmRecord = accepted(
            validRecord()
                .put("id", wireB)
                .put("kind", "bookmark")
                .put("color", "")
                .put("excerpt", prefix)
                .put("client_ts", highlightTs)
                .put("locator", locatorObject(path = "chapters/02.md", anchor = "b:2:0.5", chapterFraction = 0.5, selector = "table", quote = null)),
        )
        val keptBookmark = MdAnnotationWire.bookmarkFrom(bmRecord, "b1", existing = bmLocal, chapter = null)!!
        assertEquals(selected, keptBookmark.text)

        // An empty inbound excerpt clears the local text.
        val cleared = accepted(validRecord().put("excerpt", "").put("client_ts", highlightTs))
        assertNull(MdAnnotationWire.noteFrom(cleared, "b1", existing = fullLocal, chapter = chapter)!!.selectedText)
    }

    private fun assertWellFormedSurrogates(text: String) {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                Character.isHighSurrogate(c) -> {
                    assertTrue(i + 1 < text.length && Character.isLowSurrogate(text[i + 1]))
                    i += 2
                }
                Character.isLowSurrogate(c) -> throw AssertionError("lone low surrogate at $i")
                else -> i += 1
            }
        }
    }

    // -- M3-7: limits, invalid input --------------------------------------

    @Test
    fun `a body over sixteen kibibytes is blocked with a local reason and never sent`() {
        val longBody = "a".repeat(16_385)
        val longSelected = "选".repeat(500)
        val over = note(kind = MdAnnotationRepository.NOTE, noteId = "n_over", body = longBody, selected = longSelected)
        val offer = MdAnnotationWire.offer(over, work, edition, 0, 0, 4)
        assertEquals(MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.BODY_TOO_LONG), offer)
        assertEquals("body_too_large", MdAnnotationWire.LocalReason.BODY_TOO_LONG.code)
        assertNull(MdAnnotationWire.item(over, work, edition, 0, 0, 4))

        // The excerpt of the same row is still bounded at 1 KiB.
        val excerpt = MdAnnotationWire.excerptOf(longSelected)
        assertTrue(excerpt.toByteArray(Charsets.UTF_8).size <= 1024)
        assertTrue(longSelected.startsWith(excerpt))

        // Exactly 16 KiB is allowed and goes whole, never shortened.
        val exact = "a".repeat(16_384)
        val atLimit = note(kind = MdAnnotationRepository.NOTE, noteId = "n_exact", body = exact, selected = "passage")
        val sent = itemOf(atLimit)
        assertEquals(exact, JSONObject(sent.json).getString("body"))

        // One byte more is blocked even when the body is multi-byte.
        val multiByte = "汉".repeat(5462) // 16386 bytes
        assertEquals(
            MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.BODY_TOO_LONG),
            MdAnnotationWire.offer(atLimit.copy(note = multiByte), work, edition, 0, 0, 4),
        )
    }

    @Test
    fun `a whitespace-only inbound body stays a paragraph note with its words intact`() {
        val spaces = " \t\n "
        val record = accepted(validRecord().put("body", spaces))
        assertEquals(spaces, record.body)
        val chapter = MdAnnotationWire.ResolvedChapter("c1", "Chapter One")
        val landed = MdAnnotationWire.noteFrom(record, "b1", chapter = chapter)!!
        assertEquals(MdAnnotationRepository.NOTE, landed.kind)
        assertEquals(spaces, landed.note)

        // Outbound keeps a whitespace body whole as well.
        val outbound = JSONObject(
            itemOf(note(kind = MdAnnotationRepository.NOTE, noteId = "n_space", body = spaces)).json,
        )
        assertEquals(spaces, outbound.getString("body"))

        // A ribbon still may not carry any body, whitespace included.
        rejected(
            validRecord().put("kind", "bookmark").put("color", "").put("body", " "),
            MdAnnotationWire.RejectReason.BODY_NOT_ALLOWED,
        )
    }

    @Test
    fun `a locator over sixteen kibibytes shrinks and a hopeless one is blocked`() {
        val shrunk = note(selector = "x".repeat(20_000), selected = "short")
        val item = itemOf(shrunk)
        val encoded = JSONObject(item.json).getJSONObject("locator").toString()
        assertTrue(encoded.toByteArray(Charsets.UTF_8).size <= MdAnnotationWire.MAX_LOCATOR_BYTES)
        val locator = JSONObject(item.json).getJSONObject("locator")
        assertEquals("chapters/01.md", locator.getString("path"))
        assertEquals("r:10:22", locator.getString("anchor"))
        assertFalse(locator.has("selector"))

        val hopelessPath = "chapters/" + "a".repeat(16_400) + ".md"
        val hopeless = note(chapterPath = hopelessPath)
        assertEquals(
            MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.LOCATOR_TOO_LONG),
            MdAnnotationWire.offer(hopeless, work, edition, 0, 0, 4),
        )
        assertNull(MdAnnotationWire.item(hopeless, work, edition, 0, 0, 4))

        // The locator keeps what matters: a long quote loses its surroundings first.
        val longQuote = note(selector = null, before = "b".repeat(9_000), after = "c".repeat(9_000), selected = "passage")
        val quoteItem = itemOf(longQuote)
        assertTrue(quoteItem.json.toByteArray(Charsets.UTF_8).size < 17_000)
        val quoteLocator = JSONObject(quoteItem.json).getJSONObject("locator")
        assertEquals("r:10:22", quoteLocator.getString("anchor"))
    }

    @Test
    fun `a mark without a wire id chapter path or real anchor is blocked`() {
        val noWire = note(wireId = null)
        assertEquals(
            MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.MISSING_WIRE_ID),
            MdAnnotationWire.offer(noWire, work, edition, 0, 0, 4),
        )
        // With a device key the id is derived by the same rule as the repository.
        val derived = MdAnnotationWire.offer(noWire.copy(noteId = "n_abc"), work, edition, 0, 0, 4, deviceKey = "device-a")
        assertTrue(derived is MdAnnotationWire.Offer.Sendable)
        assertEquals(MdWireId.forNote("device-a", "n_abc"), (derived as MdAnnotationWire.Offer.Sendable).item.id)

        val blankKey = MdAnnotationWire.offer(noWire, work, edition, 0, 0, 4, deviceKey = "  ")
        assertEquals(MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.MISSING_WIRE_ID), blankKey)

        val badWire = MdAnnotationWire.offer(note(wireId = "x".repeat(65)), work, edition, 0, 0, 4)
        assertEquals(MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.INVALID_WIRE_ID), badWire)
        val controlWire = MdAnnotationWire.offer(note(wireId = "md1-\u0007bad"), work, edition, 0, 0, 4)
        assertEquals(MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.INVALID_WIRE_ID), controlWire)

        val noPath = MdAnnotationWire.offer(note(chapterPath = null), work, edition, 0, 0, 4)
        assertEquals(MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.MISSING_CHAPTER_PATH), noPath)
        val blankPath = MdAnnotationWire.offer(note(chapterPath = "   "), work, edition, 0, 0, 4)
        assertEquals(MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.MISSING_CHAPTER_PATH), blankPath)

        val legacy = MdAnnotationWire.offer(note(anchor = "deadbeefcafe1234"), work, edition, 0, 0, 4)
        assertEquals(MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.LEGACY_ANCHOR), legacy)
        val legacyBookmark = MdAnnotationWire.offer(bookmark(anchor = "0123456789abcdef"), work, edition, 0, 0, 4)
        assertEquals(MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.LEGACY_ANCHOR), legacyBookmark)

        val unknownKind = MdAnnotationWire.offer(note(kind = "BOOKMARK"), work, edition, 0, 0, 4)
        assertEquals(MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.UNKNOWN_KIND), unknownKind)

        // A bookmark without a wire id derives one from its place and device.
        val bookmarkNoWire = bookmark(wireId = null)
        assertEquals(
            MdAnnotationWire.Offer.Blocked(MdAnnotationWire.LocalReason.MISSING_WIRE_ID),
            MdAnnotationWire.offer(bookmarkNoWire, work, edition, 0, 0, 4),
        )
        val derivedBookmark = MdAnnotationWire.offer(bookmarkNoWire, work, edition, 0, 0, 4, deviceKey = "device-a")
            as MdAnnotationWire.Offer.Sendable
        assertEquals(MdWireId.forBookmark("device-a", "b1", "c2", "b:2:0.5"), derivedBookmark.item.id)
    }

    @Test
    fun `malformed inbound records are skipped whole with a reason`() {
        rejected(validRecord().put("excerpt", "a".repeat(1025)), MdAnnotationWire.RejectReason.EXCERPT_TOO_LONG)
        assertNotNull(accepted(validRecord().put("excerpt", "a".repeat(1024))))

        rejected(validRecord().put("body", "a".repeat(16_385)), MdAnnotationWire.RejectReason.BODY_TOO_LONG)
        val atLimit = accepted(validRecord().put("body", "a".repeat(16_384)))
        assertEquals(16_384, atLimit.body.length)

        rejected(validRecord().put("id", ""), MdAnnotationWire.RejectReason.INVALID_ID)
        rejected(validRecord().put("id", "bad\u0007id"), MdAnnotationWire.RejectReason.INVALID_ID)
        rejected(validRecord().put("id", "x".repeat(65)), MdAnnotationWire.RejectReason.INVALID_ID)
        assertEquals("x".repeat(64), accepted(validRecord().put("id", "x".repeat(64))).id)
        // Remote legacy ids may carry dots and slashes as opaque data.
        val legacy = accepted(validRecord().put("id", "legacy.id/one"))
        assertEquals("legacy.id/one", legacy.id)

        rejected(validRecord().put("kind", "sticky"), MdAnnotationWire.RejectReason.UNKNOWN_KIND)
        rejected(validRecord().put("work_id", ""), MdAnnotationWire.RejectReason.INVALID_WORK_ID)
        rejected(validRecord().put("work_id", "w".repeat(129)), MdAnnotationWire.RejectReason.INVALID_WORK_ID)
        rejected(validRecord().put("edition_sha", "e".repeat(129)), MdAnnotationWire.RejectReason.INVALID_EDITION_SHA)
        rejected(validRecord().put("rev", 0), MdAnnotationWire.RejectReason.INVALID_REV)
        rejected(validRecord().put("seq", 0), MdAnnotationWire.RejectReason.INVALID_SEQ)

        // Colour: only the six lowercase tokens or empty, and only on highlight.
        rejected(validRecord().put("color", "teal"), MdAnnotationWire.RejectReason.COLOR_INVALID)
        rejected(validRecord().put("color", "YELLOW"), MdAnnotationWire.RejectReason.COLOR_INVALID)
        assertNotNull(accepted(validRecord().put("color", "")))

        // Progression: absent/null or a finite number in [0, 1].
        rejected(validRecord().put("progression", 1.5), MdAnnotationWire.RejectReason.PROGRESSION_INVALID)
        rejected(validRecord().put("progression", -0.01), MdAnnotationWire.RejectReason.PROGRESSION_INVALID)
        rejected(validRecord().put("progression", "0.5"), MdAnnotationWire.RejectReason.PROGRESSION_INVALID)
        rejected(validRecord().put("progression", notANumber()), MdAnnotationWire.RejectReason.PROGRESSION_INVALID)
        // JSON null and an absent key both mean "no progression".
        assertNull(accepted(validRecord().put("progression", JSONObject.NULL)).progression)
        val missingProgression = validRecord()
        missingProgression.remove("progression")
        assertNull(accepted(missingProgression).progression)
    }

    /** A Number carrier whose double is NaN, to exercise the finite guard on the wire validator. */
    private fun notANumber(): Number = object : Number() {
        override fun toByte(): Byte = 0

        override fun toShort(): Short = 0

        override fun toInt(): Int = 0

        override fun toLong(): Long = 0

        override fun toFloat(): Float = Float.NaN

        override fun toDouble(): Double = Double.NaN
    }

    @Test
    fun `inbound kind and field rules mirror the server`() {
        // kind=note is recognised and skipped whole; book notes never land here.
        val bookNote = validRecord()
            .put("kind", "note")
            .put("color", "")
            .put("body", "a book note")
        bookNote.remove("locator")
        rejected(bookNote, MdAnnotationWire.RejectReason.NOTE_UNSUPPORTED)

        val noteWithLocator = validRecord().put("kind", "note").put("color", "").put("body", "words")
        rejected(noteWithLocator, MdAnnotationWire.RejectReason.LOCATOR_NOT_ALLOWED)

        val emptyNote = validRecord().put("kind", "note").put("color", "").put("body", "")
        emptyNote.remove("locator")
        rejected(emptyNote, MdAnnotationWire.RejectReason.BODY_REQUIRED)

        val noteWithColor = validRecord().put("kind", "note").put("body", "words")
        noteWithColor.remove("locator")
        rejected(noteWithColor, MdAnnotationWire.RejectReason.COLOR_NOT_ALLOWED)

        // highlight and bookmark must carry a readable md locator.
        val noLocator = validRecord()
        noLocator.remove("locator")
        rejected(noLocator, MdAnnotationWire.RejectReason.LOCATOR_MISSING)
        rejected(validRecord().put("locator", JSONObject()), MdAnnotationWire.RejectReason.LOCATOR_MISSING)
        rejected(validRecord().put("locator", JSONObject.NULL), MdAnnotationWire.RejectReason.LOCATOR_MISSING)

        rejected(
            validRecord().put("locator", locatorObject(path = "")),
            MdAnnotationWire.RejectReason.LOCATOR_UNREADABLE,
        )
        rejected(
            validRecord().put("locator", JSONObject().put("type", "epub").put("v", 1).put("path", "chapters/01.md")),
            MdAnnotationWire.RejectReason.LOCATOR_UNREADABLE,
        )
        rejected(
            validRecord().put("locator", JSONObject().put("type", "md").put("v", 2).put("path", "chapters/01.md")),
            MdAnnotationWire.RejectReason.LOCATOR_UNREADABLE,
        )
        rejected(
            validRecord().put("locator", locatorObject(selector = "s".repeat(17_000))),
            MdAnnotationWire.RejectReason.LOCATOR_TOO_LONG,
        )

        // bookmark: locator required, no body, no colour.
        val bookmarkBase = validRecord().put("kind", "bookmark").put("color", "").put("body", "")
        val bookmarkNoLocator = JSONObject(bookmarkBase.toString())
        bookmarkNoLocator.remove("locator")
        rejected(bookmarkNoLocator, MdAnnotationWire.RejectReason.LOCATOR_MISSING)
        rejected(JSONObject(bookmarkBase.toString()).put("body", "words"), MdAnnotationWire.RejectReason.BODY_NOT_ALLOWED)
        rejected(JSONObject(bookmarkBase.toString()).put("color", "yellow"), MdAnnotationWire.RejectReason.COLOR_NOT_ALLOWED)
        val okBookmark = accepted(JSONObject(bookmarkBase.toString()).put("excerpt", "ribbon"))
        assertEquals("bookmark", okBookmark.kind)
        assertEquals("", okBookmark.body)
        assertEquals("", okBookmark.color)

        // client_ts must be a parseable RFC3339 stamp within 64 bytes.
        val noTs = validRecord()
        noTs.remove("client_ts")
        rejected(noTs, MdAnnotationWire.RejectReason.CLIENT_TS_INVALID)
        rejected(validRecord().put("client_ts", "yesterday"), MdAnnotationWire.RejectReason.CLIENT_TS_INVALID)
        rejected(validRecord().put("client_ts", inboundTs + " ".repeat(50)), MdAnnotationWire.RejectReason.CLIENT_TS_INVALID)

        // A tombstone carries only identity and clock fields.
        val tombstone = JSONObject().put("id", "legacy.id/one").put("rev", 3).put("seq", 9).put("deleted", true)
        val dead = accepted(tombstone)
        assertTrue(dead.deleted)
        assertEquals("legacy.id/one", dead.id)
        assertEquals(3, dead.rev)
        assertEquals(9, dead.seq)
        assertNull(dead.locator)
        assertNull(MdAnnotationWire.noteFrom(dead, "b1"))
        assertNull(MdAnnotationWire.bookmarkFrom(dead, "b1"))
        rejected(JSONObject().put("id", wire).put("seq", 9).put("deleted", true), MdAnnotationWire.RejectReason.INVALID_REV)
    }

    @Test
    fun `a page keeps the good records and skips each bad one without touching local marks`() {
        val goodHighlight = validRecord()
        val goodBookmark = validRecord()
            .put("id", wireB)
            .put("kind", "bookmark")
            .put("color", "")
            .put("body", "")
            .put("locator", locatorObject(path = "chapters/02.md", anchor = "b:2:0.5", chapterFraction = 0.5, selector = null, quote = null))
        val tombstone = JSONObject().put("id", "gone-one").put("rev", 2).put("seq", 12).put("deleted", true)
        val tooLongExcerpt = validRecord().put("id", "bad-excerpt").put("excerpt", "a".repeat(1025))
        val tooLongBody = validRecord().put("id", "bad-body").put("body", "a".repeat(16_385))
        val badColor = validRecord().put("id", "bad-color").put("color", "YELLOW")
        val bookNote = JSONObject(
            validRecord().put("id", "bad-note").put("kind", "note").put("color", "").put("body", "words").toString(),
        )
        bookNote.remove("locator")
        bookNote.put("id", "bad-note")
        val noLocator = JSONObject(validRecord().put("id", "bad-locator").toString())
        noLocator.remove("locator")
        noLocator.put("id", "bad-locator")

        val page = JSONArray()
            .put(goodHighlight)
            .put(tooLongExcerpt)
            .put(goodBookmark)
            .put(tooLongBody)
            .put(badColor)
            .put(bookNote)
            .put(noLocator)
            .put(tombstone)
            .put("not an object")

        val outcomes = MdAnnotationWire.outcomes(page)
        assertEquals(9, outcomes.size)
        val records = MdAnnotationWire.records(page)
        assertEquals(listOf(wire, wireB, "gone-one"), records.map { it.id })
        val reasons = outcomes.mapNotNull { (it as? MdAnnotationWire.RecordOutcome.Rejected)?.reason }
        assertEquals(
            listOf(
                MdAnnotationWire.RejectReason.EXCERPT_TOO_LONG,
                MdAnnotationWire.RejectReason.BODY_TOO_LONG,
                MdAnnotationWire.RejectReason.COLOR_INVALID,
                MdAnnotationWire.RejectReason.NOTE_UNSUPPORTED,
                MdAnnotationWire.RejectReason.LOCATOR_MISSING,
                MdAnnotationWire.RejectReason.MALFORMED,
            ),
            reasons,
        )
        assertEquals(6, outcomes.count { it is MdAnnotationWire.RecordOutcome.Rejected })
        assertTrue(MdAnnotationWire.records(null).isEmpty())
        assertTrue(MdAnnotationWire.outcomes(null).isEmpty())
        assertTrue(MdAnnotationWire.records(JSONArray()).isEmpty())
    }

    // -- M3-8: palette -----------------------------------------------------

    @Test
    fun `six tints map to the six lowercase wire tokens and unknown tints omit colour`() {
        assertEquals(6, HighlightTint.entries.size)
        val tokens = HighlightTint.entries.map { tint ->
            val item = itemOf(note(tint = tint.name))
            JSONObject(item.json).getString("color")
        }
        assertEquals(listOf("yellow", "green", "blue", "pink", "purple", "orange"), tokens)
        assertEquals(MdAnnotationWire.COLORS, tokens.toSet())
        assertEquals(AnnotationWire.COLORS, MdAnnotationWire.COLORS)
        for (tint in HighlightTint.entries) {
            assertEquals(tint.name.lowercase(Locale.ROOT), MdAnnotationWire.wireColor(tint.name))
        }

        val noTint = JSONObject(itemOf(note(tint = null)).json)
        assertFalse(noTint.has("color"))
        val unknown = JSONObject(itemOf(note(tint = "MAUVE")).json)
        assertFalse(unknown.has("color"))
        val blank = JSONObject(itemOf(note(tint = "")).json)
        assertFalse(blank.has("color"))
        // A bookmark never carries a colour key.
        assertFalse(JSONObject(itemOf(bookmark()).json).has("color"))
    }

    @Test
    fun `an inbound empty colour leaves tint null and only the six tokens land`() {
        val chapter = MdAnnotationWire.ResolvedChapter("c1", "Chapter One")
        val emptyColor = accepted(validRecord().put("color", ""))
        assertNull(MdAnnotationWire.noteFrom(emptyColor, "b1", chapter = chapter)!!.tint)

        for (token in MdAnnotationWire.COLORS) {
            val record = accepted(validRecord().put("color", token))
            assertEquals(token.uppercase(Locale.ROOT), MdAnnotationWire.noteFrom(record, "b1", chapter = chapter)!!.tint)
        }
        // Uppercase and unknown spellings are not the six tokens: skip whole.
        rejected(validRecord().put("color", "YELLOW"), MdAnnotationWire.RejectReason.COLOR_INVALID)
        rejected(validRecord().put("color", "teal"), MdAnnotationWire.RejectReason.COLOR_INVALID)
        assertNull(MdAnnotationWire.tintFromWire("YELLOW"))
        assertNull(MdAnnotationWire.tintFromWire("teal"))
        assertNull(MdAnnotationWire.tintFromWire(""))
    }

    // -- M3-5: note <-> highlight is the same item --------------------------

    @Test
    fun `clearing a note body sends a highlight without body under the same wire id and refilling is an edit`() {
        val noted = note(kind = MdAnnotationRepository.NOTE, noteId = "n_same", body = "my thought", tint = "BLUE", updatedAt = 1_000)
        val first = itemOf(noted, baseRev = 0)
        assertEquals("highlight", JSONObject(first.json).getString("kind"))
        assertEquals("my thought", JSONObject(first.json).getString("body"))

        val cleared = noted.copy(kind = MdAnnotationRepository.HIGHLIGHT, note = null, updatedAt = 2_000)
        val second = itemOf(cleared, baseRev = 1)
        assertEquals(wire, second.id)
        val secondSent = JSONObject(second.json)
        assertEquals("highlight", secondSent.getString("kind"))
        assertEquals("blue", secondSent.getString("color"))
        assertEquals("selected passage", secondSent.getString("excerpt"))
        assertFalse(secondSent.has("body"))
        assertEquals(1, second.baseRev)
        assertNotEquals(first.fingerprint, second.fingerprint)

        val refilled = cleared.copy(kind = MdAnnotationRepository.NOTE, note = "filled again", updatedAt = 3_000)
        val third = itemOf(refilled, baseRev = 2)
        assertEquals(wire, third.id)
        assertEquals("filled again", JSONObject(third.json).getString("body"))
        assertEquals(2, third.baseRev)
    }

    @Test
    fun `inbound body decides note or highlight and the record wire id stays the row identity`() {
        val chapter = MdAnnotationWire.ResolvedChapter("c1", "Chapter One")
        val withBody = accepted(validRecord().put("body", "my paragraph note").put("color", "blue"))
        val noted = MdAnnotationWire.noteFrom(withBody, "b1", chapter = chapter)!!
        assertEquals(MdAnnotationRepository.NOTE, noted.kind)
        assertEquals("my paragraph note", noted.note)
        assertEquals("BLUE", noted.tint)
        assertEquals(wire, noted.wireId)
        assertEquals(wire, noted.noteId)

        val plain = MdAnnotationWire.noteFrom(accepted(validRecord().put("color", "")), "b1", chapter = chapter)!!
        assertEquals(MdAnnotationRepository.HIGHLIGHT, plain.kind)
        assertNull(plain.note)
        assertNull(plain.tint)
        assertEquals(wire, plain.wireId)

        // Existing rows keep their local key while taking the inbound content.
        val existing = noted.copy(noteId = "n_local", createdAt = 42, kind = MdAnnotationRepository.HIGHLIGHT, note = null)
        val updated = MdAnnotationWire.noteFrom(
            accepted(validRecord().put("body", "edited remotely").put("color", "green")),
            "b1",
            existing = existing,
            chapter = chapter,
        )!!
        assertEquals("n_local", updated.noteId)
        assertEquals(42, updated.createdAt)
        assertEquals(wire, updated.wireId)
        assertEquals(MdAnnotationRepository.NOTE, updated.kind)
        assertEquals("edited remotely", updated.note)
        assertEquals("GREEN", updated.tint)

        val renamed = MdAnnotationWire.noteFrom(accepted(validRecord()), "b1", chapter = chapter, newNoteId = "w-$wire")!!
        assertEquals("w-$wire", renamed.noteId)
        assertEquals(wire, renamed.wireId)

        assertNull(MdAnnotationWire.noteFrom(accepted(validRecord().put("kind", "bookmark").put("color", "").put("body", "")), "b1"))
    }

    @Test
    fun `an inbound mark whose chapter path is unknown still lands with the empty sentinel`() {
        val record = accepted(validRecord().put("body", "note from another device").put("excerpt", "far words"))
        val landing = MdAnnotationWire.noteFrom(record, "b1", existing = null, chapter = null)!!
        assertEquals("", landing.chapterId)
        assertNull(landing.chapter)
        assertEquals("chapters/01.md", landing.chapterPath)
        assertEquals(wire, landing.wireId)
        assertEquals("r:10:22", landing.anchor)
        assertEquals(MdAnnotationRepository.NOTE, landing.kind)
        assertEquals("note from another device", landing.note)
        assertEquals("far words", landing.selectedText)
        assertEquals(inboundMicros / 1000, landing.updatedAt)
        assertEquals(inboundMicros / 1000, landing.createdAt)
        assertEquals("body > p:nth-of-type(3)", landing.selector)
        assertEquals("before ", landing.quoteBefore)
        assertEquals(" after", landing.quoteAfter)

        val known = MdAnnotationWire.ResolvedChapter("c_0123456789ab", "A real title")
        val placed = MdAnnotationWire.noteFrom(record, "b1", existing = null, chapter = known)!!
        assertEquals("c_0123456789ab", placed.chapterId)
        assertEquals("A real title", placed.chapter)
        assertEquals("chapters/01.md", placed.chapterPath)
    }

    @Test
    fun `an inbound bookmark lands as a ribbon with its excerpt and keeps a foreign chapter path`() {
        val record = accepted(
            validRecord()
                .put("id", wireB)
                .put("kind", "bookmark")
                .put("color", "")
                .put("body", "")
                .put("excerpt", "saved table")
                .put("locator", locatorObject(path = "chapters/09.md", anchor = "b:2:0.5", chapterFraction = 0.5, selector = "table", quote = null)),
        )
        val landing = MdAnnotationWire.bookmarkFrom(record, "b1", existing = null, chapter = null)!!
        assertEquals(wireB, landing.wireId)
        assertEquals(wireB, landing.bookmarkId)
        assertEquals("b1", landing.bookId)
        assertEquals("", landing.chapterId)
        assertNull(landing.chapter)
        assertEquals("chapters/09.md", landing.chapterPath)
        assertEquals("b:2:0.5", landing.anchor)
        assertEquals("saved table", landing.text)
        assertEquals(inboundMicros / 1000, landing.createdAt)
        assertEquals("table", landing.selector)
        assertNull(landing.quoteBefore)
        assertNull(landing.quoteAfter)

        val existing = landing.copy(bookmarkId = "b_local", text = "old")
        val chapter = MdAnnotationWire.ResolvedChapter("c9", "Nine")
        val updated = MdAnnotationWire.bookmarkFrom(record, "b1", existing = existing, chapter = chapter)!!
        assertEquals("b_local", updated.bookmarkId)
        assertEquals(wireB, updated.wireId)
        assertEquals("c9", updated.chapterId)
        assertEquals("Nine", updated.chapter)
        assertEquals("saved table", updated.text)
        assertEquals("chapters/09.md", updated.chapterPath)

        val fallbackId = MdAnnotationWire.bookmarkFrom(record, "b1", existing = null, chapter = null, newBookmarkId = "b2-$wireB")!!
        assertEquals("b2-$wireB", fallbackId.bookmarkId)
        assertEquals(wireB, fallbackId.wireId)

        assertNull(MdAnnotationWire.bookmarkFrom(accepted(validRecord()), "b1"))
    }

    @Test
    fun `same content recognises our own payload echoed back and rejects every changed field`() {
        val item = itemOf(
            note(
                kind = MdAnnotationRepository.NOTE,
                noteId = "n_same",
                body = "my thought",
                selected = "selected passage",
                tint = "YELLOW",
                anchor = "b:3:0.4",
                updatedAt = 1_700_000_000_123L,
            ),
            baseRev = 2,
            chapterIndex = 1,
            chapterCount = 4,
        )
        val sent = JSONObject(item.json)
        sent.put("rev", 3)
        sent.put("seq", 20)
        sent.put("device_id", "device-a")
        val record = accepted(sent)
        assertTrue(MdAnnotationWire.sameContent(item.json, record))

        fun mutated(change: (JSONObject) -> Unit): JSONObject {
            val copy = JSONObject(sent.toString())
            change(copy)
            return copy
        }
        assertFalse(MdAnnotationWire.sameContent(item.json, accepted(mutated { it.put("excerpt", "other") })))
        assertFalse(MdAnnotationWire.sameContent(item.json, accepted(mutated { it.put("color", "green") })))
        assertFalse(MdAnnotationWire.sameContent(item.json, accepted(mutated { it.put("body", "other thought") })))
        assertFalse(MdAnnotationWire.sameContent(item.json, accepted(mutated { it.put("progression", 0.9) })))
        assertFalse(
            MdAnnotationWire.sameContent(
                item.json,
                accepted(mutated { it.put("client_ts", "2023-11-14T22:13:20.123001Z") }),
            ),
        )
        assertFalse(
            MdAnnotationWire.sameContent(
                item.json,
                accepted(mutated { it.put("locator", locatorObject(path = "chapters/99.md")) }),
            ),
        )
        assertFalse(MdAnnotationWire.sameContent(null, record))
        assertFalse(MdAnnotationWire.sameContent("not json", record))
        val dead = accepted(JSONObject().put("id", wire).put("rev", 3).put("seq", 20).put("deleted", true))
        assertFalse(MdAnnotationWire.sameContent(item.json, dead))
    }
}
