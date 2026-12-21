package com.chmouel.liseur.ui.library

import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import com.chmouel.liseur.data.calibre.BookDownloadRepository
import com.chmouel.liseur.data.calibre.CredentialCipher
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.library.BookRemoval
import com.chmouel.liseur.data.opds.FreeCatalog
import com.chmouel.liseur.data.remote.BrowseCatalogRepository
import com.chmouel.liseur.data.remote.PriorConnection
import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.data.remote.RemoteRouter
import com.chmouel.liseur.data.remote.ServerCapabilities
import com.chmouel.liseur.data.remote.ServerKind
import com.chmouel.liseur.data.remote.ServerSetup
import com.chmouel.liseur.data.remote.SetupFailure
import com.chmouel.liseur.data.remote.SetupResult
import javax.crypto.KeyGenerator
import com.chmouel.liseur.data.remote.BrowseHealth
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the free-catalog chooser does with a tap.
 *
 * The catalog is a network away, so the interesting behaviour is all
 * around the wait: a second tap, a failure, a dismissal. Each test here
 * pins one of those, because each one is a way to end up with two
 * connections to the same catalog or none at all.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class BrowseLibrariesViewModelTest {

    private lateinit var db: LiseurDatabase
    private lateinit var setup: FakeSetup
    private lateinit var models: ViewModelStore
    private var modelCount = 0

    /** One share, two logins: the case a name and an account key both exist for. */
    private val SHARED_ADDRESS = "https://nas.local:5005/dav"

    @Before
    fun open() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        // Inline executors: on Room's own threads the view model's
        // collectors resume after runCurrent() has returned, and can touch
        // Main while the next test is installing its dispatcher.
        db = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(context, Configuration.Builder().setExecutor { it.run() }.build())
        }
        setup = FakeSetup()
        models = ViewModelStore()
        CredentialCipher.keyForTesting = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }

    @After
    fun close() {
        models.clear()
        CredentialCipher.keyForTesting = null
        db.close()
    }

    private fun model(beginConnection: () -> () -> Unit = { {} }): BrowseLibrariesViewModel {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val removal = BookRemoval(
            db.bookDao(),
            db.readingSessionDao(),
            db.syncPeerStateDao(),
            db.workIdentityDao(),
            db.readingProgressDao(),
            db.annotationDao(),
            db.annotationSyncDao(),
        )
        val model = BrowseLibrariesViewModel(
            BrowseCatalogRepository(
                servers = db.remoteServerDao(),
                books = db.bookDao(),
                orbitBindings = db.bookOrbitBindingDao(),
                removal = removal,
                downloads = BookDownloadRepository(
                    context,
                    db.bookDao(),
                    removal,
                    CoroutineScope(Dispatchers.Unconfined),
                ),
                router = RemoteRouter(
                    serverDao = db.remoteServerDao(),
                    catalogs = emptyMap(),
                    files = emptyMap(),
                    positions = emptyMap(),
                ),
                setups = ServerKind.entries.associateWith { setup },
                orbitCatalog = { error("not a BookOrbit catalog") },
                inTransaction = { it() },
                metadata = db.bookMetadataDao(),
            ),
            beginConnection,
        )
        // Kept so the view model's own coroutines are cancelled before the
        // test dispatcher is uninstalled; one still collecting Room flows
        // would race the reset.
        models.put("browse-${modelCount++}", model)
        return model
    }

    private fun withMain(block: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            block()
        } finally {
            models.clear()
            // Download progress comes from WorkManager's serial executor, and
            // an emission in flight there reads Main. A lookup queued behind
            // it returns once that executor has gone quiet.
            WorkManager.getInstance(ApplicationProvider.getApplicationContext())
                .getWorkInfosByTag("browse-test-drain").get()
            Dispatchers.resetMain()
        }
    }

    /** Waits for the saved list the chooser matches against. */
    private suspend fun ready(model: BrowseLibrariesViewModel) {
        model.state.first { it.savedLoaded }
    }

    @Test
    fun `a catalog already saved is reopened instead of probed again`() = withMain {
        db.remoteServerDao().upsert(saved(FreeCatalog.GUTENBERG.address))
        val model = model()
        ready(model)
        model.openFreeCatalogs()
        model.connectPreset(FreeCatalog.GUTENBERG)
        runCurrent()

        assertEquals(0, setup.calls)
        assertEquals(2L, model.state.value.serverId)
        assertFalse(model.state.value.chooserOpen)
        assertNull(model.state.value.connectingPreset)
        assertEquals(1, db.remoteServerDao().browseServers().size)
    }

    @Test
    fun `only a newly connected preset reports a connection`() = withMain {
        var reports = 0
        val model = model { { reports++ } }
        ready(model)
        model.openFreeCatalogs()
        model.connectPreset(FreeCatalog.GUTENBERG)
        runCurrent()
        assertEquals(1, reports)
        model.openFreeCatalogs()
        model.connectPreset(FreeCatalog.GUTENBERG)
        runCurrent()
        assertEquals(1, reports)
    }

    @Test
    fun `a second tap while the first is still connecting starts nothing`() = withMain {
        setup.gate = CompletableDeferred()
        val model = model()
        ready(model)
        model.openFreeCatalogs()
        model.connectPreset(FreeCatalog.GUTENBERG)
        runCurrent()
        model.connectPreset(FreeCatalog.GUTENBERG)
        setup.gate?.complete(Unit)
        model.state.first { it.serverId != null }

        assertEquals(1, setup.calls)
        assertEquals(FreeCatalog.GUTENBERG.address, db.remoteServerDao().browseServers().single().catalogUrl)
        assertFalse(model.state.value.chooserOpen)
    }

    @Test
    fun `adding a library leaves the reader on the list, not inside it`() = withMain {
        val model = model()
        ready(model)
        // Custom is the kind the fake setup answers for; where the
        // library is does not change where the reader lands.
        model.openForm(ServerKind.CUSTOM)
        model.signIn(ServerKind.CUSTOM, FreeCatalog.GUTENBERG.address, "", "", "", "", false)
        model.state.first { it.signedIn != null }
        model.save("A share", "")
        model.state.first { !it.connecting }

        // Adding a source and picking a book from it are two decisions.
        assertNull(model.state.value.serverId)
        assertFalse(model.state.value.formOpen)
        assertEquals(1, db.remoteServerDao().browseServers().size)
    }

    @Test
    fun `a failed catalog keeps the chooser open and retries in place`() = withMain {
        setup.result = SetupResult.Failure(SetupFailure.Unreachable("No answer", httpMayWork = false))
        val model = model()
        ready(model)
        model.openFreeCatalogs()
        model.connectPreset(FreeCatalog.GUTENBERG)
        runCurrent()

        assertTrue(model.state.value.chooserOpen)
        assertEquals(FreeCatalog.GUTENBERG, model.state.value.presetFailure)
        assertNull(model.state.value.serverId)
        assertTrue(db.remoteServerDao().browseServers().isEmpty())

        setup.result = SetupResult.Success(capabilities(FreeCatalog.GUTENBERG.address))
        model.connectPreset(FreeCatalog.GUTENBERG)
        model.state.first { it.serverId != null }

        assertFalse(model.state.value.chooserOpen)
        assertNull(model.state.value.presetFailure)
        val saved = db.remoteServerDao().browseServers().single()
        assertEquals(FreeCatalog.GUTENBERG.address, saved.catalogUrl)
        assertEquals(saved.id, model.state.value.serverId)
    }

    @Test
    fun `dismissing the chooser cancels the connection it started`() = withMain {
        setup.gate = CompletableDeferred()
        val model = model()
        ready(model)
        model.openFreeCatalogs()
        model.connectPreset(FreeCatalog.GUTENBERG)
        runCurrent()
        model.closeChooser()
        setup.gate?.complete(Unit)
        runCurrent()

        assertFalse(model.state.value.chooserOpen)
        assertNull(model.state.value.connectingPreset)
        assertNull(model.state.value.serverId)
        assertTrue(db.remoteServerDao().browseServers().isEmpty())
        assertFalse(model.state.value.canGoBack)
    }

    @Test
    fun `a chooser opened from the library leaves it when dismissed empty`() = withMain {
        val model = model()
        ready(model)
        model.openFreeCatalogs(fromLibrary = true)
        assertTrue(model.state.value.chooserFromLibrary)
        model.closeChooser()

        assertTrue(model.state.value.leaveForLibrary)
        model.leaveForLibraryHandled()
        assertFalse(model.state.value.leaveForLibrary)
    }

    @Test
    fun `a catalog left open earlier does not keep the library's chooser from leaving`() = withMain {
        db.remoteServerDao().upsert(saved(FreeCatalog.GUTENBERG.address))
        val model = model()
        ready(model)
        model.openFreeCatalogs()
        model.connectPreset(FreeCatalog.GUTENBERG)
        runCurrent()
        assertEquals(2L, model.state.value.serverId)
        // The reader left the browser, which keeps the catalog it was on.
        model.leave()
        assertEquals(2L, model.state.value.serverId)

        model.openFreeCatalogs(fromLibrary = true)
        model.closeChooser()

        assertTrue(model.state.value.leaveForLibrary)
    }

    @Test
    fun `the screen's own chooser stays on the saved catalogs when dismissed`() = withMain {
        val model = model()
        ready(model)
        model.openFreeCatalogs()
        model.closeChooser()

        assertFalse(model.state.value.leaveForLibrary)
    }

    @Test
    fun `picking a catalog from the library chooser does not leave the browser`() = withMain {
        db.remoteServerDao().upsert(saved(FreeCatalog.GUTENBERG.address))
        val model = model()
        ready(model)
        model.openFreeCatalogs(fromLibrary = true)
        model.connectPreset(FreeCatalog.GUTENBERG)
        runCurrent()

        assertFalse(model.state.value.leaveForLibrary)
        assertEquals(2L, model.state.value.serverId)
    }

    @Test
    fun `a catalog picked from the form opens instead of leaving the form behind`() = withMain {
        db.remoteServerDao().upsert(saved(FreeCatalog.GUTENBERG.address))
        val model = model()
        ready(model)
        model.openForm()
        model.openFreeCatalogs()
        model.connectPreset(FreeCatalog.GUTENBERG)
        runCurrent()

        assertFalse(model.state.value.formOpen)
        assertFalse(model.state.value.chooserOpen)
        assertEquals(2L, model.state.value.serverId)
    }

    @Test
    fun `back closes the chooser before the form under it`() = withMain {
        val model = model()
        ready(model)
        model.openForm()
        model.openFreeCatalogs()

        assertTrue(model.back())
        assertFalse(model.state.value.chooserOpen)
        assertTrue(model.state.value.formOpen)

        assertTrue(model.back())
        assertFalse(model.state.value.formOpen)
    }

    @Test
    fun `a refused sign-in saves nothing and asks for nothing else`() = withMain {
        // A name and a start folder only mean something about a server
        // that answered: asking for them first and saving afterwards
        // would leave a row behind for every wrong password.
        setup.result = SetupResult.Failure(SetupFailure.BadCredentials)
        val model = model()
        ready(model)
        model.openForm(ServerKind.CUSTOM)
        model.signIn(ServerKind.CUSTOM, SHARED_ADDRESS, "alice", "wrong", "", "", false)
        model.state.first { !it.connecting }

        assertEquals(SetupFailure.BadCredentials, model.state.value.connectionFailure)
        assertNull(model.state.value.signedIn)
        assertTrue(model.state.value.formOpen)
        assertTrue(db.remoteServerDao().browseServers().isEmpty())
        // Signed in once, asked once: a form that probed again on the way
        // out would be telling the server twice that a password is wrong.
        assertEquals(1, setup.calls)
    }

    @Test
    fun `a name given while connecting is what the list shows, and can change`() = withMain {
        setup.result = SetupResult.Success(capabilities(SHARED_ADDRESS))
        val model = model()
        ready(model)
        model.openForm(ServerKind.CUSTOM)
        model.signIn(ServerKind.CUSTOM, SHARED_ADDRESS, "", "", "", "", false)
        model.state.first { it.signedIn != null }
        model.save("Study share A", "")
        model.state.first { !it.connecting }

        val saved = db.remoteServerDao().browseServers().single()
        assertEquals("Study share A", saved.displayName)

        model.rename(saved.id, "  Study share B  ")
        model.state.first { it.saved.single().displayName == "Study share B" }

        // An emptied name goes back to the address rather than to a blank
        // line in a list whose job is telling connections apart.
        model.rename(saved.id, "   ")
        model.state.first { it.saved.single().displayName == null }
    }

    @Test
    fun `a second library at one address is added beside the first`() = withMain {
        setup.result = SetupResult.Success(capabilities(SHARED_ADDRESS))
        val model = model()
        ready(model)
        model.openForm(ServerKind.CUSTOM)
        model.signIn(ServerKind.CUSTOM, SHARED_ADDRESS, "", "", "", "", false)
        model.state.first { it.signedIn != null }
        model.save("A", "")
        model.state.first { !it.connecting }
        // The same address again, under another name: a share is not an
        // account, and the list holds one card per shelf, not per host.
        model.signIn(ServerKind.CUSTOM, SHARED_ADDRESS, "", "", "", "", false)
        model.state.first { it.signedIn != null }
        model.save("B", "")
        model.state.first { it.saved.size == 2 }

        val saved = db.remoteServerDao().browseServers()
        assertEquals(listOf("A", "B"), saved.map { it.displayName })
        assertEquals(2, saved.map { it.id }.toSet().size)
    }

    @Test
    fun `a save on its way is not abandoned by closing the form`() = withMain {
        // The write may already have landed when the ✕ is pressed;
        // cancelling it then leaves either a library nobody saw being
        // added or a request whose answer is thrown away.
        setup.result = SetupResult.Success(capabilities(SHARED_ADDRESS))
        val model = model()
        ready(model)
        model.openForm(ServerKind.CUSTOM)
        model.signIn(ServerKind.CUSTOM, SHARED_ADDRESS, "", "", "", "", false)
        model.state.first { it.signedIn != null }

        setup.gate = CompletableDeferred()
        model.save("Study share A", "")
        runCurrent()
        model.closeForm()
        assertTrue(model.state.value.formOpen)

        setup.gate?.complete(Unit)
        model.state.first { it.saved.isNotEmpty() }
        assertFalse(model.state.value.formOpen)
        assertEquals("Study share A", model.state.value.saved.single().displayName)
    }

    @Test
    fun `a second sign-in while the first is still running asks nothing new`() = withMain {
        setup.gate = CompletableDeferred()
        val model = model()
        ready(model)
        model.openForm(ServerKind.CUSTOM)
        model.signIn(ServerKind.CUSTOM, SHARED_ADDRESS, "", "", "", "", false)
        runCurrent()
        model.signIn(ServerKind.CUSTOM, SHARED_ADDRESS, "", "", "", "", false)
        setup.gate?.complete(Unit)
        model.state.first { it.signedIn != null }

        assertEquals(1, setup.calls)
    }

    @Test
    fun `renaming a library leaves its stored secret alone`() = withMain {
        // The row holds a sealed password. Renaming is a column update,
        // never a whole row written back from a copy that was read
        // before the password changed; this pins that it stays so.
        db.remoteServerDao().upsert(
            saved(SHARED_ADDRESS).copy(username = "alice", passwordCipher = "sealed-old-password"),
        )
        val model = model()
        ready(model)
        model.rename(2L, "Study share A")
        model.state.first { it.saved.single().displayName == "Study share A" }

        val stored = db.remoteServerDao().get(2L)!!
        assertEquals("sealed-old-password", stored.passwordCipher)
        assertEquals("alice", stored.username)
    }

    @Test
    fun `renewing a WebDAV password probes its saved folder and preserves the existing library`() = withMain {
        val folder = "$SHARED_ADDRESS/%E7%94%B5%E5%AD%90%E4%B9%A6/"
        val before = saved(SHARED_ADDRESS).copy(
            kind = ServerKind.WEBDAV,
            username = "alice",
            catalogUrl = folder,
            displayName = "Books",
            preferredFormat = "epub",
            passwordCipher = RemoteServer.seal("old"),
            canDownload = false,
        )
        val book = Book(
            id = 10L, url = "browse:2:webdav:novel", title = "Novel", author = null, coverPath = null,
            source = null, addedAt = 0L, lastOpenedAt = null, browseServerId = before.id,
        )
        db.remoteServerDao().upsert(before)
        db.bookDao().upsert(book)
        setup.result = SetupResult.Success(capabilities(folder))
        setup.gate = CompletableDeferred()
        val model = model()
        ready(model)
        model.openReconnect(before.id)
        model.reconnect("alice", "new", "", "")
        runCurrent()
        db.remoteServerDao().setDisplayName(before.id, "Renamed meanwhile")
        setup.gate?.complete(Unit)
        model.state.first { !it.connecting }

        val after = db.remoteServerDao().browseServers().single()
        assertEquals(listOf(folder), setup.mAddresses)
        assertEquals(listOf(RemoteCredentials.Basic("alice", "new")), setup.mCredentials)
        assertEquals("Renamed meanwhile", after.displayName)
        assertEquals(
            before.copy(displayName = after.displayName, passwordCipher = after.passwordCipher, canDownload = true),
            after,
        )
        assertEquals(RemoteCredentials.Basic("alice", "new"), after.credentials)
        assertEquals(book, db.bookDao().getByUrl(book.url))
        assertFalse(model.state.value.formOpen)
    }

    @Test
    fun `an anonymous OPDS catalog can be checked again without accepting another address or login`() = withMain {
        val address = "https://books.example.com/opds?library=one"
        val before = saved(address).copy(canDownload = false)
        db.remoteServerDao().upsert(before)
        val model = model()
        ready(model)
        model.openReconnect(before.id)
        model.reconnect("bob", "password", "", "")
        assertEquals(0, setup.calls)
        assertTrue(model.state.value.reconnectIdentityMismatch)

        setup.result = SetupResult.Success(capabilities("https://books.example.com/opds?library=two"))
        model.reconnect("", "", "", "")
        model.state.first { !it.connecting }
        assertEquals(before, db.remoteServerDao().get(before.id))
        assertTrue(model.state.value.reconnectIdentityMismatch)

        setup.result = SetupResult.Success(capabilities(address))
        model.reconnect("", "", "", "")
        model.state.first { !it.connecting }
        assertEquals(listOf(RemoteCredentials.Anonymous, RemoteCredentials.Anonymous), setup.mCredentials)
        assertEquals(before.copy(canDownload = true), db.remoteServerDao().browseServers().single())
        assertFalse(model.state.value.formOpen)
    }

    @Test
    fun `a Komga key from a different account does not replace the saved key`() = withMain {
        val before = saved(SHARED_ADDRESS).copy(
            kind = ServerKind.KOMGA,
            username = "alice@example.com",
            accountId = "alice-id",
            apiKeyCipher = RemoteServer.seal("old"),
        )
        db.remoteServerDao().upsert(before)
        setup.result = SetupResult.Success(
            capabilities(SHARED_ADDRESS).copy(accountId = "bob-id", displayName = before.username.orEmpty()),
        )
        val model = model()
        ready(model)
        model.openReconnect(before.id)
        model.reconnect("", "", "new", "")
        model.state.first { !it.connecting }

        assertTrue(model.state.value.reconnectIdentityMismatch)
        assertTrue(model.state.value.formOpen)
        assertEquals(before, db.remoteServerDao().get(before.id))
    }

    @Test
    fun `a restored liseur-sync library pairs again using only its new login`() = withMain {
        val before = saved(SHARED_ADDRESS).copy(
            kind = ServerKind.LISEUR_SYNC,
            username = "alice",
            canDownload = false,
            liseurAccountId = "alice-id",
        )
        db.remoteServerDao().upsert(before)
        setup.result = SetupResult.Success(
            capabilities(SHARED_ADDRESS).copy(
                accountId = "new-device",
                liseurAccountId = "alice-id",
                liseurToken = "new-device-token",
            ),
        )
        val model = model()
        ready(model)
        model.openReconnect(before.id)
        model.reconnect("alice", "password", "", "")
        model.state.first { !it.connecting }

        val after = db.remoteServerDao().browseServers().single()
        assertEquals(1, setup.calls)
        assertEquals(listOf(RemoteCredentials.Basic("alice", "password")), setup.mCredentials)
        assertEquals(PriorConnection(SHARED_ADDRESS, deviceId = null), setup.mPrior)
        assertEquals(before.accountKey, after.accountKey)
        assertEquals(before.id, after.id)
        assertEquals("new-device", after.liseurDeviceId)
        assertEquals(RemoteCredentials.Bearer("new-device-token"), after.credentials)
        assertNull(after.passwordCipher)
        assertTrue(after.canDownload)
    }

    @Test
    fun `a pull on the saved list asks every library whether it still answers`() = withMain {
        db.remoteServerDao().upsert(saved("https://nas.local/books"))
        db.remoteServerDao().upsert(saved("https://dead.local/books").copy(id = 3L))
        setup.resultFor = { address ->
            if (address.startsWith("https://nas.local")) {
                SetupResult.Success(capabilities(address))
            } else {
                SetupResult.Failure(SetupFailure.Unreachable("No answer", httpMayWork = false))
            }
        }
        val model = model()
        ready(model)
        val events = async { model.events.first() }

        model.refreshSaved()
        model.state.first { !it.refreshingSaved }

        val state = model.state.value
        assertEquals(BrowseHealth.CONNECTED, state.health[2L])
        assertEquals(BrowseHealth.UNREACHABLE, state.health[3L])
        // Two small requests, one per library, and nothing was saved.
        assertEquals(2, setup.calls)
        assertEquals(
            BrowseEvent.SavedChecked(connected = 1, needsSignIn = 0, unreachable = 1),
            events.await(),
        )
    }

    @Test
    fun `a library with no credential to send is reported as needing a sign-in`() = withMain {
        // A restored catalog whose archive carried no password: nothing to sign
        // in with, so the pull says so instead of dialling.
        db.remoteServerDao().upsert(
            saved("https://nas.local/books").copy(kind = ServerKind.KOMGA, apiKeyCipher = null),
        )
        val model = model()
        ready(model)

        model.refreshSaved()
        model.state.first { !it.refreshingSaved }

        assertEquals(BrowseHealth.SIGN_IN_REQUIRED, model.state.value.health[2L])
        assertEquals(0, setup.calls)
    }

    @Test
    fun `a row replaced during the probe is not republished`() = withMain {
        val before = saved(SHARED_ADDRESS).copy(canDownload = false)
        db.remoteServerDao().upsert(before)
        setup.result = SetupResult.Success(capabilities(SHARED_ADDRESS))
        setup.gate = CompletableDeferred()
        val model = model()
        ready(model)
        model.openReconnect(before.id)
        model.reconnect("", "", "", "")
        runCurrent()
        val replaced = before.copy(addedAt = before.addedAt + 1)
        db.remoteServerDao().upsert(replaced)
        setup.gate?.complete(Unit)
        model.state.first { !it.connecting }

        assertEquals(replaced, db.remoteServerDao().get(before.id))
        assertTrue(model.state.value.formOpen)
    }

    private fun saved(address: String) = RemoteServer(
        id = 2L,
        kind = ServerKind.CUSTOM,
        baseUrl = address,
        username = "",
        passwordCipher = null,
        apiKeyCipher = null,
        accountId = null,
        userId = null,
        koboTokenCipher = null,
        canDownload = true,
        addedAt = 0L,
        catalogSyncedAt = null,
        positionSyncedAt = null,
        syncToken = null,
        catalogUrl = address,
    )

    private fun capabilities(address: String) = ServerCapabilities(
        baseUrl = address,
        canDownload = true,
        accountId = null,
        displayName = "free",
        hasBooks = true,
    )

    /**
     * Answers at once, unless a test sets a [gate] so it can decide what
     * happens while the connection is still in flight.
     */
    private class FakeSetup : ServerSetup {
        var gate: CompletableDeferred<Unit>? = null
        var calls = 0
        val mAddresses = mutableListOf<String>()
        val mCredentials = mutableListOf<RemoteCredentials>()
        var mPrior: PriorConnection? = null
        /** Per-address answers, for a test that checks several libraries at once. */
        var resultFor: (String) -> SetupResult = { result }
        var result: SetupResult = SetupResult.Success(
            ServerCapabilities(
                baseUrl = FreeCatalog.GUTENBERG.address,
                canDownload = true,
                accountId = null,
                displayName = "free",
                hasBooks = true,
            ),
        )

        override suspend fun connect(
            rawUrl: String,
            credentials: RemoteCredentials,
            allowHttp: Boolean,
        ): SetupResult {
            calls++
            mAddresses += rawUrl
            mCredentials += credentials
            gate?.await()
            return resultFor(rawUrl)
        }

        override suspend fun reconnect(
            rawUrl: String,
            credentials: RemoteCredentials,
            allowHttp: Boolean,
            prior: PriorConnection,
        ): SetupResult {
            mPrior = prior
            return connect(rawUrl, credentials, allowHttp)
        }
    }
}
