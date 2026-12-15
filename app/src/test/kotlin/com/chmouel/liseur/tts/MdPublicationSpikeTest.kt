package com.chmouel.liseur.tts

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.reader.PublicationContext
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
 * Whether a Markdown book can be handed to the EPUB reader's narration.
 *
 * The plan is to package a Markdown book's chapters as a publication, hand it to
 * `SpeechReadAloud`, and let the whole EPUB narration — session, service,
 * notification, checkpoints — read it (ADR 86). Everything above the page is
 * shared that way; the only question this file answers is whether Readium
 * accepts such a publication at all, and whether it can cut Markdown-shaped
 * Chinese prose into sentences where the reader can find them again.
 *
 * A spike: it reads a publication built the same way the reader would build one.
 */
@Config(sdk = [35], application = Application::class)
@RunWith(RobolectricTestRunner::class)
class MdPublicationSpikeTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** The shape a Markdown chapter has: headings, paragraphs, repeated lines. */
    private val firstChapterBody = """
        <h1>第一章 丝路起点</h1>
        <p>北方的初冬，风里混着铁锈和雪的味道，站在城墙上能看见远处的铁路。</p>
        <p>那是虚构出来的地方，故事里的人物一边赶路，一边用纸笔记下路上的见闻。</p>
        <p>重复的句子。这一行是重复的句子。</p>
        <p>别的段落从这里开始，也在这里结束。</p>
        <p>重复的句子。这一行是重复的句子。</p>
    """.trimIndent()

    private val secondChapterBody = """
        <h1>第二章 作为燃料的数据</h1>
        <p>下一章从一句话开始，这句话要等到播放时才应当被读到。</p>
    """.trimIndent()

    private fun writeEpub(target: File) {
        ZipOutputStream(target.outputStream()).use { zip ->
            val mimetype = "application/epub+zip".toByteArray()
            zip.setMethod(ZipOutputStream.STORED)
            zip.putNextEntry(
                ZipEntry("mimetype").apply {
                    size = mimetype.size.toLong()
                    compressedSize = mimetype.size.toLong()
                    crc = CRC32().apply { update(mimetype) }.value
                },
            )
            zip.write(mimetype)
            zip.closeEntry()
            zip.setMethod(ZipOutputStream.DEFLATED)
            fun put(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put(
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>""",
            )
            put(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id" xml:lang="zh">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="id">urn:uuid:aa11bb22-cc33-4455-8899-aabbccddeeff</dc:identifier>
                    <dc:title>Markdown 书</dc:title>
                    <dc:language>zh-Hans</dc:language>
                    <meta property="dcterms:modified">2020-01-01T00:00:00Z</meta>
                  </metadata>
                  <manifest>
                    <item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="c2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="c1"/>
                    <itemref idref="c2"/>
                  </spine>
                </package>""",
            )
            put(
                "OEBPS/c1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <head><title>第一章</title></head>
                  <body>$firstChapterBody</body>
                </html>""",
            )
            put(
                "OEBPS/c2.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <head><title>第二章</title></head>
                  <body>$secondChapterBody</body>
                </html>""",
            )
        }
    }

    private suspend fun openPublication(epub: File): Publication {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val http = DefaultHttpClient()
        val assets = AssetRetriever(context.contentResolver, http)
        val asset = assets.retrieve(epub.toUrl(isDirectory = false)).getOrNull()!!
        return PublicationOpener(DefaultPublicationParser(context, http, assets, pdfFactory = null))
            .open(asset, allowUserInteraction = false).getOrNull()!!
    }

    @Test
    fun `a packaged markdown book is a publication Readium will read`() = runBlocking {
        val epub = File(folder.root, "md.epub").also(::writeEpub)
        val publication = openPublication(epub)

        assertEquals(2, publication.readingOrder.size)
        assertEquals("zh-Hans", publication.metadata.languages.firstOrNull())
        assertNotNull(publication.locatorFromLink(publication.readingOrder[0]))
    }

    @Test
    fun `its Chinese prose is cut into sentences that can be found again`() = runBlocking {
        val epub = File(folder.root, "md.epub").also(::writeEpub)
        val publication = openPublication(epub)
        val start = publication.locatorFromLink(publication.readingOrder[0])!!

        val sentences = PublicationContext.sentences(publication, start, "zh")
        val first = sentences.next() ?: error("no sentence at the chapter's head")

        assertTrue(
            "first sentence was: ${first.text}",
            first.text.contains("北方的初冬") || first.text.contains("第一章"),
        )
        // The pair the Markdown page needs: which chapter, and which block.
        assertNotNull("a sentence has to name its resource", first.href)
        assertTrue("the resource has to be one of ours", first.href.contains("c1"))
    }

    @Test
    fun `reading on walks the chapter and then the next one`() = runBlocking {
        val epub = File(folder.root, "md.epub").also(::writeEpub)
        val publication = openPublication(epub)
        val start = publication.locatorFromLink(publication.readingOrder[0])!!

        val sentences = PublicationContext.sentences(publication, start, "zh")
        val seen = mutableListOf<String>()
        repeat(12) { sentences.next()?.let { seen += it.text } }

        // The chapter has five paragraphs; the twelfth read has to be in the
        // second chapter, which is what makes listening across chapters work.
        assertTrue("read ${seen.size} sentences", seen.size >= 6)
        assertTrue(
            "never reached the next chapter: $seen",
            seen.any { it.contains("下一章") },
        )
    }
}
