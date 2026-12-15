package com.chmouel.liseur.data.markdown

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Writes the archive this build exports to a file for the server's tests.
 *
 * The two ends have their own tests and both pass while disagreeing: the
 * reader writes JSON with `JSONObject`, the server decodes it into a Go
 * struct, and a field written as a string where an int is expected is legal on
 * one side and fatal on the other. The only test that catches that is one that
 * hands the server the reader's real bytes, so this task writes them where the
 * Go suite can pick them up (`liseur-sync/internal/gitbook/testdata`).
 *
 * It is a task rather than a plain unit test because the interesting part is
 * the file it leaves behind; the assertions here only guard against it
 * silently writing nothing.
 */
class MdBundleFixtureTest {

    @Test
    fun `the exported archive is written where the server can validate it`() {
        val output = File("build/tmp/bundle-fixture.zip")
        output.parentFile?.mkdirs()

        val root = File("build/tmp/fixture-src").apply { deleteRecursively(); mkdirs() }
        val source = File(root, "src").apply { mkdirs() }
        File(source, "SUMMARY.md").writeText("- [Intro](intro.md)\n  - [Run](Chapter 1.md)\n")
        File(source, "intro.md").writeText("# Intro\n")
        // A space and a capital in a chapter's path, because that is what a
        // GitBook ships and what an href has to survive.
        File(source, "Chapter 1.md").writeText("# Run\n")
        val assets = File(root, "assets").apply { mkdirs() }
        File(assets, "ab12cd34ef56.png").writeText("image bytes")
        File(assets, "cover.png").writeText("cover bytes")

        MdBundleWriter.write(
            MdBundleWriter.Input(
                book = MdBook(
                    bookId = "3c78a38ed674e174",
                    title = "Harness Engineering",
                    author = "Ada Lovelace",
                    source = MdSource.ZIP.name,
                    rootPath = root.absolutePath,
                    coverPath = File(assets, "cover.png").absolutePath,
                    chapterCount = 2,
                    sourceFingerprint = "0123456789abcdef",
                ),
                chapters = listOf(
                    MdChapter(
                        chapterId = "c_aaaaaaaaaaaa",
                        bookId = "3c78a38ed674e174",
                        orderSort = 0,
                        ident = "intro.md",
                        title = "Intro",
                        level = 0,
                        markdown = "# Intro\n",
                        html = "<h1>Intro</h1>" +
                            "<p><a href=\"md://c_bbbbbbbbbbbb#run\">next</a></p>",
                        anchor = "a1",
                    ),
                    MdChapter(
                        chapterId = "c_bbbbbbbbbbbb",
                        bookId = "3c78a38ed674e174",
                        orderSort = 1,
                        ident = "Chapter 1.md",
                        title = "Run",
                        level = 1,
                        markdown = "# Run\n",
                        html = "<h1>Run</h1>",
                        anchor = "a2",
                    ),
                ),
                assets = listOf(
                    MdAsset(
                        bookId = "3c78a38ed674e174",
                        relPath = "ab12cd34ef56.png",
                        filePath = File(assets, "ab12cd34ef56.png").absolutePath,
                        type = "image",
                    ),
                ),
                sourceRoot = source,
                cover = File(assets, "cover.png"),
            ),
            output,
        )

        assertTrue("the fixture was not written", output.isFile)
        assertTrue("the fixture is empty", output.length() > 0)
    }
}
