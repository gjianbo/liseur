package com.chmouel.liseur.data.opds

import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.remote.ServerKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GutenbergBrowseTest {
    @Test
    fun `the dedicated root offers languages and categories`() {
        assertTrue(GutenbergBrowse.isRoot(server(StarterCatalog.CHINESE_URL)))
        // A connection saved by an earlier version points at the root
        // feed instead of the Chinese shelf; it is the same catalog.
        assertTrue(GutenbergBrowse.isRoot(server(StarterCatalog.BROWSE_URL)))
        assertEquals(
            listOf(GutenbergBrowse.LANGUAGES, GutenbergBrowse.CATEGORIES),
            GutenbergBrowse.rootCategories().map { it.id },
        )
        assertFalse(GutenbergBrowse.isRoot(server(StarterCatalog.Category.POPULAR.url)))
        assertFalse(GutenbergBrowse.isRoot(server(StarterCatalog.BROWSE_URL).copy(kind = ServerKind.CALIBRE)))
    }

    @Test
    fun `language shelves lead to language-specific subject feeds`() {
        val languages = GutenbergBrowse.listing(GutenbergBrowse.LANGUAGES)!!.categories
        assertEquals(StarterCatalog.OFFERED_LANGUAGES.size, languages.size)
        val french = languages.single { GutenbergBrowse.languageCode(it.id) == "fr" }
        val shelves = GutenbergBrowse.listing(french.id)!!.categories
        assertFalse(shelves.any { GutenbergBrowse.shelfCategory(it.id) == StarterCatalog.Category.BEST_EVER })
        val scienceFiction = shelves.single {
            GutenbergBrowse.shelfCategory(it.id) == StarterCatalog.Category.SCIENCE_FICTION
        }
        assertEquals(StarterCatalog.Category.SCIENCE_FICTION.url("fr"), GutenbergBrowse.feedUrl(scienceFiction.id))
    }

    @Test
    fun `the topic folder speaks the reader's language and rejects invented routes`() {
        val categories = GutenbergBrowse.listing(GutenbergBrowse.CATEGORIES)!!.categories
        assertEquals(
            StarterCatalog.Category.entries.count { it.offeredIn(StarterCatalog.PREFERRED_LANGUAGE) },
            categories.size,
        )
        val poetry = categories.single {
            GutenbergBrowse.shelfCategory(it.id) == StarterCatalog.Category.POETRY
        }
        assertEquals(StarterCatalog.Category.POETRY.url(StarterCatalog.PREFERRED_LANGUAGE), GutenbergBrowse.feedUrl(poetry.id))
        // A curated English bookshelf is not a shelf in Chinese.
        assertNull(GutenbergBrowse.shelfCategory("gutenberg:shelf:zh:BEST_EVER"))
        assertNull(GutenbergBrowse.feedUrl("gutenberg:shelf:fr:BEST_EVER"))
        assertNull(GutenbergBrowse.listing("gutenberg:language:unknown"))
    }

    private fun server(catalogUrl: String) = RemoteServer(
        id = 2,
        kind = ServerKind.CUSTOM,
        baseUrl = catalogUrl,
        catalogUrl = catalogUrl,
        username = "",
        passwordCipher = null,
        apiKeyCipher = null,
        accountId = null,
        userId = null,
        koboTokenCipher = null,
        canDownload = true,
        addedAt = 1,
        catalogSyncedAt = null,
        positionSyncedAt = null,
        syncToken = null,
    )
}
