package com.chmouel.liseur.data.remote

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.calibre.CredentialCipher
import com.chmouel.liseur.data.library.BookRemoval
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.markdown.MdAnnotationCursor
import com.chmouel.liseur.data.markdown.MdAnnotationSync
import com.chmouel.liseur.data.markdown.MdAnnotationWork
import com.chmouel.liseur.data.markdown.MdBook
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdNote
import com.chmouel.liseur.data.markdown.MdSyncCursor
import com.chmouel.liseur.data.markdown.MdSyncEvent
import com.chmouel.liseur.data.markdown.MdSyncPushed
import com.chmouel.liseur.data.markdown.MdSyncSeed
import com.chmouel.liseur.data.markdown.MdSyncStore
import javax.crypto.KeyGenerator
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What happens to Markdown sync state when its account goes away or is
 * renamed: disconnecting, switching accounts, and a connect that carries the
 * state to a new key. The cursor, position staging and annotation agreements
 * in `mdbooks.db` go with (or follow) the account; the marks themselves stay.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class MdAnnotationLifecycleTest {

    private lateinit var db: LiseurDatabase
    private lateinit var md: MdDatabase
    private lateinit var store: MdSyncStore

    @Before
    fun open() {
        CredentialCipher.keyForTesting =
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<android.app.Application>(),
            LiseurDatabase::class.java,
        ).build()
        md = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<android.app.Application>(),
            MdDatabase::class.java,
        ).build()
        store = MdSyncStore(md)
    }

    @After
    fun close() {
        db.close()
        md.close()
        CredentialCipher.keyForTesting = null
    }

    @Test
    fun `disconnecting forgets the Markdown sync rows and keeps the marks`() = runTest {
        val repository = repository(FixedSetup(deviceId = "dev-1", accountId = "acc-1"))
        repository.connectLiseurSyncToken(BASE, "token-1")
        val key = requireNotNull(db.remoteServerDao().get()).accountKey
        seedLocalMarks(key)
        seedMdSync(key)

        repository.disconnect()

        assertCleared(key)
        assertEquals(1, md.notes().list("b1").size)
        assertEquals(1, md.bookmarks().list("b1").size)
        assertEquals("the wire id stays on the mark", "md1-wire-note", md.notes().get("n_1")!!.wireId)
        assertEquals("disconnect leaves ownership alone", key, md.notes().get("n_1")!!.ownerAccount)
        assertEquals(key, md.bookmarks().get("b_1")!!.ownerAccount)
    }

    @Test
    fun `pairing as somebody else does not hand them the last account's Markdown state`() = runTest {
        val first = repository(FixedSetup(deviceId = "dev-1", accountId = "acc-1"))
        first.connectLiseurSyncToken(BASE, "token-1")
        val oldKey = requireNotNull(db.remoteServerDao().get()).accountKey
        seedLocalMarks(oldKey)
        seedMdSync(oldKey)

        repository(FixedSetup(deviceId = "dev-2", accountId = "acc-2")).connectLiseurSyncToken(BASE, "token-x")

        assertCleared(oldKey)
        assertEquals(1, md.notes().list("b1").size)
        assertEquals(1, md.bookmarks().list("b1").size)
        val newKey = requireNotNull(db.remoteServerDao().get()).accountKey
        assertEquals(0, md.annotationSync().countAccount(newKey))
        assertEquals("the marks keep the old account's ownership", oldKey, md.notes().get("n_1")!!.ownerAccount)
        assertEquals(oldKey, md.bookmarks().get("b_1")!!.ownerAccount)
        assertTrue("the new account does not see the old account's marks", md.notes().listVisible("b1", newKey).isEmpty())
        assertTrue(md.bookmarks().listVisible("b1", newKey).isEmpty())
    }

    @Test
    fun `a rekey carries every Markdown sync row to the new key unchanged`() = runTest {
        val setup = MutableSetup(deviceId = "dev-1", accountId = null)
        val repository = repository(setup)
        repository.connectLiseurSyncToken(BASE, "token-1")
        val oldKey = requireNotNull(db.remoteServerDao().get()).accountKey
        assertEquals("liseursync|$BASE|dev-1", oldKey)
        seedLocalMarks(oldKey)
        seedMdSync(oldKey)

        setup.accountId = "acc-1"
        repository.connectLiseurSyncToken(BASE, "token-2")

        val newKey = requireNotNull(db.remoteServerDao().get()).accountKey
        assertEquals("liseursync|$BASE|acc-1", newKey)
        assertEquals(0, md.annotationSync().countAccount(oldKey))
        assertEquals(0, md.sync().accountRowCount(oldKey))
        val rows = md.annotationSync().syncFor(newKey)
        assertEquals(1, rows.size)
        assertEquals("wire-1", rows.single().wireId)
        assertEquals(2L, rows.single().rev)
        assertEquals(7L, rows.single().seq)
        assertEquals("fp", rows.single().ackedFingerprint)
        assertNotNull(md.annotationSync().cursor(newKey))
        assertEquals(10L, md.annotationSync().cursor(newKey)!!.nextSince)
        assertNotNull(md.annotationSync().work(newKey, "work-a"))
        assertEquals(4, md.sync().accountRowCount(newKey))
        // The marks and their own wire ids are untouched.
        assertEquals("md1-wire-note", md.notes().get("n_1")!!.wireId)
        assertEquals("md1-wire-mark", md.bookmarks().get("b_1")!!.wireId)
        assertEquals("rekey carries note ownership", newKey, md.notes().get("n_1")!!.ownerAccount)
        assertEquals("rekey carries ribbon ownership", newKey, md.bookmarks().get("b_1")!!.ownerAccount)
        assertTrue(md.notes().listVisible("b1", newKey).map { it.noteId } == listOf("n_1"))
    }

    @Test
    fun `a rekey is refused whole when the target key already holds Markdown rows`() = runTest {
        val setup = MutableSetup(deviceId = "dev-1", accountId = null)
        val repository = repository(setup)
        repository.connectLiseurSyncToken(BASE, "token-1")
        val oldKey = requireNotNull(db.remoteServerDao().get()).accountKey
        seedLocalMarks(oldKey)
        seedMdSync(oldKey)
        val targetKey = "liseursync|$BASE|acc-1"
        // Something already lives under the target key in mdbooks.db, which
        // the main database's occupancy check cannot see.
        md.annotationSync().putCursor(MdAnnotationCursor(targetKey, 1, 1, 1))

        setup.accountId = "acc-1"
        repository.connectLiseurSyncToken(BASE, "token-2")

        assertEquals("the account keeps its old key", oldKey, requireNotNull(db.remoteServerDao().get()).accountKey)
        assertEquals(1, md.annotationSync().syncFor(oldKey).size)
        assertNotNull(md.annotationSync().cursor(oldKey))
        assertNotNull(md.annotationSync().work(oldKey, "work-a"))
        assertEquals(4, md.sync().accountRowCount(oldKey))
        assertEquals("the target key's rows are untouched", 1L, md.annotationSync().cursor(targetKey)!!.nextSince)
        assertEquals("none of the moved state landed on the target", 0, md.annotationSync().syncFor(targetKey).size)
        assertEquals("a refused rekey leaves ownership under the old key", oldKey, md.notes().get("n_1")!!.ownerAccount)
        assertEquals(oldKey, md.bookmarks().get("b_1")!!.ownerAccount)
    }

    // -- Fixture -----------------------------------------------------------

    private suspend fun assertCleared(key: String) {
        assertTrue(md.annotationSync().syncFor(key).isEmpty())
        assertNull(md.annotationSync().cursor(key))
        assertTrue(md.annotationSync().works(key).isEmpty())
        assertEquals(0, md.annotationSync().countAccount(key))
        assertEquals(0, md.sync().accountRowCount(key))
        assertEquals(0, md.sync().eventCount(key))
    }

    private suspend fun seedLocalMarks(owner: String? = null) {
        md.books().upsert(MdBook("b1", "A book", "", "ZIP", rootPath = "/tmp/b1", chapterCount = 1))
        md.chapters().upsertAll(
            listOf(
                MdChapter("c1", "b1", orderSort = 0, ident = "chapters/01.md", title = "One", markdown = "", html = "", anchor = "a0"),
            ),
        )
        md.notes().upsert(
            MdNote(
                noteId = "n_1", bookId = "b1", chapterId = "c1", anchor = "r:1:2",
                kind = "NOTE", selectedText = "the passage", note = "my thought", tint = "YELLOW",
                chapter = "One", createdAt = 10, updatedAt = 20,
                wireId = "md1-wire-note", chapterPath = "chapters/01.md",
                ownerAccount = owner,
            ),
        )
        md.bookmarks().upsert(
            MdBookmark(
                bookId = "b1", chapterId = "c1", anchor = "b:1:0.5", createdAt = 30,
                text = "a ribbon", chapter = "One",
                wireId = "md1-wire-mark", chapterPath = "chapters/01.md", bookmarkId = "b_1",
                ownerAccount = owner,
            ),
        )
    }

    private suspend fun seedMdSync(key: String) {
        md.annotationSync().upsertSync(
            MdAnnotationSync(
                accountKey = key, wireId = "wire-1", bookId = "b1", workId = "work-a",
                rev = 2, seq = 7, ackedFingerprint = "fp",
            ),
        )
        md.annotationSync().putCursor(MdAnnotationCursor(key, 10, 10, 100))
        md.annotationSync().putWork(MdAnnotationWork(key, "work-a", 100))
        md.sync().putCursor(MdSyncCursor(key, "positions", 5, 100))
        md.sync().insertEvent(
            MdSyncEvent(
                accountKey = key, stream = "positions", seq = 6, workId = "work-a",
                opId = "op-6", kind = "position", payload = "{}", reason = "pending", receivedAt = 100,
            ),
        )
        md.sync().putSeed(MdSyncSeed(key, "work-a", "new_binding", 100))
        md.sync().putPushed(MdSyncPushed(key, "b1", 5, 100))
    }

    private fun repository(setup: ServerSetup) = RemoteAccountRepository(
        dao = db.remoteServerDao(),
        bookDao = db.bookDao(),
        progressDao = db.readingProgressDao(),
        bookRemoval = BookRemoval(
            db.bookDao(),
            db.readingSessionDao(),
            db.syncPeerStateDao(),
            db.workIdentityDao(),
            db.readingProgressDao(),
            db.annotationDao(),
            db.annotationSyncDao(),
        ),
        seriesExtraDao = db.seriesExtraDao(),
        peerStateDao = db.syncPeerStateDao(),
        identityDao = db.workIdentityDao(),
        annotationSyncDao = db.annotationSyncDao(),
        setups = mapOf(ServerKind.LISEUR_SYNC to setup),
        forgetMarkdownPeer = { key -> store.forgetAccount(key) },
        rekeyMarkdownPeer = { from, to ->
            store.rekeyAccount(from, to)
        },
        markdownPeerOccupied = { key -> store.accountOccupied(key) },
    )

    private class FixedSetup(private val deviceId: String, private val accountId: String) : ServerSetup {
        private var mints = 0

        override suspend fun connect(
            rawUrl: String,
            credentials: RemoteCredentials,
            allowHttp: Boolean,
        ): SetupResult = SetupResult.Success(
            ServerCapabilities(
                baseUrl = rawUrl,
                canDownload = true,
                accountId = deviceId,
                displayName = "reader",
                liseurToken = "token-${++mints}",
                liseurAccountId = accountId,
            ),
        )
    }

    /** A liseur-sync install that learns the account's stable id on a later connect. */
    private class MutableSetup(var deviceId: String, var accountId: String?) : ServerSetup {
        private var mints = 0

        override suspend fun connect(
            rawUrl: String,
            credentials: RemoteCredentials,
            allowHttp: Boolean,
        ): SetupResult = SetupResult.Success(
            ServerCapabilities(
                baseUrl = rawUrl,
                canDownload = true,
                accountId = deviceId,
                displayName = "reader",
                liseurToken = "token-${++mints}",
                liseurAccountId = accountId,
            ),
        )
    }

    private companion object {
        const val BASE = "https://sync.example"
    }
}
