package com.chmouel.liseur.ui.markdown

import com.chmouel.liseur.data.settings.ReaderPrefs
import com.chmouel.liseur.data.settings.ReaderTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * What forces the Markdown reader to reload its page.
 *
 * A chapter is one page, so a reload loses the reader's place. Highlights are
 * the one thing that changes while reading without changing the text, so they
 * are painted into the live document instead — and must therefore stay out of
 * the reload key. Someone putting them back would make every highlight jump the
 * reader to the top of the chapter again, which is exactly what this pins.
 */
class MdPageKeyTest {

    private fun state(
        chapterId: String? = "ch-1",
        html: String? = "<p>text</p>",
        theme: ReaderTheme = ReaderTheme.LIGHT,
        marks: List<String> = emptyList(),
        typography: MdTypography = MdTypography.of(ReaderPrefs()),
    ) = MdReaderUiState(
        currentChapterId = chapterId,
        currentHtml = html,
        assetDir = File("/tmp/assets"),
        typography = typography,
        theme = theme,
        marks = marks,
    )

    @Test
    fun aNewHighlightDoesNotReloadThePage() {
        assertEquals(state().pageKey, state(marks = listOf("a passage")).pageKey)
    }

    @Test
    fun removingEveryHighlightDoesNotReloadThePage() {
        assertEquals(
            state(marks = listOf("a passage", "another")).pageKey,
            state(marks = emptyList()).pageKey,
        )
    }

    @Test
    fun aDifferentChapterReloads() {
        assertNotEquals(state(chapterId = "ch-1").pageKey, state(chapterId = "ch-2").pageKey)
    }

    @Test
    fun differentHtmlReloads() {
        assertNotEquals(state(html = "<p>one</p>").pageKey, state(html = "<p>two</p>").pageKey)
    }

    @Test
    fun anotherThemeDoesNotReloadThePage() {
        // The colours are custom properties too, so picking a dark page at
        // midnight repaints the document instead of replacing it.
        assertEquals(
            state(theme = ReaderTheme.LIGHT).pageKey,
            state(theme = ReaderTheme.DARK).pageKey,
        )
    }

    @Test
    fun aNewFontFaceReloadsThePage() {
        // A face the page was never told about cannot be named by its stylesheet:
        // a newly imported font needs a new document to get its @font-face.
        assertNotEquals(
            state().pageKey,
            state(
                typography = MdTypography.of(ReaderPrefs()).copy(
                    fontFaces = listOf(MdFontFace("Literata", "/fonts/Literata.ttf", false, 200, 900)),
                ),
            ).pageKey,
        )
    }

    @Test
    fun aBiggerFontDoesNotReloadThePage() {
        // Size, spacing and margins are CSS custom properties on the live
        // document. Reloading for them would show the new size from the top of
        // the chapter, which is the same loss the highlight fix removed.
        assertEquals(
            state(typography = MdTypography.of(ReaderPrefs())).pageKey,
            state(typography = MdTypography.of(ReaderPrefs(fontSize = 2.0))).pageKey,
        )
    }
}
