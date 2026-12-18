package com.chmouel.liseur.data.webdav

import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.data.remote.RemoteHttp
import com.chmouel.liseur.data.remote.RemoteHttpFailure
import com.chmouel.liseur.data.remote.SyncFailure
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.w3c.dom.Element
import org.w3c.dom.Node

/** One entry of a `PROPFIND` multistatus: a folder or a file. */
data class WebdavEntry(
    /** The `href` as the server spelled it, percent-encoded and possibly absolute. */
    val href: String,
    val isCollection: Boolean,
    val length: Long? = null,
    /** `getlastmodified` in epoch milliseconds, when the server sent a parsable one. */
    val lastModified: Long? = null,
    val contentType: String? = null,
)

/**
 * Talks to a WebDAV server, which is the one interface a Synology, an
 * OpenList, a Nextcloud, a Nextcloud-behind-a-proxy and a 「坚果云」 all
 * agree on.
 *
 * Only the two calls a catalog needs: list a folder, fetch a file. WebDAV
 * has no search, no paging and no metadata beyond the file system's own,
 * so a book is a file on a disk and its author is whatever the folder is
 * called — that is the whole model, and pretending otherwise would mean
 * inventing metadata that is not there.
 *
 * Parsing matches elements by local name rather than by namespace prefix.
 * Servers write `D:`, `d:`, `dav:` or a default namespace, and a parser
 * that insisted on one of them would work against one NAS and fail
 * against the next.
 */
open class WebdavClient(private val client: OkHttpClient = default()) {

    /**
     * The entries under [folder], itself included.
     *
     * Depth `1` rather than `infinity`: a tree walk that trusts a server
     * to answer for the whole subtree hangs on the ones that stream, and
     * on the ones that simply answer 403 to `infinity`. The caller walks.
     */
    open fun list(folder: HttpUrl, credentials: RemoteCredentials): List<WebdavEntry> =
        propfind(folder, credentials, DEPTH_ONE)

    /** Whether [address] answers as a WebDAV collection, for the connection form. */
    open fun probe(address: HttpUrl, credentials: RemoteCredentials): List<WebdavEntry> =
        propfind(address, credentials, DEPTH_ZERO)

    private fun propfind(folder: HttpUrl, credentials: RemoteCredentials, depth: String): List<WebdavEntry> {
        val request = Request.Builder()
            .url(folder)
            .apply { credentials.signInto(this) }
            .method("PROPFIND", BODY.toRequestBody(XML))
            .header("Depth", depth)
            .build()
        client.newCall(request).execute().use { response ->
            when {
                response.isSuccessful -> return parse(readBounded(response))
                response.code == 401 || response.code == 403 ->
                    throw RemoteHttpFailure(SyncFailure.Unauthorised)
                // 405 is what an ordinary web server says to a method it
                // has never heard of: the address is not a DAV endpoint.
                response.code == 405 -> throw RemoteHttpFailure(SyncFailure.Malformed)
                // Kept apart from the rest so the connection form can say
                // "that folder is not there" rather than "that is not a
                // WebDAV server".
                response.code == 404 -> throw RemoteHttpFailure(SyncFailure.NotFound)
                else -> throw IOException("HTTP ${response.code}")
            }
        }
    }

    private fun readBounded(response: Response): ByteArray {
        val declared = response.body.contentLength()
        if (declared > MAX_RESPONSE_BYTES) throw RemoteHttpFailure(SyncFailure.Malformed)
        return response.body.byteStream().use { input ->
            val out = ByteArrayOutputStream(declared.coerceAtLeast(0L).toInt().coerceAtMost(64 * 1024))
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_RESPONSE_BYTES) throw RemoteHttpFailure(SyncFailure.Malformed)
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
    }

    companion object {
        internal const val DEPTH_ZERO = "0"
        internal const val DEPTH_ONE = "1"

        /** A folder with more than this in it is not a shelf, it is a problem. */
        internal const val MAX_RESPONSE_BYTES = 16L * 1024 * 1024

        private val XML = "application/xml; charset=utf-8".toMediaType()

        /**
         * What to ask for, and nothing more.
         *
         * `resourcetype` is the only way to tell a folder from a file, and
         * `getcontentlength` is worth asking for because a download screen
         * that cannot say how big a book is looks broken. Everything else
         * WebDAV can be asked about is bookkeeping for a sync client.
         */
        private const val BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:">
  <d:prop>
    <d:displayname/>
    <d:resourcetype/>
    <d:getcontentlength/>
    <d:getlastmodified/>
    <d:getcontenttype/>
  </d:prop>
</d:propfind>"""

        /**
         * Reads a multistatus body.
         *
         * Answers that carry no `propstat` with a successful status are
         * skipped rather than guessed at: a server that reports "this
         * property does not exist" for `resourcetype` is telling us it
         * cannot answer, and inventing a folder there would hide files.
         */
        fun parse(xml: ByteArray): List<WebdavEntry> {
            val document = try {
                DocumentBuilderFactory.newInstance().apply {
                    isNamespaceAware = false
                    isValidating = false
                    // WebDAV has no use for a doctype, and one that can
                    // define entities can read files (XXE). Best effort:
                    // Android's parser refuses most of these features
                    // outright, and a `setFeature` that throws would make
                    // every share read as "not a WebDAV server" — which is
                    // exactly what it did before this was wrapped.
                    bestEffort("http://apache.org/xml/features/disallow-doctype-decl", true)
                    bestEffort("http://xml.org/sax/features/external-general-entities", false)
                    bestEffort("http://xml.org/sax/features/external-parameter-entities", false)
                }.newDocumentBuilder().parse(ByteArrayInputStream(xml))
            } catch (error: Exception) {
                throw RemoteHttpFailure(SyncFailure.Malformed)
            }
            val responses = document.documentElement.childElements("response")
            return responses.mapNotNull { response ->
                val href = response.childElements("href").firstOrNull()?.textContent?.trim()
                if (href.isNullOrEmpty()) return@mapNotNull null
                val prop = response.childElements("propstat")
                    .firstOrNull { status -> status.childElements("status").firstOrNull()?.textContent?.contains(" 200 ") == true }
                    ?.childElements("prop")?.firstOrNull()
                WebdavEntry(
                    href = href,
                    isCollection = prop?.childElements("resourcetype")?.firstOrNull()
                        ?.childElements("collection")?.isNotEmpty() == true,
                    length = prop?.childElements("getcontentlength")?.firstOrNull()
                        ?.textContent?.trim()?.toLongOrNull(),
                    lastModified = prop?.childElements("getlastmodified")?.firstOrNull()
                        ?.textContent?.trim()?.let(::parseHttpDate),
                    contentType = prop?.childElements("getcontenttype")?.firstOrNull()
                        ?.textContent?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
        }

        /** A parser feature the platform may not have; Android has no opinion about most of them. */
        private fun DocumentBuilderFactory.bestEffort(feature: String, value: Boolean) {
            runCatching { setFeature(feature, value) }
        }

        /** `getlastmodified` is an RFC 1123 date; anything else is left unread rather than guessed. */
        internal fun parseHttpDate(text: String): Long? {
            val format = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US)
            format.isLenient = false
            return runCatching { format.parse(text)?.time }.getOrNull()
        }

        fun default(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

        /** Shared with the rest of the app so a WebDAV walk reuses one connection pool. */
        fun shared(): WebdavClient = WebdavClient(RemoteHttp.default())
    }
}

private fun Element.childElements(localName: String): List<Element> {
    val children = childNodes
    val found = ArrayList<Element>(children.length)
    for (index in 0 until children.length) {
        val node = children.item(index)
        if (node is Element && node.localNameOrTag() == localName) found += node
    }
    return found
}

/** `localName` is null when the document was parsed without namespaces, which is why the tag is stripped. */
private fun Node.localNameOrTag(): String = localName ?: (nodeName.substringAfter(':'))
