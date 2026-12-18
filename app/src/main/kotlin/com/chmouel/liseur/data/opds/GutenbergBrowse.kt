package com.chmouel.liseur.data.opds

import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.remote.BrowseCategory
import com.chmouel.liseur.data.remote.BrowseListing
import com.chmouel.liseur.data.remote.ServerKind

/** Extra navigation for Gutenberg's OPDS root, which only links Popular, Latest and Random. */
internal object GutenbergBrowse {
    const val LANGUAGES = "gutenberg:languages"
    const val CATEGORIES = "gutenberg:categories"
    private const val LANGUAGE_PREFIX = "gutenberg:language:"
    private const val SHELF_PREFIX = "gutenberg:shelf:"

    /**
     * Whether [server] is a Gutenberg catalog this adds folders to.
     *
     * The preset opens on the Chinese shelf, and a connection saved by
     * an earlier version points at the root feed instead; both are the
     * same catalog to a reader, so both get the language and topic
     * folders. Another feed on the same host is a shelf, not the root.
     */
    fun isRoot(server: RemoteServer): Boolean =
        FreeCatalog.GUTENBERG.matches(server) || savedRoot(server) == FreeCatalog.identity(StarterCatalog.BROWSE_URL)

    private fun savedRoot(server: RemoteServer): String? =
        server.catalogUrl?.takeIf { server.kind == ServerKind.CUSTOM }?.let(FreeCatalog::identity)

    /** A main connection made by the old "Start with free books" shelf, before it opened this catalog instead. */
    fun isStarterShelf(server: RemoteServer): Boolean =
        server.id == RemoteServer.SINGLE_ID && server.kind == ServerKind.CUSTOM && server.shelfLimit != null &&
            server.catalogUrl?.let { runCatching { java.net.URI(it).host }.getOrNull() }
                ?.removePrefix("www.") == "gutenberg.org"

    fun isVirtual(id: String): Boolean = id.startsWith("gutenberg:")

    fun rootCategories(): List<BrowseCategory> = listOf(
        BrowseCategory(LANGUAGES, "Languages"),
        BrowseCategory(CATEGORIES, "Categories"),
    )

    fun listing(id: String): BrowseListing? = when (id) {
        LANGUAGES -> BrowseListing(categories = StarterCatalog.OFFERED_LANGUAGES.map { code ->
            BrowseCategory("$LANGUAGE_PREFIX$code", code)
        })
        CATEGORIES -> shelves(StarterCatalog.PREFERRED_LANGUAGE)
        else -> languageCode(id)?.let(::shelves)
    }

    private fun shelves(language: String): BrowseListing = BrowseListing(
        categories = StarterCatalog.Category.entries
            .filter { it.offeredIn(language) }
            .map { BrowseCategory("$SHELF_PREFIX$language:${it.name}", it.name) },
    )

    fun languageCode(id: String): String? = id.takeIf { it.startsWith(LANGUAGE_PREFIX) }
        ?.removePrefix(LANGUAGE_PREFIX)
        ?.takeIf { it in StarterCatalog.OFFERED_LANGUAGES }

    fun shelfCategory(id: String): StarterCatalog.Category? {
        if (!id.startsWith(SHELF_PREFIX)) return null
        val parts = id.removePrefix(SHELF_PREFIX).split(':')
        if (parts.size != 2 || parts[0] !in StarterCatalog.OFFERED_LANGUAGES) return null
        return StarterCatalog.Category.entries.firstOrNull {
            it.name == parts[1] && it.offeredIn(parts[0])
        }
    }

    fun feedUrl(id: String): String? {
        val category = shelfCategory(id) ?: return null
        val language = id.removePrefix(SHELF_PREFIX).substringBefore(':')
        return category.url(language)
    }

    fun isShelf(id: String): Boolean = shelfCategory(id) != null
}
