package com.chmouel.liseur.data.markdown

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.LiseurDatabase
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Books that are not GitBooks.
 *
 * GitBook defines a book by SUMMARY.md, but an open Markdown book on GitHub
 * usually has none: it ships numbered files, README.md, a merged full-text
 * copy and a website folder beside the chapters. These tests pin the tree
 * inference that lets such a book import, while a SUMMARY.md still wins when
 * one is present.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdImporterMarkdownTest {

    private lateinit var context: Context
    private lateinit var library: LiseurDatabase
    private lateinit var md: MdDatabase

    @Before
    fun open() {
        context = ApplicationProvider.getApplicationContext()
        library = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        md = Room.inMemoryDatabaseBuilder(context, MdDatabase::class.java).build()
    }

    @After
    fun close() {
        library.close()
        md.close()
    }

    private suspend fun import(files: Map<String, String>, sourceUrl: String? = null): MdImporter.Result.Ok {
        val archive = File(context.cacheDir, "book-${System.nanoTime()}.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            for ((path, content) in files) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        val result = MdImporter(context, library.bookDao(), md).importZip(archive, sourceUrl = sourceUrl)
        archive.delete()
        assertTrue("import failed: $result", result is MdImporter.Result.Ok)
        return result as MdImporter.Result.Ok
    }

    @Test
    fun `refreshing a published GitHub source preserves the old edition`() = runBlocking {
        val url = "https://github.com/example/book"
        val files = mapOf("README.md" to "# A book\n\nFirst edition")
        val changed = mapOf("README.md" to "# A book\n\nSecond edition")
        val first = import(files, url)
        val firstBook = requireNotNull(md.books().get(first.bookId)).copy(bundleSha256 = "published-sha")
        md.books().upsert(firstBook)
        val chapter = md.chapters().list(first.bookId).single()
        md.progress().upsert(MdProgress(first.bookId, chapter.chapterId, null))

        assertEquals(first.bookId, import(files, url).bookId)
        val second = import(changed, url)

        assertTrue(first.bookId != second.bookId)
        assertEquals(firstBook, md.books().get(first.bookId))
        assertTrue(md.chapters().list(first.bookId).single().markdown.contains("First edition"))
        assertEquals(chapter.chapterId, md.progress().get(first.bookId)?.chapterId)
        assertEquals(second.bookId, import(changed, url).bookId)
    }

    @Test
    fun `a numbered book imports without a summary and ignores its site copy`() = runBlocking {
        val result = import(
            mapOf(
                "where-fde-came-from-main/00-序章-开场.md" to "# 序章：开场\n\n正文\n",
                "where-fde-came-from-main/01-第1章-起步.md" to "# 第 1 章：起步\n",
                "where-fde-came-from-main/10-第10章-收尾.md" to "# 第 10 章：收尾\n",
                "where-fde-came-from-main/FDE的来路-全文.md" to "# FDE 的来路\n\n合并全文\n",
                "where-fde-came-from-main/README.md" to "# 《FDE 的来路》\n\n歪思先森 著 · 免费开放全文\n",
                "where-fde-came-from-main/CONTRIBUTING.md" to "# 贡献指南\n",
                "where-fde-came-from-main/cover.png" to "png",
                "where-fde-came-from-main/docs/chapters/database-and-erp.md" to
                    "---\ntitle: \"第 1 章 · 先把发生过的事记下来\"\nlayout: chapter\n---\n\n# 重复\n",
            ),
        )

        assertEquals(3, result.chapters)
        val book = md.books().get(result.bookId)!!
        assertEquals("《FDE 的来路》", book.title)
        assertEquals("歪思先森", book.author)
        assertTrue(book.coverPath?.endsWith("cover.png") == true)

        val chapters = md.chapters().list(result.bookId).sortedBy { it.orderSort }
        assertEquals(
            listOf("00-序章-开场.md", "01-第1章-起步.md", "10-第10章-收尾.md"),
            chapters.map { it.ident },
        )
        assertEquals(
            listOf("序章：开场", "第 1 章：起步", "第 10 章：收尾"),
            chapters.map { it.title },
        )
    }

    @Test
    fun `a summary with navigation labels keeps each chapter`() = runBlocking {
        val result = import(
            mapOf(
                "SUMMARY.md" to "- [Intro](intro.md \"导航标签\")\n- [Next](<next part.md>)\n",
                "intro.md" to "# Intro\n",
                "next part.md" to "# Next\n",
            ),
        )

        val chapters = md.chapters().list(result.bookId).sortedBy { it.orderSort }
        assertEquals(listOf("intro.md", "next part.md"), chapters.map { it.ident })
        assertEquals(listOf("Intro", "Next"), chapters.map { it.title })
    }

    @Test
    fun `a folder without numbering falls back to the top-level Markdown`() = runBlocking {
        val result = import(
            mapOf(
                "book/guide.md" to "---\ntitle: \"Guide from front matter\"\n---\n\nbody\n",
                "book/intro.md" to "# Introduction\n",
                "book/CONTRIBUTING.md" to "# Contribute\n",
            ),
        )

        val chapters = md.chapters().list(result.bookId).sortedBy { it.orderSort }
        assertEquals(listOf("guide.md", "intro.md"), chapters.map { it.ident })
        assertEquals(listOf("Guide from front matter", "Introduction"), chapters.map { it.title })
    }

    @Test
    fun `chapters living only in folders are walked in natural path order`() = runBlocking {
        val result = import(
            mapOf(
                "repo-main/part-2/01-later.md" to "# Later\n",
                "repo-main/part-1/02-second.md" to "# Second\n",
                "repo-main/part-1/10-tenth.md" to "# Tenth\n",
                "repo-main/LICENSE.md" to "# License\n",
            ),
        )

        val chapters = md.chapters().list(result.bookId).sortedBy { it.orderSort }
        assertEquals(
            listOf("part-1/02-second.md", "part-1/10-tenth.md", "part-2/01-later.md"),
            chapters.map { it.ident },
        )
        assertEquals(listOf("Second", "Tenth", "Later"), chapters.map { it.title })
    }
}
