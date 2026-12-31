package com.chmouel.liseur.reader.progress

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class OpeningLocatorTest {

    @Test
    fun `the saved place answers without the positions index`() {
        val saved = locator("chapter-1.xhtml", progression = 0.4, total = 0.2)

        val found = openingLocatorWithoutPositions(saved, 0.2, listOf("chapter-1.xhtml"))

        assertNotNull(found)
        assertEquals("chapter-1.xhtml", found!!.href.toString())
        assertEquals(0.4, found.locations.progression ?: 0.0, 0.0)
    }

    @Test
    fun `a saved place in another edition is not a place in this book`() {
        val saved = locator("gone.xhtml", progression = 0.4)

        assertNull(openingLocatorWithoutPositions(saved, 0.2, listOf("chapter-1.xhtml")))
    }

    @Test
    fun `no saved place leaves the opening to the first page`() {
        assertNull(openingLocatorWithoutPositions(null, null, listOf("chapter-1.xhtml")))
    }

    private fun locator(href: String, progression: Double? = null, total: Double? = null): Locator {
        val locations = JSONObject()
        progression?.let { locations.put("progression", it) }
        total?.let { locations.put("totalProgression", it) }
        return requireNotNull(
            Locator.fromJSON(
                JSONObject()
                    .put("href", "https://example.com/$href")
                    .put("type", "application/xhtml+xml")
                    .put("locations", locations),
            ),
        )
    }
}
