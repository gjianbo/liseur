package com.chmouel.liseur.data.webdav

import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.data.remote.RemoteHttpFailure
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Reading what a NAS actually sends back.
 *
 * The bodies here are the shapes that matter rather than one server's
 * response: a Synology, a Nextcloud and an OpenList differ in prefixes,
 * in whether they percent-encode, and in whether the collection names a
 * trailing slash. Getting one of those wrong makes a share look empty.
 */
class WebdavClientTest {

    private fun body(content: String) = """<?xml version="1.0" encoding="utf-8"?>
<d:multistatus xmlns:d="DAV:">
$content
</d:multistatus>""".trimIndent().toByteArray()

    @Test
    fun `a folder and two files are told apart`() {
        val entries = WebdavClient.parse(
            body(
                """
                <d:response>
                  <d:href>/dav/books/</d:href>
                  <d:propstat>
                    <d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop>
                    <d:status>HTTP/1.1 200 OK</d:status>
                  </d:propstat>
                </d:response>
                <d:response>
                  <d:href>/dav/books/%E8%AB%96%E8%AA%9E.epub</d:href>
                  <d:propstat>
                    <d:prop>
                      <d:resourcetype/>
                      <d:getcontentlength>1234</d:getcontentlength>
                      <d:getlastmodified>Mon, 01 Dec 2025 09:30:00 GMT</d:getlastmodified>
                      <d:getcontenttype>application/epub+zip</d:getcontenttype>
                    </d:prop>
                    <d:status>HTTP/1.1 200 OK</d:status>
                  </d:propstat>
                </d:response>
                <d:response>
                  <d:href>/dav/books/notes.txt</d:href>
                  <d:propstat>
                    <d:prop><d:resourcetype/><d:getcontentlength>12</d:getcontentlength></d:prop>
                    <d:status>HTTP/1.1 200 OK</d:status>
                  </d:propstat>
                </d:response>
                """,
            ),
        )
        assertEquals(3, entries.size)
        assertTrue(entries[0].isCollection)
        assertFalse(entries[1].isCollection)
        assertEquals(1234L, entries[1].length)
        assertEquals("application/epub+zip", entries[1].contentType)
        // The date is RFC 1123 and keeps its zone: a share in another
        // time zone must not shift a book's "last changed" by hours.
        assertEquals(1_764_581_400_000L, entries[1].lastModified)
        assertNull(entries[2].lastModified)
    }

    @Test
    fun `a body with no records is not a dav root`() {
        assertTrue(WebdavClient.parse(body("")).isEmpty())
    }

    @Test
    fun `a login page parses to nothing, which is what the form refuses`() {
        // Well-formed HTML is well-formed XML, so the page gets through
        // the parser and comes out with no records. It is the empty
        // answer that says "not a share", and `WebdavSetupClient` is
        // where that becomes a message rather than a crash.
        assertTrue(WebdavClient.parse("<html><body>Sign in</body></html>".toByteArray()).isEmpty())
    }

    @Test
    fun `a doctype is refused`() {
        // A DAV server has no use for one, and one that can define
        // entities can read files off the phone.
        val hostile = """<?xml version="1.0"?>
            <!DOCTYPE d:multistatus [<!ENTITY xxe SYSTEM "file:///etc/hosts">]>
            <d:multistatus xmlns:d="DAV:"><d:response><d:href>&xxe;</d:href></d:response></d:multistatus>"""
        try {
            WebdavClient.parse(hostile.toByteArray())
            fail("a doctype must be refused")
        } catch (expected: RemoteHttpFailure) {
            assertEquals("Malformed", expected.reason.toString())
        }
    }

    @Test
    fun `only paths under the root are books in this catalog`() {
        val root = "https://nas.local:5005/dav/books/".toHttpUrl()
        assertEquals(
            "子集/論語.epub",
            WebdavCatalogClient.relativePath(root, "$root%E5%AD%90%E9%9B%86/%E8%AB%96%E8%AA%9E.epub".toHttpUrl()),
        )
        // The root itself, and anything beside it, belong to another
        // catalog or to nothing.
        assertNull(WebdavCatalogClient.relativePath(root, root))
        assertNull(WebdavCatalogClient.relativePath(root, "https://nas.local:5005/other/x.epub".toHttpUrl()))
        assertNull(WebdavCatalogClient.relativePath(root, "https://nas.local:5005/dav/books".toHttpUrl()))
    }

    @Test
    fun `a walk finds epubs one folder down and leaves the folder out of the book`() = runBlocking {
        val client = FakeWebdav(
            mapOf(
                "/dav/" to listOf(
                    entry("/dav/", collection = true),
                    entry("/dav/%E5%8F%A4%E7%B1%8D/", collection = true),
                    entry("/dav/%E8%AF%BB%E6%88%91.txt"),
                ),
                "/dav/%E5%8F%A4%E7%B1%8D/" to listOf(
                    entry("/dav/%E5%8F%A4%E7%B1%8D/", collection = true),
                    entry("/dav/%E5%8F%A4%E7%B1%8D/%E8%AB%96%E8%AA%9E.epub", length = 900),
                    entry("/dav/%E5%8F%A4%E7%B1%8D/cover.jpg"),
                ),
            ),
        )
        val walked = mutableListOf<com.chmouel.liseur.data.remote.RemoteBook>()
        val walk = WebdavCatalogClient(client).allBooks(
            "https://nas.local:5005/dav/",
            RemoteCredentials.Basic("me", "secret"),
        ) { page -> walked += page }

        assertTrue(walk.complete)
        assertEquals(listOf("論語"), walked.map { it.title })
        // The folder is where the file was put, not a series it belongs to.
        assertNull(walked.single().seriesName)
        assertNull(walked.single().seriesIndex)
    }

    @Test
    fun `a search matches titles without asking the server`() = runBlocking {
        val client = FakeWebdav(
            mapOf(
                "/dav/" to listOf(
                    entry("/dav/", collection = true),
                    entry("/dav/%E8%AB%96%E8%AA%9E.epub"),
                    entry("/dav/%E9%81%93%E5%BE%B7%E7%B6%93.epub"),
                ),
            ),
        )
        val found = WebdavCatalogClient(client).search(
            "https://nas.local:5005/dav/",
            RemoteCredentials.Anonymous,
            "道德",
        )
        assertEquals(listOf("道德經"), found.map { it.title })
    }

    @Test
    fun `a folder shows its folders and its own epubs, and nothing else`() = runBlocking {
        val root = "https://nas.local:5005/dav/%E7%94%B5%E5%AD%90%E4%B9%A6/".toHttpUrl()
        val client = FakeWebdav(
            mapOf(
                root.encodedPath to listOf(
                    entry(root.encodedPath, collection = true),
                    entry("${root.encodedPath}%E5%8F%A4%E7%B1%8D/", collection = true),
                    entry("${root.encodedPath}%E8%AB%96%E8%AA%9E.epub", length = 900),
                    entry("${root.encodedPath}cover.jpg"),
                ),
            ),
        )
        val listing = WebdavCatalogClient(client).browse(root, root, RemoteCredentials.Anonymous)

        assertEquals(listOf("古籍"), listing.categories.map { it.id })
        // The id is the path the next request is built from, and the
        // title is what the reader sees.
        assertEquals("古籍", listing.categories.single().title)
        assertEquals(listOf("論語"), listing.books.map { it.title })
        assertEquals("論語.epub", listing.books.single().remoteId)
        assertNull(listing.books.single().seriesName)
    }

    @Test
    fun `a folder shows PDFs beside its epubs`() = runBlocking {
        val root = "https://nas.local:5005/dav/%E7%94%B5%E5%AD%90%E4%B9%A6/".toHttpUrl()
        val client = FakeWebdav(
            mapOf(
                root.encodedPath to listOf(
                    entry(root.encodedPath, collection = true),
                    entry("${root.encodedPath}%E8%AB%96%E8%AA%9E.epub", length = 900),
                    entry("${root.encodedPath}%E6%89%8B%E5%86%8C.pdf", length = 4096),
                    entry("${root.encodedPath}cover.jpg"),
                ),
            ),
        )
        val listing = WebdavCatalogClient(client).browse(root, root, RemoteCredentials.Anonymous)

        assertEquals(listOf("手册", "論語"), listing.books.map { it.title })
        val pdf = listing.books.single { it.remoteId == "手册.pdf" }
        assertEquals("application/pdf", pdf.mediaType)
        assertEquals(4096L, pdf.sizeBytes)
        assertTrue(pdf.downloadHref!!.endsWith("%E6%89%8B%E5%86%8C.pdf"))
    }

    @Test
    fun `a walk finds PDFs beside the epubs`() = runBlocking {
        val client = FakeWebdav(
            mapOf(
                "/dav/" to listOf(
                    entry("/dav/", collection = true),
                    entry("/dav/%E7%94%B5%E5%AD%90%E4%B9%A6/", collection = true),
                    entry("/dav/readme.txt"),
                ),
                "/dav/%E7%94%B5%E5%AD%90%E4%B9%A6/" to listOf(
                    entry("/dav/%E7%94%B5%E5%AD%90%E4%B9%A6/", collection = true),
                    entry("/dav/%E7%94%B5%E5%AD%90%E4%B9%A6/%E6%89%8B%E5%86%8C.pdf", length = 4096),
                ),
            ),
        )
        val walked = mutableListOf<com.chmouel.liseur.data.remote.RemoteBook>()
        val walk = WebdavCatalogClient(client).allBooks(
            "https://nas.local:5005/dav/",
            RemoteCredentials.Basic("me", "secret"),
        ) { page -> walked += page }

        assertTrue(walk.complete)
        assertEquals(listOf("手册"), walked.map { it.title })
        assertEquals("电子书/手册.pdf", walked.single().remoteId)
        assertEquals("application/pdf", walked.single().mediaType)
    }

    @Test
    fun `a folder a server spells its own way is not a folder inside itself`() = runBlocking {
        val root = "https://nas.local:5005/dav/".toHttpUrl()
        val folder = root.newBuilder().addPathSegments("电子书/【13】").addPathSegment("").build()
        // The collection the server was asked about, answered with the
        // characters unencoded and no trailing slash: one folder, two
        // spellings, and the app must not read the second as a folder
        // inside the first.
        val client = FakeWebdav(mapOf(folder.encodedPath to listOf(entry("/dav/电子书/【13】"))))

        val listing = WebdavCatalogClient(client).browse(root, folder, RemoteCredentials.Anonymous)

        assertTrue(listing.categories.isEmpty())
        assertTrue(listing.books.isEmpty())
    }

    @Test
    fun `a walk does not descend into a folder that lists itself`() = runBlocking {
        val root = "https://nas.local:5005/dav/".toHttpUrl()
        val folder = root.newBuilder().addPathSegments("电子书/【13】").addPathSegment("").build()
        val self = entry("/dav/电子书/【13】")
        val client = FakeWebdav(
            mapOf(
                root.encodedPath to listOf(entry(root.encodedPath, collection = true), entry(folder.encodedPath, collection = true)),
                folder.encodedPath to listOf(self),
            ),
        )

        val found = mutableListOf<com.chmouel.liseur.data.remote.RemoteBook>()
        val walk = WebdavCatalogClient(client).allBooks(root.toString(), RemoteCredentials.Anonymous) { found += it }

        assertTrue(walk.complete)
        assertTrue(found.isEmpty())
    }

    @Test
    fun `a deep folder with no epubs does not list itself`() = runBlocking {
        val root = "https://nas.local:5005/dav/".toHttpUrl()
        val one = "/dav/%E7%94%B5%E5%AD%90%E4%B9%A6/"
        val two = one + "%E3%80%9013%E3%80%91/"
        val three = two + "%E7%BB%86%E8%AE%B2/"
        val client = FakeWebdav(
            mapOf(
                one to listOf(
                    entry(one, collection = true),
                    entry(two, collection = true),
                ),
                two to listOf(
                    entry(two, collection = true),
                    entry(three, collection = true),
                ),
                three to listOf(entry(three, collection = true)),
            ),
        )
        val walk = WebdavCatalogClient(client)
        val start = one.substringAfter("/dav/").trim('/')
        val deeper = "电子书/【13】/细讲"
        val folder = root.newBuilder().addPathSegments(deeper).addPathSegment("").build()
        val listing = walk.browse(root, folder, RemoteCredentials.Anonymous)
        println("categories=" + listing.categories.map { it.id } + " books=" + listing.books.size)

        val all = mutableListOf<com.chmouel.liseur.data.remote.RemoteBook>()
        val result = walk.allBooks(root.toString(), RemoteCredentials.Anonymous) { all += it }
        println("walk complete=" + result.complete + " books=" + all.size)
        assertEquals(0, all.size)
        assertTrue(result.complete)
    }

    @Test
    fun `a folder with nothing in it is an empty listing, not a failure`() = runBlocking {
        val root = "https://nas.local:5005/dav/".toHttpUrl()
        val client = FakeWebdav(
            mapOf(root.encodedPath to listOf(entry(root.encodedPath, collection = true))),
        )
        val listing = WebdavCatalogClient(client).browse(root, root, RemoteCredentials.Anonymous)
        assertTrue(listing.categories.isEmpty())
        assertTrue(listing.books.isEmpty())
    }

    @Test
    fun `the start folder is the address plus the path the reader typed`() {
        val setup = WebdavSetupClient()
        val root = "https://nas.local:5005/dav/"
        assertEquals(
            "https://nas.local:5005/dav/%E7%94%B5%E5%AD%90%E4%B9%A6/",
            setup.startFolder(root, "电子书")?.toString(),
        )
        // All the spellings of one folder are one folder.
        assertEquals(setup.startFolder(root, "电子书"), setup.startFolder(root, "/电子书/"))
        assertEquals(setup.startFolder(root, "a/b"), setup.startFolder(root, "a/b/"))
        assertEquals(root.toHttpUrl(), setup.startFolder(root, ""))
        assertEquals(root.toHttpUrl(), setup.startFolder(root, "  "))
        // Above the address that was typed is not a start folder.
        assertNull(setup.startFolder(root, "../.."))
    }

    @Test
    fun `the start path read back out of a saved account is what was typed`() {
        val base = "https://nas.local:5005/dav/"
        assertEquals("电子书", startPathOf(base, "https://nas.local:5005/dav/%E7%94%B5%E5%AD%90%E4%B9%A6/"))
        assertEquals("古籍/先秦", startPathOf(base, "https://nas.local:5005/dav/%E5%8F%A4%E7%B1%8D/%E5%85%88%E7%A7%A6/"))
        assertEquals("", startPathOf(base, base))
        assertEquals("", startPathOf(base, null))
        // A folder on another host is not inside this share.
        assertEquals("", startPathOf(base, "https://other.local/dav/%E7%94%B5%E5%AD%90%E4%B9%A6/"))
    }

    private fun entry(href: String, collection: Boolean = false, length: Long? = null) =
        WebdavEntry(href = href, isCollection = collection, length = length)

    /** Answers from a fixed map of folder → entries, the way a share would. */
    private class FakeWebdav(private val tree: Map<String, List<WebdavEntry>>) : WebdavClient() {
        override fun list(folder: HttpUrl, credentials: RemoteCredentials): List<WebdavEntry> =
            tree[folder.encodedPath] ?: emptyList()
    }
}
