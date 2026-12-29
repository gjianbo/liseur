package com.chmouel.liseur.data.liseursync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.markdown.MdShelfBridge
import com.chmouel.liseur.ui.library.livesOnlyOnThisDevice
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A downloaded Markdown book is the server's, not a book only on this device. */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdBundleDownloadLinkTest {

    private lateinit var context: Context
    private lateinit var db: LiseurDatabase
    private val localId = "fb87c5583ec16f01"
    private val url get() = MdShelfBridge.urlFor(localId)

    @Before
    fun open(): Unit = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        db.bookDao().upsert(
            Book(
                url = url,
                title = "A book",
                author = null,
                coverPath = null,
                source = MdShelfBridge.SOURCE,
                addedAt = 1000,
                lastOpenedAt = null,
                downloadState = DownloadState.DOWNLOADED,
            ),
        )
    }

    @After
    fun close() {
        db.close()
    }

    @Test
    fun `a downloaded bundle gets the server id and stops being only local`() = runBlocking {
        assertTrue(db.bookDao().getByUrl(url)!!.livesOnlyOnThisDevice())

        linkDownloadedBundle(db.bookDao(), localId, "srv-1")

        val linked = db.bookDao().getByUrl(url)!!
        assertEquals("srv-1", linked.remoteUuid)
        assertEquals("/v1/books/srv-1/download", linked.downloadHref)
        assertFalse(linked.livesOnlyOnThisDevice())
    }

    @Test
    fun `a row already linked to another server id is left alone`() = runBlocking {
        db.bookDao().linkToRemote(url, "srv-other", "/v1/books/srv-other/download", null, 1)

        linkDownloadedBundle(db.bookDao(), localId, "srv-1")

        assertEquals("srv-other", db.bookDao().getByUrl(url)!!.remoteUuid)
    }
}
