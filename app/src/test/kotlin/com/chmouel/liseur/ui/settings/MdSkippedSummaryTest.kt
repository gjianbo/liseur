package com.chmouel.liseur.ui.settings

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.R
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The settings summary line for skipped Markdown positions: when it shows,
 * what it counts, and that all nine locales carry the text.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdSkippedSummaryTest {

    private val plural = Regex(
        """<plurals name="server_md_positions_skipped">(.*?)</plurals>""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val item = Regex("""<item quantity="([^"]+)">""")

    @Test
    fun `the skipped positions line is shown only when the count is positive`() {
        assertFalse(mdSkippedLineVisible(0))
        assertFalse(mdSkippedLineVisible(-1))
        assertTrue(mdSkippedLineVisible(1))
        assertTrue(mdSkippedLineVisible(7))
        assertEquals(0, ServerAccountUiState().mdPositionsSkipped)
    }

    @Test
    fun `every locale carries the skipped positions plural with its quantities`() {
        val expected = mapOf(
            "values" to setOf("one", "other"),
            "values-fr" to setOf("one", "other"),
            "values-cs" to setOf("one", "few", "many", "other"),
            "values-es" to setOf("one", "other"),
            "values-ru" to setOf("one", "few", "many", "other"),
            "values-it" to setOf("one", "other"),
            "values-de" to setOf("one", "other"),
            "values-pt" to setOf("one", "other", "many"),
            "values-b+zh+Hans" to setOf("other"),
        )
        for ((dir, quantities) in expected) {
            val file = File("src/main/res/$dir/strings.xml")
            assertTrue("missing $file", file.isFile)
            val text = file.readText()
            val block = plural.find(text)?.groupValues?.get(1)
            assertNotNull("$dir has no server_md_positions_skipped plural", block)
            val found = item.findAll(block!!).map { it.groupValues[1] }.toSet()
            assertEquals("$dir quantities", quantities, found)
            assertTrue("$dir should interpolate the count", block.contains("%1\$d"))
        }
        val chinese = File("src/main/res/values-b+zh+Hans/strings.xml").readText()
        assertTrue(chinese.contains("Markdown 位置：%1\$d 条已跳过（本机这本书里找不到对应章节）"))
    }

    @Test
    fun `the skipped positions plural resolves in every locale`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val locales = listOf(
            Triple("en", "skipped", "skipped"),
            Triple("fr", "ignorée", "ignorées"),
            Triple("cs", "Přeskočena", "Přeskočeno"),
            Triple("es", "omitida", "omitidas"),
            Triple("ru", "Пропущена", "Пропущено"),
            Triple("it", "saltata", "saltate"),
            Triple("de", "übersprungen", "übersprungen"),
            Triple("pt-BR", "ignorada", "ignoradas"),
            Triple("zh-Hans", "已跳过", "已跳过"),
        )
        for ((tag, oneFragment, manyFragment) in locales) {
            val config = Configuration(context.resources.configuration)
            config.setLocale(Locale.forLanguageTag(tag))
            val localized = context.createConfigurationContext(config)
            val one = localized.resources.getQuantityString(R.plurals.server_md_positions_skipped, 1, 1)
            val many = localized.resources.getQuantityString(R.plurals.server_md_positions_skipped, 5, 5)
            assertTrue("$tag one should carry the count: $one", one.contains("1"))
            assertTrue("$tag many should carry the count: $many", many.contains("5"))
            assertTrue("$tag one should be its own translation: $one", one.contains(oneFragment))
            assertTrue("$tag many should be its own translation: $many", many.contains(manyFragment))
            assertFalse("$tag text should not be empty", many.isBlank())
        }
    }
}
