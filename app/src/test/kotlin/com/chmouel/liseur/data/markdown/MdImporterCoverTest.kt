package com.chmouel.liseur.data.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MdImporterCoverTest {

    @Test
    fun picksFirstImageByFilename() {
        val paths = listOf(
            "README.md",
            "images/zebra.png",
            "assets/banner.jpg",
            "cover.jpg",
            "notes/diagram.svg",
        )

        assertEquals("assets/banner.jpg", MdImporter.firstCoverImage(paths))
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
