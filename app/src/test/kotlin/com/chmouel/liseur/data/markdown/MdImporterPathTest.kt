package com.chmouel.liseur.data.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class MdImporterPathTest {

    @get:Rule
    val temp = TemporaryFolder()

    /**
     * Android spells an app's files `/data/user/0/<pkg>` and `/data/data/<pkg>`.
     * `contained` canonicalizes, so a root left in the other spelling turned every
     * chapter path into a `../` chain that embedded the import's temporary
     * directory: chapter ids changed on each re-import and relative images and
     * links stopped resolving. A symlink reproduces the two spellings on the JVM.
     */
    @Test
    fun measuresContainedFilesAgainstTheCanonicalRoot() {
        val tree = File(temp.root, "real/src/sub").apply { mkdirs() }
        val chapter = File(tree, "chapter.md").apply { writeText("# hi") }
        val link = File(temp.root, "link")
        try {
            Files.createSymbolicLink(link.toPath(), File(temp.root, "real").toPath())
        } catch (error: Exception) {
            assumeNoException(error)
        }
        val root = File(link, "src")

        val resolved = MdImporter.contained(root, "sub/chapter.md")!!
        // The shape of the bug this guards: measured against the other spelling of
        // the same directory, the chapter "escapes" its own book.
        assertTrue(resolved.relativeTo(root).invariantSeparatorsPath.startsWith(".."))
        assertEquals("sub/chapter.md", MdImporter.relativePath(root, resolved))
        assertEquals(chapter.canonicalPath, resolved.canonicalPath)
    }

    @Test
    fun refusesAPathOutsideTheBook() {
        val root = File(temp.root, "src").apply { mkdirs() }
        val outside = File(temp.root, "outside.md").apply { writeText("x") }

        assertThrows(IllegalArgumentException::class.java) {
            MdImporter.relativePath(root, outside)
        }
    }

    @Test
    fun matchesTheLongestStoredPath() {
        val paths = listOf("topic.md", "section/topic.md")

        assertEquals("section/topic.md", MdImporter.matchPath("../../x/src/section/topic.md", paths))
        assertEquals("topic.md", MdImporter.matchPath("../../x/src/topic.md", paths))
        assertNull(MdImporter.matchPath("../../x/src/missing.md", paths))
    }
}
