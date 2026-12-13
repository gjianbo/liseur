package com.chmouel.liseur.data.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MdImporterCoverTest {

    private val book = listOf(
        "README.md",
        "images/zebra.png",
        "assets/banner.jpg",
        "notes/diagram.svg",
    )

    @Test
    fun prefersAnImageAtTheRoot() {
        assertEquals("cover.jpg", MdImporter.firstCoverImage(book + "cover.jpg"))
    }

    @Test
    fun fallsBackToFilenameOrderWithoutARootImage() {
        assertEquals("assets/banner.jpg", MdImporter.firstCoverImage(book))
    }

    @Test
    fun usesPathToBreakFilenameTies() {
        val paths = listOf("b/logo.png", "a/logo.png")

        assertEquals("a/logo.png", MdImporter.firstCoverImage(paths))
    }

    @Test
    fun returnsNullWithoutImages() {
        assertNull(MdImporter.firstCoverImage(listOf("README.md", "SUMMARY.md")))
    }
}
