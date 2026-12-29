package com.chmouel.liseur.ui.markdown

import com.chmouel.liseur.data.markdown.MdAnchorRef
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.javascript.Context

/**
 * Synced-in marks are painted only where their own anchor or quoted block
 * says, never over the same words elsewhere in the chapter. The page's
 * `rangeFor` is exercised in a small JS harness, and the range payload is
 * checked for the flag that tells it so; local marks keep the old fallback.
 */
class MdMarkExactnessTest {

    private val rangeForSource: String by lazy {
        val source = MdWebView.LOCATION_JS
        val start = source.indexOf("function rangeFor(")
        require(start >= 0) { "rangeFor is missing from the location script" }
        var depth = 0
        var seenBrace = false
        var end = start
        while (end < source.length) {
            when (source[end]) {
                '{' -> {
                    depth++
                    seenBrace = true
                }
                '}' -> {
                    depth--
                    if (seenBrace && depth == 0) break
                }
            }
            end++
        }
        require(seenBrace) { "rangeFor has no body" }
        source.substring(start, end + 1)
    }

    /** Runs the real page `rangeFor` with stubs and reports which range it chose. */
    private fun runRangeFor(
        anchorText: String?,
        quote: Boolean,
        nearby: Boolean,
        exact: Boolean?,
        highlight: String = "wanted",
    ): String {
        val rangeExpr = anchorText?.let {
            "{ name: 'anchor', toString: function () { return ${JSONObject.quote(it)}; } }"
        } ?: "null"
        val exactArg = if (exact == null) "" else ", $exact"
        val fixture = """
            var anchorRange = $rangeExpr;
            var quoteObj = { name: 'quote', toString: function () { return 'quoted'; } };
            var nearbyObj = { name: 'nearby', toString: function () { return 'nearby'; } };
            var quoteRange = ${if (quote) "quoteObj" else "null"};
            var nearbyRange = ${if (nearby) "nearbyObj" else "null"};
            var nearbyCalls = 0;
            function squash(text) { return (text || '').replace(/\s+/g, ''); }
            function rangeAt(anchor) { return anchorRange; }
            function quoteAt(selector, before, highlight, after) { return quoteRange; }
            function nearby(text) { nearbyCalls++; return nearbyRange; }
            $rangeForSource
            var __result = rangeFor(
                'r:10:20', 'body > p:nth-of-type(1)', 'before', ${JSONObject.quote(highlight)}, 'after'$exactArg
            );
            [__result === null ? 'null' : __result.name, nearbyCalls].join(':');
        """.trimIndent()
        val context = Context.enter()
        try {
            val scope = context.initStandardObjects()
            return context.evaluateString(scope, fixture, "MdMarkExactnessTest.js", 1, null).toString()
        } finally {
            Context.exit()
        }
    }

    @Test
    fun `a local mark still falls back to the whole chapter search`() {
        assertEquals("nearby:1", runRangeFor("different", quote = false, nearby = true, exact = null))
        assertEquals("nearby:1", runRangeFor("different", quote = false, nearby = true, exact = false))
    }

    @Test
    fun `an exact mark never falls back to searching the whole chapter`() {
        assertEquals("null:0", runRangeFor("different", quote = false, nearby = true, exact = true))
        assertEquals("null:0", runRangeFor("different", quote = false, nearby = false, exact = true))
    }

    @Test
    fun `an exact mark lands on its anchor when it still reads the stored passage`() {
        assertEquals("anchor:0", runRangeFor("wanted", quote = false, nearby = true, exact = true))
    }

    @Test
    fun `an anchor still matches when only the line breaks between blocks differ`() {
        assertEquals(
            "anchor:0",
            runRangeFor(
                "first line\nsecond line",
                quote = false,
                nearby = true,
                exact = true,
                highlight = "first line\n\nsecond line",
            ),
        )
    }

    @Test
    fun `an exact mark lands on its quoted block when the anchor moved but the block did not`() {
        assertEquals("quote:0", runRangeFor("different", quote = true, nearby = true, exact = true))
    }

    @Test
    fun `the range payload marks synced-in rows exact only`() {
        val local = MdVisualMark("r:1:2", "passage", "YELLOW", MdAnchorRef(), exactOnly = false)
        val inbound = MdVisualMark(
            "r:3:4", "other", null,
            MdAnchorRef(selector = "body > p:nth-of-type(2)", before = "b", after = "a"),
            exactOnly = true,
        )
        val array = JSONArray(mdRangesJson(listOf(local, inbound)))
        val one = array.getJSONObject(0)
        assertEquals("r:1:2", one.getString("anchor"))
        assertEquals("YELLOW", one.getString("tint"))
        assertFalse("a local mark does not carry the exact flag", one.has("exact"))
        val two = array.getJSONObject(1)
        assertTrue("a synced-in mark is exact", two.getBoolean("exact"))
        assertEquals("body > p:nth-of-type(2)", two.getString("selector"))
    }
}
