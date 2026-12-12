package com.chmouel.liseur.data.markdown

import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.DownloadState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The predicate the sync peer asks before naming a book.
 *
 * A Markdown stub is registered with `downloadState = DOWNLOADED`, which makes
 * `Book.openableUrl` non-null; anything reading that to decide a book is worth
 * syncing has to be able to tell the two apart. See
 * `docs/UPSTREAM_EDITS.md`.
 */
class MdShelfSyncTest {

    private fun shelved(url: String) = Book(
        url = url,
        title = "A book",
        author = "An author",
        coverPath = null,
        source = null,
        addedAt = 0,
        lastOpenedAt = null,
        downloadState = DownloadState.DOWNLOADED,
    )

    @Test
    fun aMarkdownStubIsNotABookToSync() {
        assertTrue(shelved(MdShelfBridge.urlFor("chapter-tree")).isMarkdownBook())
    }

    @Test
    fun aRealFileIsABookToSync() {
        assertFalse(shelved("/storage/emulated/0/Books/harness.epub").isMarkdownBook())
        assertFalse(
            shelved(
                "content://com.android.externalstorage.documents/tree/primary%3ABooks/document/primary%3ABooks%2Fx.epub",
            ).isMarkdownBook(),
        )
    }

    @Test
    fun thePrefixOnlyMatchesAtTheStart() {
        // A URL that merely mentions the scheme somewhere is not a stub, and a
        // predicate written with `contains` would quietly hide real books.
        assertFalse(shelved("https://example.test/md:chapter-tree").isMarkdownBook())
    }
}
