package com.chmouel.liseur.ui.markdown

import android.net.Uri
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdLanguage
import com.chmouel.liseur.domain.MdAnchors
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Manifest
import org.readium.r2.shared.publication.Metadata
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.search.StringSearchService
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.Container
import org.readium.r2.shared.util.mediatype.MediaType
import org.readium.r2.shared.util.resource.Resource
import org.readium.r2.shared.util.resource.StringResource
import org.readium.r2.shared.util.toAbsoluteUrl

/**
 * A Markdown book as a Readium publication, in memory.
 *
 * E's spike (MdReadiumSpikeTest) showed a Markdown chapter can be a Readium
 * resource with no file at all: a Manifest over md_chapter.html and a
 * Container that serves the HTML is enough for Readium's own services to
 * work on it. This is that publication — today the search reads it.
 *
 * The href is MdAnchors.href, the same path the anchor codec uses, so a
 * Locator made here and a Locator made from a stored MdAnchorRef agree.
 */
@OptIn(ExperimentalReadiumApi::class)
internal fun mdPublicationOf(chapters: List<MdChapter>): Publication? {
    if (chapters.isEmpty()) return null
    val readingOrder = chapters.map { chapter ->
        Link(
            href = Url(MdAnchors.href(chapter.bookId, chapter.chapterId)) ?: return null,
            mediaType = MediaType.XHTML,
            title = chapter.title,
        )
    }
    val manifest = Manifest(
        metadata = Metadata(
            languages = listOfNotNull(MdLanguage.guess(chapters.joinToString(" ") { it.markdown.take(2000) })),
        ),
        readingOrder = readingOrder,
    )
    val container = ChapterHtmlContainer(
        chapters.associate { MdAnchors.href(it.bookId, it.chapterId) to chapterDocument(it) },
    )
    val services = Publication.ServicesBuilder(search = StringSearchService.createDefaultFactory())
    return Publication(manifest, container, services)
}

/** One chapter's HTML as the document Readium reads: md_chapter.html is a fragment. */
private fun chapterDocument(chapter: MdChapter): String = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
  <head><title>${escape(chapter.title)}</title></head>
  <body><main id="md-content">${chapter.html}</main></body>
</html>
"""

private fun escape(text: String): String = text
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")

private class ChapterHtmlContainer(private val files: Map<String, String>) : Container<Resource> {
    override val entries: Set<Url> = files.keys.mapNotNull { Url(it) }.toSet()

    override fun get(url: Url): Resource? =
        files[url.toString()]?.let {
            StringResource(it, Uri.parse("file://${url.path}").toAbsoluteUrl())
        }

    override fun close() {}
}

/** The chapter id a Locator names, out of the href MdAnchors.href wrote. */
internal fun chapterIdOf(locator: Locator): String? = locator.href.toString().substringAfterLast('/').ifBlank { null }
