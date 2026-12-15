package com.chmouel.liseur.ui.markdown

import com.chmouel.liseur.data.markdown.MdAnchorRef
import com.chmouel.liseur.domain.MdAnchors
import android.net.Uri
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Manifest
import org.readium.r2.shared.publication.Metadata
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.locate
import org.readium.r2.shared.publication.services.locateProgression
import org.readium.r2.shared.publication.services.search.StringSearchService
import org.readium.r2.shared.publication.services.search.search
import org.readium.r2.shared.publication.services.search.searchServiceFactory
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.Container
import org.readium.r2.shared.util.mediatype.MediaType
import org.readium.r2.shared.util.resource.Resource
import org.readium.r2.shared.util.resource.StringResource
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.toAbsoluteUrl
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Whether a Markdown book can ride Readium's data layer without its renderer.
 *
 * E — the A-lite path — says a Markdown chapter can be a Readium resource in
 * memory: no EPUB file, no zip, a Manifest and a Container built from
 * `md_chapter.html`. If that holds, Readium's own search service can search
 * the book and a text-context Locator can name a passage, without the
 * Markdown reader's WebView being replaced (that would be path A itself).
 *
 * The claims being asked, one test each:
 * - an in-memory Publication can be built from the chapter HTML;
 * - its StringSearchService finds a query and returns Locators;
 * - DefaultLocatorService accepts a text-only Locator (it only checks the href);
 * - the EPUB navigator factory takes the in-memory publication and scroll mode;
 * - what a search Locator does not carry (no cssSelector) and what locate does
 *   not do (no text resolution — that lives in the navigator's JS).
 *
 * A spike: it builds the same objects the reader would build, nothing else.
 */
@OptIn(ExperimentalReadiumApi::class)
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdReadiumSpikeTest {

    private val bookId = "book-1"

    private val chapters = listOf(
        "c1" to """
            <h1>第一章 丝路起点</h1>
            <p>北方的初冬，风里混着铁锈和雪的味道，站在城墙上能看见远处的铁路。</p>
            <p>重复的句子。这一行是重复的句子。</p>
            <p>别的段落从这里开始，也在这里结束。</p>
            <p>重复的句子。这一行是重复的句子。</p>
        """.trimIndent(),
        "c2" to """
            <h1>第二章 作为燃料的数据</h1>
            <p>下一章从一句话开始，这句话要等到播放时才应当被读到。</p>
        """.trimIndent(),
    )

    /** The shape MdPublication packages: a document with the reader's own main wrapper. */
    private fun document(html: String): String =
        """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
  <head><title>chapter</title></head>
  <body><main id="md-content">$html</main></body>
</html>
"""

    private class ChapterContainer(private val files: Map<String, String>) : Container<Resource> {
        override val entries: Set<Url> = files.keys.mapNotNull { Url(it) }.toSet()

        override fun get(url: Url): Resource? =
            files[url.toString()]?.let { StringResource(it, Uri.parse("file:///md/${url.path}").toAbsoluteUrl()) }

        override fun close() {}
    }

    private fun publicationOf(): Publication {
        val manifest = Manifest(
            metadata = Metadata(languages = listOf("zh")),
            readingOrder = chapters.map { (id, _) ->
                Link(href = Url(MdAnchors.href(bookId, id))!!, mediaType = MediaType.XHTML)
            },
        )
        val container = ChapterContainer(chapters.associate { (id, html) -> MdAnchors.href(bookId, id) to document(html) })
        val services = Publication.ServicesBuilder(search = StringSearchService.createDefaultFactory())
        return Publication(manifest, container, services)
    }

    private suspend fun allHits(publication: Publication, query: String): List<Locator> {
        val iterator = requireNotNull(publication.search(query))
        val hits = mutableListOf<Locator>()
        try {
            while (true) {
                val page = iterator.next().getOrElse { error("search failed: ${it.message}") } ?: break
                hits += page.locators
            }
        } finally {
            iterator.close()
        }
        return hits
    }

    @Test
    fun `a publication can be built from md chapter html in memory`() = runBlocking {
        val publication = publicationOf()

        assertEquals(2, publication.readingOrder.size)
        assertNotNull(publication.locatorFromLink(publication.readingOrder[0]))
        assertEquals(listOf("zh"), publication.metadata.languages)
        // No file, no zip: the container is the chapters themselves.
        assertNotNull(publication.get(publication.readingOrder[0]))
    }

    @Test
    fun `readium search finds a query in the markdown chapter html`() = runBlocking {
        val publication = publicationOf()
        val hits = allHits(publication, "重复的句子")

        assertEquals(4, hits.size)
        assertEquals(MdAnchors.href(bookId, "c1"), hits[0].href.toString())
        assertEquals("重复的句子", hits[0].text.highlight)
        assertTrue("snippet before was: ${hits[0].text.before}", hits[0].text.before.orEmpty().contains("北方的初冬"))
        assertNotNull(hits[0].locations.progression)
        assertTrue(hits[0].locations.progression!! in 0.0..1.0)
    }

    @Test
    fun `a search locator has text context but no cssSelector`() = runBlocking {
        val publication = publicationOf()
        val hit = allHits(publication, "重复的句子").first()

        // The piece of MdAnchorRef a search locator can fill: before/highlight/after.
        assertNotNull(hit.text)
        // The piece it cannot: Readium's search does not know the DOM block.
        assertNull(hit.locations.otherLocations["cssSelector"])
    }

    @Test
    fun `locator service accepts a text-only locator whose href is in the reading order`() = runBlocking {
        val publication = publicationOf()
        val ref = MdAnchorRef(
            selector = "main > p:nth-of-type(2)",
            before = "这是前面的句子。",
            highlight = "重复的句子",
            after = "这一行是重复的句子。",
        )
        val locator = requireNotNull(MdAnchors.locator(bookId, "c1", ref))
        assertNull(locator.locations.progression)

        val located = publication.locate(locator)
        assertNotNull(located)
        assertEquals(locator, located)
        // locate only checks the href is in the reading order: it adds nothing.
        assertNull(located!!.locations.progression)

        val unknown = locator.copy(href = Url("/md/$bookId/nope")!!)
        assertNull(publication.locate(unknown))
    }

    @Test
    fun `without a positions service locateProgression has nothing to answer from`() = runBlocking {
        assertNull(publicationOf().locateProgression(0.5))
    }

    @Test
    fun `the epub navigator factory takes the in-memory publication and scroll mode`() {
        val publication = publicationOf()
        val factory = EpubNavigatorFactory(publication)
        val fragments = factory.createFragmentFactory(
            initialLocator = publication.locatorFromLink(publication.readingOrder[0]),
            initialPreferences = EpubPreferences(scroll = true),
        )
        assertNotNull(fragments)
        assertNotNull(factory.createPreferencesEditor(EpubPreferences(scroll = true)).scroll)
    }
}
