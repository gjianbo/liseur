package com.chmouel.liseur.data.markdown

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.reader.PublicationContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.shared.util.toUrl
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The package the narration reads.
 *
 * `MdPublicationSpikeTest` proved Readium accepts a hand-built package. This
 * checks the one the app builds: reading order, the uncompressed mimetype, the
 * guessed language, and a stale package never being reused.
 */
@Config(sdk = [35], application = Application::class)
@RunWith(RobolectricTestRunner::class)
class MdPublicationTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val book = MdBook(
        bookId = "b1",
        title = "第一章 引言",
        author = "",
        source = "ZIP",
        rootPath = "/tmp/b1",
        importedAt = 1_700_000_000_000,
    )

    private fun chapter(id: String, order: Int, body: String) = MdChapter(
        chapterId = id,
        bookId = "b1",
        orderSort = order,
        ident = "$id.md",
        title = "第 $order 章",
        level = 1,
        markdown = body,
        html = "<p>$body</p>",
        anchor = "h:$order",
    )

    // Deliberately out of order: the package has to sort by orderSort.
    private val chapters = listOf(
        chapter("c2", 1, "第二章从一句话开始。"),
        chapter("c1", 0, "第一章的第一句。第二句在这里。"),
    )

    private fun publication() = MdPublication(ApplicationProvider.getApplicationContext())

    @Test
    fun `the package is written where it will be looked for`() = runBlocking {
        val file = publication().packageOf(book, chapters)

        assertNotNull(file)
        assertTrue(file!!.isFile)
        assertTrue(file.name.startsWith("b1-"))
        assertTrue(file.name.endsWith(".epub"))
    }

    @Test
    fun `the mimetype is stored, not deflated`() = runBlocking {
        val file = publication().packageOf(book, chapters)!!
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("mimetype")
            assertNotNull(entry)
            assertEquals(ZipEntry.STORED, entry.method)
            assertEquals("application/epub+zip", zip.getInputStream(entry).readBytes().decodeToString())
        }
    }

    @Test
    fun `chapters are in reading order and each is a document`() = runBlocking {
        val file = publication().packageOf(book, chapters)!!
        ZipFile(file).use { zip ->
            val opf = zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readBytes().decodeToString()
            assertTrue("c1 before c2 in the spine", opf.indexOf("c1") < opf.indexOf("c2"))
            assertTrue(opf.contains("media-type=\"application/xhtml+xml\""))
        }
    }

    @Test
    fun `readium opens it and finds the chapters`() = runBlocking {
        val file = publication().packageOf(book, chapters)!!
        val opened = open(file)

        assertEquals(2, opened.readingOrder.size)
        assertEquals("c1.xhtml", opened.readingOrder.first().href.toString().substringAfterLast('/'))
    }

    @Test
    fun `a book with no chapters writes nothing`() = runBlocking {
        assertNull(publication().packageOf(book, emptyList()))
    }

    @Test
    fun `a re-import never reads the old package`() = runBlocking {
        val first = publication().packageOf(book, chapters)!!
        val reimported = publication().packageOf(book.copy(importedAt = 1_700_000_001_000), chapters)!!

        assertTrue(first.name != reimported.name)
        assertTrue(reimported.isFile)
    }

    @Test
    fun `forget takes every package of that book and no other`() = runBlocking {
        val mine = publication().packageOf(book, chapters)!!
        val other = publication().packageOf(book.copy(bookId = "b2", importedAt = 2), chapters)!!

        publication().forget("b1")

        assertTrue(!mine.exists())
        assertTrue(other.exists())
    }

    @Test
    fun `a sentence's selector names the wrapper the reader's page has`() = runBlocking {
        // The reader renders a chapter inside body > main#md-content. Readium
        // writes selectors against the packaged document, so the package has to
        // keep that wrapper or every selector is one level off the real page.
        val file = publication().packageOf(book, chapters)!!
        val opened = open(file)
        val start = opened.locatorFromLink(opened.readingOrder.first())!!
        val sentence = PublicationContext.sentences(opened, start, "zh").next()
        assertNotNull(sentence)
        val selector = sentence!!.selector.orEmpty()
        // Readium names it `#md-content > p`; the page's wrapper has that id,
        // so the quote lookup finds the same block the sentence came from.
        assertTrue("selector was: $selector", selector.startsWith("#md-content"))
    }

    private suspend fun open(epub: File): Publication {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val http = DefaultHttpClient()
        val assets = AssetRetriever(context.contentResolver, http)
        val asset = assets.retrieve(epub.toUrl(isDirectory = false)).getOrNull()!!
        return PublicationOpener(DefaultPublicationParser(context, http, assets, pdfFactory = null))
            .open(asset, allowUserInteraction = false).getOrNull()!!
    }
}
