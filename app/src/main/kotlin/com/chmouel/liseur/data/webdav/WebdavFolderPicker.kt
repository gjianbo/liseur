package com.chmouel.liseur.data.webdav

import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.data.remote.RemoteUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The folders inside one folder of a share, for choosing where a shelf
 * starts.
 *
 * A start folder typed from memory is a guess: the reader knows the
 * share has a 电子书 folder somewhere and has to spell it exactly, in its
 * own case, with its own punctuation. Asking the server is the answer
 * the file manager in front of them gives, and it is one PROPFIND per
 * level — no walk, no listing of what is inside, just the names of the
 * folders to descend into.
 *
 * Addresses are read the same way [WebdavSetupClient] reads them, so a
 * folder picked here is a folder that connection will accept: the share
 * root as typed, and the folder's path under it.
 */
class WebdavFolderPicker(private val webdav: WebdavClient = WebdavClient.shared()) {

    /**
     * The names of the folders directly under [path] on the share at
     * [address], in the order a file manager would show them.
     *
     * [path] is relative to the share root and empty means the root
     * itself. Dot-folders are left out for the same reason the catalog
     * leaves them out: a file manager's own working copies are not the
     * reader's library.
     */
    suspend fun folders(
        address: String,
        path: String,
        credentials: RemoteCredentials,
        allowHttp: Boolean = false,
    ): List<String> = withContext(Dispatchers.IO) {
        // Same spelling the connection will save: a trailing slash keeps
        // the last path segment a folder rather than a file, and the
        // path is kept as typed because a DAV root is often `/dav`.
        val rootText = RemoteUrl.normaliseBase(address, keepTrailingSlash = true)
            ?: return@withContext emptyList()
        val root = rootText.toHttpUrlOrNull() ?: return@withContext emptyList()
        val folder = startFolderUrl(rootText, path) ?: return@withContext emptyList()
        val names = runCatching { list(root, folder, credentials) }
            .getOrElse { failure ->
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                // Plain HTTP is worth one retry on a share that advertises
                // https and answers nothing; that is the same bargain the
                // connect form offers the reader.
                if (allowHttp || !root.isHttps) throw failure
                list(root, folder.newBuilder().scheme("http").build(), credentials)
            }
        names.distinct().sortedBy { it.lowercase() }
    }

    private suspend fun list(
        root: HttpUrl,
        folder: HttpUrl,
        credentials: RemoteCredentials,
    ): List<String> = folderNames(root, folder, webdav.list(folder, credentials))

    companion object {
        /**
         * The names of the child collections in [entries], read against
         * the share [root] and the [folder] being listed.
         *
         * Pure, because these rules are what a picker gets wrong on a
         * real NAS and they are worth pinning without a server. A name is
         * the child's path past [folder], taken segment by segment rather
         * than by trimming a prefix off a string: that keeps a name that
         * merely starts with the folder's name (`AI` under `A`) from
         * being shortened into nonsense.
         *
         * A folder whose own name contains `/` cannot be expressed in a
         * slash-joined relative path at all; it comes back as the segment
         * it is, and the form shows it as the server spelled it.
         */
        internal fun folderNames(
            root: HttpUrl,
            folder: HttpUrl,
            entries: List<WebdavEntry>,
        ): List<String> {
            val rootSegments = root.pathSegments.filter(String::isNotEmpty)
            val folderSegments = folder.pathSegments.filter(String::isNotEmpty)
            val names = linkedSetOf<String>()
            for (entry in entries) {
                if (!entry.isCollection) continue
                val url = folder.resolve(entry.href) ?: continue
                // A reverse proxy on another host answers with absolute
                // hrefs; the listing stays on the address that answered.
                val target = if (url.host == folder.host) url else folder.resolve(url.encodedPath) ?: url
                val segments = target.pathSegments.filter(String::isNotEmpty)
                if (segments.size <= folderSegments.size) continue
                if (segments.take(folderSegments.size) != folderSegments) continue
                if (segments.take(rootSegments.size) != rootSegments) continue
                val name = segments.drop(folderSegments.size).joinToString("/")
                if (name.isBlank() || name.split('/').any { it.startsWith(".") }) continue
                names += name
            }
            return names.toList()
        }
    }
}
