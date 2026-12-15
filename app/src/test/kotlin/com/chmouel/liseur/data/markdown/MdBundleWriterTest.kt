package com.chmouel.liseur.data.markdown

import java.io.File
import java.util.zip.ZipFile
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The archive is a contract with a server that validates it, so these tests
 * are about the two things a server can check without understanding Markdown:
 * that the bytes are the same every time, and that every path the manifest
 * names is in the archive.
 */
class MdBundleWriterTest {

    private fun tree(root: File): File {
        File(root, "SUMMARY.md").apply { parentFile?.mkdirs() }.writeText(
            "- [Intro](intro.md)\n  - [Run](deploy/run.md)\n",
        )
        File(root, "intro.md").writeText("# Intro\n")
        File(root, "deploy").mkdirs()
        File(root, "deploy/run.md").writeText("# Run\n")
        return root
    }

    private fun assetFile(root: File, name: String): File =
        File(root, "store/$name").apply {
            parentFile?.mkdirs()
            writeText("image bytes")
        }

    private fun input(root: File, cover: File? = null): MdBundleWriter.Input {
        val source = tree(File(root, "src"))
        val assetPath = assetFile(root, "ab12cd34ef56.png")
        return MdBundleWriter.Input(
            book = MdBook(
                bookId = "3c78a38ed674e174",
                title = "Harness Engineering",
                author = "Ada Lovelace",
                source = MdSource.ZIP.name,
                rootPath = root.absolutePath,
                coverPath = cover?.absolutePath,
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
                    html = "<h1>Intro</h1><p><a href=\"md://c_bbbbbbbbbbbb#run\">next</a></p>",
                    anchor = "a1",
                ),
                MdChapter(
                    chapterId = "c_bbbbbbbbbbbb",
                    bookId = "3c78a38ed674e174",
                    orderSort = 1,
                    ident = "deploy/run.md",
                    title = "Run",
                    level = 1,
                    markdown = "# Run\n",
                    html = "<h1>Run</h1><img src=\"ab12cd34ef56.png\">",
                    anchor = "a2",
                ),
            ),
            assets = listOf(
                MdAsset(
                    bookId = "3c78a38ed674e174",
                    relPath = "images/arch.png",
                    filePath = assetPath.absolutePath,
                    type = "image",
                ),
            ),
            sourceRoot = source,
            cover = cover,
        )
    }

    private fun entryNames(bundle: File): List<String> {
        ZipFile(bundle).use { zip ->
            return zip.entries().asSequence().map { it.name }.toList()
        }
    }

    private fun manifestOf(bundle: File): JSONObject {
        ZipFile(bundle).use { zip ->
            val entry = zip.getEntry(MdBundle.MANIFEST)
                ?: error("the archive has no manifest")
            return JSONObject(zip.getInputStream(entry).reader(Charsets.UTF_8).readText())
        }
    }

    private fun rawManifest(bundle: File): String {
        ZipFile(bundle).use { zip ->
            val entry = zip.getEntry(MdBundle.MANIFEST)
                ?: error("the archive has no manifest")
            return zip.getInputStream(entry).reader(Charsets.UTF_8).readText()
        }
    }

    private fun htmlOf(bundle: File, name: String): String {
        ZipFile(bundle).use { zip ->
            val entry = zip.getEntry(name) ?: error("no $name in the archive")
            return zip.getInputStream(entry).reader(Charsets.UTF_8).readText()
        }
    }

    @Test
    fun `two exports of one snapshot are the same bytes`() {
        val root = File.createTempFile("bundle", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            val first = File(root, "first.zip")
            val second = File(root, "second.zip")
            MdBundleWriter.write(input(root), first)
            MdBundleWriter.write(input(root), second)
            assertArrayEquals(
                "a repacked bundle changes the digest and the upload stops being idempotent",
                first.readBytes(),
                second.readBytes(),
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `the manifest names what the archive holds`() {
        val root = File.createTempFile("bundle", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            val bundle = File(root, "book.zip")
            MdBundleWriter.write(input(root), bundle)
            val names = entryNames(bundle)
            val manifest = manifestOf(bundle)

            assertEquals(MdBundle.MANIFEST, names.first())
            assertEquals(MdBundle.FORMAT, manifest.getString("format"))
            assertEquals(1, manifest.getInt("version"))
            assertEquals("Harness Engineering", manifest.getString("title"))
            assertEquals("Ada Lovelace", manifest.getString("author"))
            assertEquals("0123456789abcdef", manifest.getString("source_fingerprint"))

            val chapters = manifest.getJSONArray("chapters")
            assertEquals(2, chapters.length())
            for (index in 0 until chapters.length()) {
                val chapter = chapters.getJSONObject(index)
                assertTrue(
                    "chapter source missing: ${chapter.getString("path")}",
                    names.contains("${MdBundle.SOURCE_DIR}/${chapter.getString("path")}"),
                )
                assertTrue(
                    "chapter html missing: ${chapter.getString("html")}",
                    names.contains("${MdBundle.HTML_DIR}/${chapter.getString("html")}"),
                )
            }

            val assets = manifest.getJSONArray("assets")
            for (index in 0 until assets.length()) {
                val asset = assets.getJSONObject(index)
                assertTrue(
                    "asset missing: ${asset.getString("path")}",
                    names.contains("${MdBundle.ASSETS_DIR}/${asset.getString("path")}"),
                )
            }
            assertTrue(names.contains("${MdBundle.SOURCE_DIR}/${MdBundle.SUMMARY}"))
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * A quoted number here is not a style question: the server decodes
     * `version`, `level` and `order` into ints, and `"1"` fails there while
     * this side's `optInt` accepts it — so the round trip passes and every
     * real upload is refused.
     */
    @Test
    fun `numbers are written as numbers`() {
        val root = File.createTempFile("bundle", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            val bundle = File(root, "book.zip")
            MdBundleWriter.write(input(root), bundle)
            val raw = rawManifest(bundle)
            assertTrue("version is quoted: $raw", raw.contains("\"version\":1"))
            assertFalse("version is quoted: $raw", raw.contains("\"version\":\"1\""))
            assertTrue("level is quoted: $raw", raw.contains("\"level\":0"))
            assertTrue("order is quoted: $raw", raw.contains("\"order\":1"))

            val manifest = JSONObject(raw)
            assertTrue(
                "version decoded as ${manifest.get("version")::class.simpleName}",
                manifest.get("version") is Int,
            )
            val chapter = manifest.getJSONArray("chapters").getJSONObject(1)
            assertTrue(chapter.get("level") is Int)
            assertTrue(chapter.get("order") is Int)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a chapter link stops naming this device's chapter ids`() {
        val root = File.createTempFile("bundle", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            val bundle = File(root, "book.zip")
            MdBundleWriter.write(input(root), bundle)
            val html = htmlOf(bundle, "${MdBundle.HTML_DIR}/${MdBundle.htmlPathOf("intro.md")}")
            assertTrue(
                "the exported HTML still carries a local chapter id: $html",
                html.contains("md://deploy/run.md#run"),
            )
            assertFalse(html.contains("md://c_bbbbbbbbbbbb"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a cover already stored as an asset is not written twice`() {
        val root = File.createTempFile("bundle", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            val cover = assetFile(root, "ab12cd34ef56.png")
            val bundle = File(root, "book.zip")
            MdBundleWriter.write(input(root, cover = cover), bundle)

            val manifest = manifestOf(bundle)
            assertEquals("ab12cd34ef56.png", manifest.getString("cover"))
            val names = entryNames(bundle)
            assertEquals(
                "the cover was stored twice",
                1,
                names.count { it == "${MdBundle.ASSETS_DIR}/ab12cd34ef56.png" },
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a cover from outside the assets is added to both the archive and the manifest`() {
        val root = File.createTempFile("bundle", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            val cover = File(root, "chosen.jpg").apply { writeText("jpeg") }
            val bundle = File(root, "book.zip")
            MdBundleWriter.write(input(root, cover = cover), bundle)

            val manifest = manifestOf(bundle)
            assertEquals("cover.jpg", manifest.getString("cover"))
            val assets = manifest.getJSONArray("assets")
            var declared = false
            for (index in 0 until assets.length()) {
                if (assets.getJSONObject(index).getString("path") == "cover.jpg") declared = true
            }
            assertTrue(
                "the cover the manifest names is not in its asset list, so the server refuses the bundle",
                declared,
            )
            assertTrue(entryNames(bundle).contains("${MdBundle.ASSETS_DIR}/cover.jpg"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a book without a cover omits the field`() {
        val root = File.createTempFile("bundle", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            val bundle = File(root, "book.zip")
            MdBundleWriter.write(input(root), bundle)
            assertNull(manifestOf(bundle).optString("cover").takeIf { it.isNotEmpty() })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `the source paths are the ones the importer would produce`() {
        val root = File.createTempFile("bundle", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            val source = tree(File(root, "src"))
            // A tree whose root sits inside one folder is the other shape an
            // import accepts; both must yield the same relative paths.
            assertEquals(source, bookRootOf(source))
            val nested = File(root, "nested/project")
            tree(nested)
            assertEquals(nested, bookRootOf(File(root, "nested")))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a tree without a summary is rooted at its markdown folder`() {
        val root = File.createTempFile("bundle", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            val src = File(root, "src").apply { mkdirs() }
            val wrapper = File(src, "repo-main").apply { mkdirs() }
            File(wrapper, "00-序章.md").writeText("# 序章\n")
            File(wrapper, "docs").apply { mkdirs() }
            File(wrapper, "docs/duplicate.md").writeText("# Duplicate\n")

            assertEquals(wrapper, bookRootOf(src))

            val flat = File(root, "flat").apply { mkdirs() }
            File(flat, "intro.md").writeText("# Intro\n")
            assertEquals(flat, bookRootOf(flat))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a book without a summary ships one in the bundle, not on disk`() {
        val root = File.createTempFile("bundle", "").let {
            it.delete()
            it.mkdirs()
            it
        }
        try {
            val source = File(root, "src").apply { mkdirs() }
            File(source, "00-序章.md").writeText("# 序章\n")
            File(source, "01-第1章.md").writeText("# 第 1 章\n")
            val input = MdBundleWriter.Input(
                book = MdBook(
                    bookId = "3c78a38ed674e174",
                    title = "FDE 的来路",
                    author = "歪思先森",
                    source = MdSource.ZIP.name,
                    rootPath = root.absolutePath,
                    chapterCount = 2,
                    sourceFingerprint = "0123456789abcdef",
                ),
                chapters = listOf(
                    MdChapter(
                        chapterId = "c_aaaaaaaaaaaa",
                        bookId = "3c78a38ed674e174",
                        orderSort = 0,
                        ident = "00-序章.md",
                        title = "序章",
                        level = 0,
                        markdown = "# 序章\n",
                        html = "<h1>序章</h1>",
                        anchor = "a1",
                    ),
                    MdChapter(
                        chapterId = "c_bbbbbbbbbbbb",
                        bookId = "3c78a38ed674e174",
                        orderSort = 1,
                        ident = "01-第1章.md",
                        title = "第 1 章",
                        level = 1,
                        markdown = "# 第 1 章\n",
                        html = "<h1>第 1 章</h1>",
                        anchor = "a2",
                    ),
                ),
                assets = emptyList(),
                sourceRoot = source,
                cover = null,
            )
            val bundle = File(root, "book.zip")
            MdBundleWriter.write(input, bundle)

            val names = entryNames(bundle)
            assertTrue(
                "the server refuses a bundle whose source has no SUMMARY.md",
                names.contains("${MdBundle.SOURCE_DIR}/${MdBundle.SUMMARY}"),
            )
            assertFalse(
                "the synthesized summary leaked onto the device's tree and moved its fingerprint",
                File(source, MdBundle.SUMMARY).exists(),
            )
            val summary = ZipFile(bundle).use { zip ->
                zip.getInputStream(zip.getEntry("${MdBundle.SOURCE_DIR}/${MdBundle.SUMMARY}"))
                    .reader(Charsets.UTF_8).readText()
            }
            assertTrue(summary, summary.contains("* [序章](00-%E5%BA%8F%E7%AB%A0.md)"))
            assertTrue(summary, summary.contains("  * [第 1 章](01-%E7%AC%AC1%E7%AB%A0.md)"))
        } finally {
            root.deleteRecursively()
        }
    }
}
