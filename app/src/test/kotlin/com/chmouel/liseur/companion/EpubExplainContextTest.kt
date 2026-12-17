package com.chmouel.liseur.companion

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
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
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The EPUB side of the explainer's document: the text of the file a place sits in. */
@Config(sdk = [35], application = Application::class)
@RunWith(RobolectricTestRunner::class)
class EpubExplainContextTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the chapter text is the selected file and not the files around it`() = runBlocking {
        val publication = openPublication(File(folder.root, "explain.epub").also(::writeBook))
        try {
            val two = publication.locatorFromLink(publication.readingOrder[1])!!
            val text = epubChapterText(publication, two)!!
            assertTrue("Mira TWO meets Tobin." in text)
            assertTrue("Mira TWO keeps the ledger." in text)
            assertFalse("Mira ONE" in text)
            assertFalse("Mira THREE" in text)

            val one = publication.locatorFromLink(publication.readingOrder[0])!!
            val first = epubChapterText(publication, one)!!
            assertTrue("Mira ONE walks to the mill." in first)
            assertFalse("Mira TWO" in first)
        } finally {
            publication.close()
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

    private fun page(vararg paragraphs: String) =
        """<?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml"><head><title>t</title></head><body>
        ${paragraphs.joinToString("\n")}
        </body></html>"""

    private fun writeBook(target: File) {
        val spine = listOf("one", "two", "three")
        val pages = mapOf(
            "one" to page("<p>Mira ONE walks to the mill.</p>"),
            "two" to page("<p>Mira TWO meets Tobin.</p>", "<p>Mira TWO keeps the ledger.</p>"),
            "three" to page("<p>Mira THREE leaves.</p>"),
        )
        ZipOutputStream(target.outputStream()).use { zip ->
            val mimetype = "application/epub+zip".toByteArray()
            zip.setMethod(ZipOutputStream.STORED)
            zip.putNextEntry(ZipEntry("mimetype").apply {
                size = mimetype.size.toLong()
                compressedSize = mimetype.size.toLong()
                crc = CRC32().apply { update(mimetype) }.value
            })
            zip.write(mimetype)
            zip.closeEntry()
            zip.setMethod(ZipOutputStream.DEFLATED)
            fun put(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray())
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
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id" xml:lang="en">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="id">urn:uuid:5b1e2a0c-1111-4222-8333-444455556667</dc:identifier>
                    <dc:title>Chapters</dc:title>
                    <dc:language>en</dc:language>
                    <meta property="dcterms:modified">2020-01-01T00:00:00Z</meta>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/>
                    ${spine.joinToString("\n") { """<item id="$it" href="$it.xhtml" media-type="application/xhtml+xml"/>""" }}
                  </manifest>
                  <spine>
                    ${spine.joinToString("\n") { """<itemref idref="$it"/>""" }}
                  </spine>
                </package>""",
            )
            put(
                "OEBPS/nav.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body>
                <nav epub:type="toc"><ol>
                ${spine.joinToString("\n") { """<li><a href="$it.xhtml">$it</a></li>""" }}
                </ol></nav></body></html>""",
            )
            for ((name, body) in pages) put("OEBPS/$name.xhtml", body)
        }
    }
}
