package com.chmouel.liseur.data.webdav

import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.remote.FileSource
import com.chmouel.liseur.data.remote.RemoteCredentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/**
 * Fetches a book from the file's own address.
 *
 * Two refusals, both about the password rather than the file: a book
 * that resolves to another host is not fetched, and a plain-HTTP address
 * is not signed when the account was set up over HTTPS. A NAS on a home
 * LAN is the ordinary case — it is http on port 5005 — and there the
 * reader chose the address, so the password goes where they pointed it.
 */
class WebdavFileSource : FileSource {

    override fun downloadRequest(
        server: RemoteServer,
        credentials: RemoteCredentials,
        book: Book,
    ): Request.Builder? {
        val base = server.baseUrl.toHttpUrlOrNull() ?: return null
        val url = resolve(base, book.downloadHref) ?: return null
        if (url.host != base.host) return null
        if (base.isHttps && !url.isHttps) return null
        return Request.Builder().url(url).apply { credentials.signInto(this) }
    }

    /**
     * The file's address.
     *
     * The walk stores an absolute URL, but a row written before the base
     * address was stable — or moved to another port — carries a path, so
     * both forms resolve against the connection as it is now.
     */
    private fun resolve(base: HttpUrl, href: String?): HttpUrl? {
        val raw = href?.takeIf { it.isNotBlank() } ?: return null
        return base.resolve(raw) ?: raw.toHttpUrlOrNull()
    }
}
