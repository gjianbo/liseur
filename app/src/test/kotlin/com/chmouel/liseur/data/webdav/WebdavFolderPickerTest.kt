package com.chmouel.liseur.data.webdav

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The two rules a start folder is read by: which folders a level offers,
 * and what a typed path means.
 *
 * Both are small and both have already gone wrong once — a folder that
 * starts with the name of its parent, a file manager's own working
 * copies, a path typed with a leading slash — so they are pinned here
 * rather than only on a server.
 */
class WebdavFolderPickerTest {

    private val root = "https://nas.local:5005/dav/".toHttpUrl()

    private fun entry(href: String, collection: Boolean = true) =
        WebdavEntry(href = href, isCollection = collection)

    @Test
    fun `a level offers its folders and not its files`() {
        val names = WebdavFolderPicker.folderNames(
            root,
            root,
            listOf(
                entry("/dav/AI/"),
                entry("/dav/电子书/"),
                entry("/dav/books.epub", collection = false),
                entry("/dav/notes.txt", collection = false),
            ),
        )

        assertEquals(listOf("AI", "电子书"), names)
    }

    @Test
    fun `the folder being listed is not one of its own children`() {
        val folder = "https://nas.local:5005/dav/电子书/".toHttpUrl()
        val names = WebdavFolderPicker.folderNames(
            root,
            folder,
            listOf(entry("/dav/电子书/"), entry("/dav/电子书/人民文学出版社/")),
        )

        assertEquals(listOf("人民文学出版社"), names)
    }

    @Test
    fun `a child of a folder named after its parent keeps its whole name`() {
        // `A` and `AI` at one level: trimming a string prefix would turn
        // AI into I, or drop it as "the folder itself".
        val folder = "https://nas.local:5005/dav/A/".toHttpUrl()
        val names = WebdavFolderPicker.folderNames(
            root,
            folder,
            listOf(entry("/dav/A/AI/"), entry("/dav/A/ABC/")),
        )

        assertEquals(listOf("AI", "ABC"), names)
    }

    @Test
    fun `a file manager's own working copies are left out`() {
        val names = WebdavFolderPicker.folderNames(
            root,
            root,
            listOf(entry("/dav/.openlist-copy-1/"), entry("/dav/books/"), entry("/dav/.hidden/book/")),
        )

        assertEquals(listOf("books"), names)
    }

    @Test
    fun `a folder listed twice is answered once`() {
        // The dialog keys its rows by name; a server that names the same
        // collection twice would otherwise crash it on a duplicate key.
        val names = WebdavFolderPicker.folderNames(
            root,
            root,
            listOf(entry("/dav/books/"), entry("/dav/books"), entry("books/")),
        )

        assertEquals(listOf("books"), names)
    }

    @Test
    fun `nothing outside the share is offered`() {
        val names = WebdavFolderPicker.folderNames(
            root,
            root,
            listOf(entry("/elsewhere/books/"), entry("/dav/inside/")),
        )

        assertEquals(listOf("inside"), names)
    }

    @Test
    fun `a percent-encoded name is shown decoded, the way it is typed`() {
        val names = WebdavFolderPicker.folderNames(
            root,
            root,
            listOf(entry("/dav/%E7%94%B5%E5%AD%90%E4%B9%A6/")),
        )

        assertEquals(listOf("电子书"), names)
    }

    @Test
    fun `a start path is read the same however it is typed`() {
        val base = "https://nas.local:5005/dav"

        // Empty is the share root itself, spelled as the address was.
        assertEquals(base.toHttpUrl(), startFolderUrl(base, ""))
        assertEquals(base.toHttpUrl(), startFolderUrl(base, "   "))
        assertEquals(
            "https://nas.local:5005/dav/%E7%94%B5%E5%AD%90%E4%B9%A6/",
            startFolderUrl(base, "电子书")?.toString(),
        )
        assertEquals(
            startFolderUrl(base, "电子书"),
            startFolderUrl(base, "/电子书/"),
        )
        assertEquals(startFolderUrl(base, "古籍/先秦"), startFolderUrl(base, "古籍/先秦/"))
        // Above the address that was typed is not a folder anyone meant.
        assertNull(startFolderUrl(base, "../.."))
        assertNull(startFolderUrl("not a url", "电子书"))
    }
}
