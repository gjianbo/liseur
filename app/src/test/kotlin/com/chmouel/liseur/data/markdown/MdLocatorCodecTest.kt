package com.chmouel.liseur.data.markdown

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The position payload, against the two things that break it in the field:
 * a chapter whose local id differs on the other device, and a payload that has
 * to get smaller to fit the server's limit.
 */
class MdLocatorCodecTest {

    private fun locator() = MdLocator(
        path = "chapter/03-deploy.md",
        anchor = "b:17:0.160000",
        chapterFraction = 0.16,
        selector = "p:nth-child(7)",
        quote = MdLocatorQuote(before = "上文", highlight = "定位文本", after = "下文"),
    )

    @Test
    fun `a position survives the round trip`() {
        val encoded = MdLocatorCodec.encode(locator())
        assertNotNull(encoded)
        assertEquals(locator(), MdLocatorCodec.decode(encoded))
    }

    @Test
    fun `numbers are written as numbers`() {
        // The server only checks the bytes, but the pull side reads `v` as an
        // int, and a quoted number there is the bug this whole format just had
        // in the bundle manifest.
        val json = JSONObject(MdLocatorCodec.encode(locator())!!)
        assertTrue(json.get("v") is Int)
        assertTrue(json.get("chapter_fraction") is Number)
    }

    @Test
    fun `a device with different chapter ids still finds the same chapter`() {
        // Device A names its chapter by an id derived from A's book id.
        val mine = listOf(
            MdChapter("c_aaaaaaaaaaaa", "bA", ident = "intro.md", title = "Intro",
                markdown = "", html = "", anchor = "a"),
            MdChapter("c_bbbbbbbbbbbb", "bA", ident = "chapter/03-deploy.md", title = "Deploy",
                markdown = "", html = "", anchor = "b"),
        )
        // Device B, same book, different ids.
        val theirs = listOf(
            mine[0].copy(chapterId = "c_ffffffffffff", bookId = "bB"),
            mine[1].copy(chapterId = "c_eeeeeeeeeeee", bookId = "bB"),
        )

        val decoded = MdLocatorCodec.decode(MdLocatorCodec.encode(locator())!!)!!
        assertEquals("c_bbbbbbbbbbbb", decoded.chapterIn(mine)?.chapterId)
        assertEquals("c_eeeeeeeeeeee", decoded.chapterIn(theirs)?.chapterId)
        assertNotNull(decoded.chapterIn(theirs))
        // Even so, the anchor and the words are untouched: that is what the
        // reader uses to land on the paragraph.
        assertEquals("b:17:0.160000", decoded.anchor)
        assertEquals("定位文本", decoded.quote?.highlight)
    }

    @Test
    fun `a path the book does not have resolves to nothing`() {
        val decoded = MdLocatorCodec.decode(MdLocatorCodec.encode(locator())!!)!!
        assertNull(decoded.chapterIn(listOf(MdChapter("c_1", "b", ident = "other.md",
            title = "", markdown = "", html = "", anchor = "a"))))
    }

    @Test
    fun `a version this build does not know is not guessed at`() {
        val future = """{"type":"md","v":2,"path":"a.md","anchor":"b:0:0"}"""
        assertNull(MdLocatorCodec.decode(future))
    }

    @Test
    fun `another reader's locator is not mistaken for one of these`() {
        val readium = """{"href":"/x.epub","type":"application/epub+zip","locations":{}}"""
        assertNull(MdLocatorCodec.decode(readium))
        assertNull(MdLocatorCodec.decode(""))
        assertNull(MdLocatorCodec.decode(null))
        assertNull(MdLocatorCodec.decode("not json"))
    }

    @Test
    fun `a payload with no path is refused`() {
        assertNull(MdLocatorCodec.decode("""{"type":"md","v":1}"""))
    }

    @Test
    fun `a quote with no passage is dropped rather than searching for nothing`() {
        val decoded = MdLocatorCodec.decode(
            """{"type":"md","v":1,"path":"a.md","selector":"p:nth-child(2)",
               "quote":{"before":"x","highlight":"","after":"y"}}""",
        )!!
        assertNull(decoded.quote)
        assertEquals("p:nth-child(2)", decoded.selector)
    }

    @Test
    fun `an oversized quote is given up before the path is`() {
        val heavy = locator().copy(
            quote = MdLocatorQuote(
                before = "前".repeat(4_000),
                highlight = "段".repeat(4_000),
                after = "后".repeat(4_000),
            ),
        )
        val encoded = MdLocatorCodec.encode(heavy, maxBytes = 4 * 1024)!!
        assertTrue(encoded.toByteArray(Charsets.UTF_8).size <= 4 * 1024)

        val decoded = MdLocatorCodec.decode(encoded)!!
        assertEquals("chapter/03-deploy.md", decoded.path)
        assertEquals("b:17:0.160000", decoded.anchor)
        assertTrue("the passage should be shortened, not emptied",
            (decoded.quote?.highlight ?: "").isNotEmpty())
    }

    @Test
    fun `a shortened passage is still valid text`() {
        // Half a surrogate pair is not a string; cutting on chars would produce
        // one and the far end would decode it as a replacement character.
        val original = "\uD83D\uDE00".repeat(500)
        val encoded = MdLocatorCodec.encode(
            locator().copy(quote = MdLocatorQuote(highlight = original)),
            maxBytes = 400,
        )!!
        val highlight = MdLocatorCodec.decode(encoded)?.quote?.highlight.orEmpty()

        assertTrue(highlight.isNotEmpty())
        assertTrue("truncation split a character: $highlight", original.startsWith(highlight))
        assertTrue("the payload carried a replacement character", '\uFFFD' !in highlight)
    }

    @Test
    fun `a position that cannot fit is not sent at all`() {
        assertNull(MdLocatorCodec.encode(locator(), maxBytes = 20))
    }

    @Test
    fun `a blank path is not encodable`() {
        assertNull(MdLocatorCodec.encode(locator().copy(path = "")))
    }

    @Test
    fun `book progression is the reader's own formula`() {
        val position = locator().copy(chapterFraction = 0.5)
        assertEquals(0.375, MdLocatorCodec.progression(position, chapterIndex = 1, chapterCount = 4), 1e-9)
        assertEquals(0.0, MdLocatorCodec.progression(position, 0, 0), 1e-9)
        // A stored fraction outside 0..1 must not put the shelf past 100%.
        assertEquals(1.0, MdLocatorCodec.progression(position.copy(chapterFraction = 4.0), 3, 4), 1e-9)
    }

    @Test
    fun `a stored position becomes a locator`() {
        val progress = MdProgress(
            bookId = "b1",
            chapterId = "c_1",
            anchor = "b:21:0.9",
            selector = "p:nth-child(3)",
            quoteBefore = "前",
            quoteHighlight = "选中",
            quoteAfter = "后",
            chapterFraction = 0.375,
        )
        val built = MdLocatorCodec.of(progress, "chapter/02.md")
        assertEquals("chapter/02.md", built.path)
        assertEquals(0.375, built.chapterFraction, 1e-9)
        assertEquals(MdLocatorQuote("前", "选中", "后"), built.quote)
    }

    @Test
    fun `a heading anchor says nothing about progress`() {
        val progress = MdProgress(bookId = "b", chapterId = "c", anchor = "h:intro")
        val built = MdLocatorCodec.of(progress, "a.md")
        assertEquals(0.0, built.chapterFraction, 1e-9)
        assertNull(built.quote)
        // The anchor itself still travels: it is what opens the chapter.
        assertEquals("h:intro", built.anchor)
    }

    @Test
    fun `a legacy position without a fraction falls back to its block anchor`() {
        val progress = MdProgress(bookId = "b", chapterId = "c", anchor = "b:7:0.5")

        assertEquals(0.5, MdLocatorCodec.legacyChapterFraction(progress), 1e-9)
        assertEquals(0.5, MdLocatorCodec.of(progress, "a.md").chapterFraction, 1e-9)
    }

    @Test
    fun `a position with no anchor still encodes`() {
        val decoded = MdLocatorCodec.decode(MdLocatorCodec.encode(
            locator().copy(anchor = null, selector = null, quote = null),
        )!!)!!
        assertNull(decoded.anchor)
        assertEquals("chapter/03-deploy.md", decoded.path)
    }
}
