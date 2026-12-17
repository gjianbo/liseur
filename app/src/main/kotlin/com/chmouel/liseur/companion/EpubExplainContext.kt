package com.chmouel.liseur.companion

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.content.Content
import org.readium.r2.shared.publication.services.content.content

/**
 * The text of the chapter the passage at [place] sits in.
 *
 * The Markdown reader reads its chapter straight from `md_chapter.markdown`; an
 * EPUB chapter is a resource the content service walks into text elements. Both
 * readers feed the same explain prompt: this is the document half for an EPUB,
 * the chapter the passage leans on and nothing after it.
 */
@OptIn(ExperimentalReadiumApi::class)
suspend fun epubChapterText(publication: Publication, place: Locator): String? = withContext(Dispatchers.IO) {
    val wanted = place.href.toString().path()
    val content = publication.content() ?: return@withContext null
    val iterator = content.iterator()
    val parts = mutableListOf<String>()
    var inside = false
    while (true) {
        val element = iterator.nextOrNull() ?: break
        val here = element.locator.href.toString().path()
        if (here == wanted) {
            inside = true
            val text = when (element) {
                is Content.TextElement -> element.segments.joinToString("") { it.text }
                is Content.TextualElement -> element.text
                else -> null
            }
            if (!text.isNullOrBlank()) parts += text
        } else if (inside) {
            break
        }
    }
    parts.joinToString("\n").takeIf { it.isNotBlank() }
}

private fun String.path(): String = substringBefore('#').substringBefore('?')
