package com.chmouel.liseur.ui.markdown

import com.chmouel.liseur.data.settings.ReaderTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MdHighlightCssTest {

    private val literalRule =
        Regex("""^::highlight\(md-yellow\) \{ background-color:#[0-9a-f]{6}; color:#[0-9a-f]{6}; \}$""")

    @Test
    fun `yellow highlight colours are literal so old WebViews paint them`() {
        for (theme in listOf(ReaderTheme.LIGHT, ReaderTheme.DARK)) {
            val css = mdHighlightCss(theme)
            assertTrue(css, literalRule.matches(css))
            assertFalse(css, css.contains("var("))
            assertFalse(css, css.contains("inherit"))
        }
    }

    @Test
    fun `light and dark yellow highlights keep their own colours`() {
        val light = mdHighlightCss(ReaderTheme.LIGHT)
        val dark = mdHighlightCss(ReaderTheme.DARK)
        assertNotEquals(light, dark)
        assertTrue(light, light.contains("background-color:#ffe08a"))
        assertTrue(dark, dark.contains("background-color:#7a5c1e"))
    }
}
