package com.chmouel.liseur.data.webdav

import com.chmouel.liseur.data.remote.BrowseCategory
import com.chmouel.liseur.data.remote.BrowseListing
import com.chmouel.liseur.data.remote.CatalogSource
import com.chmouel.liseur.data.remote.CatalogWalk
import com.chmouel.liseur.data.remote.RemoteBook
import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.data.remote.RemoteHttpFailure
import com.chmouel.liseur.data.remote.SyncFailure
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Reads a WebDAV tree as a catalog of EPUBs.
 *
 * The model is the file system's: a folder is a section, a file is a
 * book, and a book's title is its filename. That sounds poor until the
 * alternative is considered — inventing authors and covers for a NAS
 * share would mean guessing from filenames, and a guessed author is
 * worse than a blank one because it is indistinguishable from a real
 * one. Where a reader has folder-per-series, the folder name becomes the
 * series, which is the one piece of structure the tree honestly carries.
 *
 * The walk is breadth-first and depth-limited. WebDAV has no paging, so
 * a share holding twenty thousand files would otherwise be one endless
 * request chain; a walk that stops at [MAX_BOOKS] is reported as
 * incomplete, which keeps the catalog from deleting what it did not see.
 */
class WebdavCatalogClient(private val webdav: WebdavClient = WebdavClient.shared()) : CatalogSource {

    override suspend fun allBooks(
        baseUrl: String,
        credentials: RemoteCredentials,
        onPage: suspend (List<RemoteBook>) -> Unit,
    ): CatalogWalk = withContext(Dispatchers.IO) {
        val root = baseUrl.toHttpUrlOrNull() ?: throw RemoteHttpFailure(SyncFailure.Malformed)
        val folders = ArrayDeque<Pair<HttpUrl, Int>>()
        folders += root to 0
        val seen = mutableSetOf(root.encodedPath)
        val found = mutableListOf<RemoteBook>()
        var walked = 0

        while (folders.isNotEmpty() && walked < MAX_FOLDERS && found.size < MAX_BOOKS) {
            coroutineContext.ensureActive()
            val (folder, depth) = folders.removeFirst()
            walked++
            val page = mutableListOf<RemoteBook>()
            for (listed in listFolder(folder, credentials)) {
                val url = listed.url
                if (url.encodedPath == folder.encodedPath) continue
                if (listed.entry.isCollection) {
                    // Only the depth guard and the folder budget keep a
                    // shared drive that is really a whole backup server
                    // from becoming the catalog.
                    if (depth + 1 <= MAX_DEPTH && seen.add(url.encodedPath)) folders += url to (depth + 1)
                    continue
                }
                val relative = relativePath(root, url) ?: continue
                if (!relative.substringAfterLast('/').endsWith(".epub", ignoreCase = true)) continue
                page += book(relative, url, listed.entry)
            }
            if (page.isNotEmpty()) {
                found += page
                onPage(page)
            }
            if (page.isEmpty() && folders.isEmpty()) break
        }
        CatalogWalk(complete = folders.isEmpty() && walked < MAX_FOLDERS && found.size < MAX_BOOKS)
    }

    /**
     * One folder, as a shelf shows it: the folders inside it and the
     * EPUBs directly in it.
     *
     * This is the browsing the reader does — click a folder, see what is
     * in it — and it is one request per screen. Flattening the whole
     * share instead would walk films and backups to find books, and
     * would hide an empty folder that still says where the books will
     * be.
     *
     * [folder] must lie under [root], which is the account's start
     * folder: ids are relative to that, so moving the start folder moves
     * the whole tree under it rather than invalidating what is open.
     */
    suspend fun browse(root: HttpUrl, folder: HttpUrl, credentials: RemoteCredentials): BrowseListing =
        withContext(Dispatchers.IO) {
            val categories = mutableListOf<BrowseCategory>()
            val books = mutableListOf<RemoteBook>()
            for (listed in listFolder(folder, credentials)) {
                val url = listed.url
                if (url.encodedPath == folder.encodedPath) continue
                val relative = relativePath(root, url) ?: continue
                // A dot-entry is a file manager's way of saying "not
                // yours": OpenList keeps its own copies in
                // `.openlist-copy-…` and its backups beside the books.
                if (relative.split('/').any { it.startsWith(".") }) continue
                if (listed.entry.isCollection) {
                    categories += BrowseCategory(
                        id = relative,
                        title = url.pathSegments.lastOrNull(String::isNotBlank) ?: relative,
                    )
                } else if (relative.endsWith(".epub", ignoreCase = true)) {
                    books += book(relative, url, listed.entry)
                }
            }
            BrowseListing(
                categories = categories.sortedBy { it.title.lowercase() },
                books = books.sortedBy { it.title.lowercase() },
                requests = 1,
            )
        }

    override suspend fun search(
        baseUrl: String,
        credentials: RemoteCredentials,
        query: String,
    ): List<RemoteBook> {
        // WebDAV has no search verb: every "DAV:search" ahead of RFC 5323
        // is proprietary, and the servers people actually run do not
        // implement it. Matching against the walk is honest and slow; it
        // is also what the file manager in the browser above does.
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val matches = mutableListOf<RemoteBook>()
        allBooks(baseUrl, credentials) { page ->
            matches += page.filter { it.title.contains(trimmed, ignoreCase = true) }
        }
        return matches
    }

    /** One entry of a listing, with the address it resolved to. */
    private data class Listed(val url: HttpUrl, val entry: WebdavEntry)

    /**
     * A file as a book.
     *
     * The title is the filename without its extension, the series is the
     * folder it sits in, and there is no author or cover: a file system
     * states none of those, and guessing one from a filename produces
     * something indistinguishable from a fact.
     */
    private fun book(relative: String, url: HttpUrl, entry: WebdavEntry): RemoteBook {
        val name = relative.substringAfterLast('/')
        return RemoteBook(
            remoteId = relative,
            title = name.substringBeforeLast('.', name).ifBlank { name },
            author = null,
            coverHref = null,
            downloadHref = url.toString(),
            sizeBytes = entry.length,
            updatedAt = entry.lastModified,
            seriesName = relative.substringBeforeLast('/', "").substringAfterLast('/').ifBlank { null },
        )
    }

    private fun listFolder(folder: HttpUrl, credentials: RemoteCredentials): List<Listed> {
        val entries = webdav.list(folder, credentials)
        val listed = ArrayList<Listed>(entries.size)
        for (entry in entries) {
            val url = folder.resolve(entry.href) ?: continue
            // `href` may be an absolute URL on another host when a NAS puts
            // a reverse proxy in front of itself; resolving against the
            // folder keeps the walk on the address that answered.
            val target = if (url.host == folder.host) url else folder.resolve(url.encodedPath) ?: url
            val addressed =
                if (entry.isCollection && !target.encodedPath.endsWith("/")) {
                    target.newBuilder().addPathSegment("").build()
                } else {
                    target
                }
            listed += Listed(addressed, entry)
        }
        return listed
    }

    companion object {
        /** Six levels is a year/genre/author/series tree and then some. */
        internal const val MAX_DEPTH = 6

        /** Folders fetched in one walk, which is the real cost of a NAS catalog. */
        internal const val MAX_FOLDERS = 400

        internal const val MAX_BOOKS = 5000

        /**
         * The part of [file]'s path that lies under [root], or null when
         * it does not: a `..` link or an absolute href pointing elsewhere
         * is not a book in this catalog.
         */
        internal fun relativePath(root: HttpUrl, file: HttpUrl): String? {
            val rootSegments = root.pathSegments.filter { it.isNotEmpty() }
            val fileSegments = file.pathSegments.filter { it.isNotEmpty() }
            if (fileSegments.size <= rootSegments.size) return null
            if (fileSegments.take(rootSegments.size) != rootSegments) return null
            return fileSegments.drop(rootSegments.size).joinToString("/")
        }
    }
}
