package com.chmouel.liseur.data.library

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.calibre.CredentialCipher
import com.chmouel.liseur.data.db.KosyncPeer
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.remote.AccountBackup
import com.chmouel.liseur.data.db.SyncPeerState
import com.chmouel.liseur.data.kosync.KosyncAccountRepository
import com.chmouel.liseur.data.remote.RemoteAccountRepository
import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.data.remote.ServerKind
import com.chmouel.liseur.data.security.SecretCipher
import com.chmouel.liseur.data.settings.AppSettingsRepository
import com.chmouel.liseur.providers.ServerConnections
import com.chmouel.liseur.providers.ServiceAccounts
import com.chmouel.liseur.tts.ServerKeys
import java.io.File
import javax.crypto.KeyGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class ConnectionBackupRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `offline replacement reencrypts accounts and derived keys and replaces service keys without peer state`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        CredentialCipher.keyForTesting = newKey()
        try {
            val app = AppSettingsRepository(PreferenceDataStoreFactory.create(scope = backgroundScope) {
                File(folder.root, "app.preferences_pb")
            })
            val cipher = SecretCipher("test-services").apply { keyForTesting = newKey() }
            val keys = ServerKeys(folder.root, cipher)
            val services = ServerConnections(app, keys, scope = backgroundScope)
            val kosync = KosyncAccountRepository(db.kosyncPeerDao(), db.syncPeerStateDao())
            val account = RemoteAccountRepository(
                dao = db.remoteServerDao(), bookDao = db.bookDao(), progressDao = db.readingProgressDao(),
                bookRemoval = BookRemoval(db.bookDao(), db.readingSessionDao(), db.syncPeerStateDao(),
                    db.workIdentityDao(), db.readingProgressDao(), db.annotationDao(), db.annotationSyncDao()),
                seriesExtraDao = db.seriesExtraDao(), peerStateDao = db.syncPeerStateDao(), setups = emptyMap(),
                inTransaction = { work -> db.withTransaction { work() } },
            )
            var stopped = 0
            val trackerEvents = mutableListOf<String>()
            val repository = ConnectionBackupRepository(account, kosync, app, services,
                ServiceAccounts(context, services), beforeReplace = { stopped++; trackerEvents += "replace" },
                exportTrackers = { it.put("tracker", "kept") },
                prepareTrackers = { payload ->
                    trackerEvents += "read:" + payload.getString("tracker")
                    val restore: suspend () -> Unit = { trackerEvents += "restored" }
                    restore
                })
            val source = RemoteServer(kind = ServerKind.LISEUR_SYNC, baseUrl = "https://library.example",
                username = "reader", passwordCipher = null, apiKeyCipher = null, accountId = "device",
                userId = null, koboTokenCipher = null, canDownload = true, addedAt = 10,
                catalogSyncedAt = 20, positionSyncedAt = 30, syncToken = "not-portable",
                liseurTokenCipher = RemoteServer.seal("device-token"), liseurAccountId = "user",
                syncCursorSeq = 80, annotationCursorSeq = 70)
            db.remoteServerDao().upsert(source)
            val listedMain = checkNotNull(repository.listedMainLibrary())
            assertFalse(listedMain.toString().contains("device-token"))
            assertTrue(listedMain.isNull("accountId"))
            assertEquals("user", listedMain.getString("liseurAccountId"))
            val profile = checkNotNull(AccountBackup.decodeListedMain(listedMain))
            assertFalse(repository.restoreListedMainLibrary(profile))
            assertEquals(source, account.current())
            val pairing = KosyncPeer(baseUrl = "https://sync.example", username = "reader",
                keyCipher = KosyncPeer.seal("a".repeat(32)), addedAt = 10, positionSyncedAt = 90)
            db.kosyncPeerDao().upsert(pairing)
            app.addServer("Voice", "https://voice.example/v1")
            keys.set("https://voice.example:443", "service-key")
            val values = app.backupValues()
            val payload = repository.export()
            val backedUpAccount = payload.getJSONObject("account")
            // The device token and the id it was minted for travel together in
            // the encrypted payload: a restore is a working account, not a card
            // asking for a password the reader may not have.
            assertEquals("device", backedUpAccount.getString("accountId"))
            assertEquals("device-token", backedUpAccount.getString("liseurToken"))
            ConnectionBackupRepository.validate(payload, values)
            assertFalse(payload.toString().contains("not-portable"))
            CredentialCipher.keyForTesting = newKey()
            cipher.keyForTesting = newKey()
            // Replacing even the same account drops its destination agreements.
            db.syncPeerStateDao().upsert(SyncPeerState("book", source.accountKey, ackedRevision = 99))
            db.syncPeerStateDao().upsert(SyncPeerState("book", pairing.accountKey, ackedRevision = 99))
            app.addServer("Old", "https://old.example/v1")
            keys.set("https://old.example:443", "old-service-key")
            keys.set("https://voice.example:443", "replaced-key")
            val owners = mutableListOf<String>()
            services.addListener { owners += it }
            val restore = repository.prepareRestore(payload, values)
            // The tracker reads its part before anything is replaced, and puts it back with the rest.
            assertEquals(listOf("read:kept"), trackerEvents)
            restore()
            assertEquals(listOf("read:kept", "replace", "restored"), trackerEvents)
            val restored = account.current()!!
            assertEquals("device", restored.accountId)
            assertEquals("device-token", (restored.credentials as RemoteCredentials.Bearer).token)
            assertEquals("device-token", CredentialCipher.decrypt(restored.liseurTokenCipher!!))
            assertEquals("user", restored.liseurAccountId)
            assertEquals(0L, restored.syncCursorSeq)
            assertEquals(0L, restored.annotationCursorSeq)
            assertNull(restored.syncToken)
            assertNull(restored.catalogSyncedAt)
            assertEquals("a".repeat(32), kosync.current()!!.credentials!!.key)
            assertNotEquals(pairing.keyCipher, kosync.current()!!.keyCipher)
            assertNull(kosync.current()!!.positionSyncedAt)
            assertTrue(db.syncPeerStateDao().forPeer(source.accountKey).isEmpty())
            assertTrue(db.syncPeerStateDao().forPeer(pairing.accountKey).isEmpty())
            assertEquals("service-key", keys.get("https://voice.example:443"))
            assertNull(keys.get("https://old.example:443"))
            assertTrue(owners.containsAll(listOf("https://voice.example:443", "https://old.example:443", "gemini")))
            assertEquals(1, stopped)
            assertFalse(restored.needsLiseurSyncPairing)
            assertFalse(account.forgetUnreadableAccount())
            assertEquals(restored, account.current())
            // An empty saved connection set replaces destination accounts and keys too.
            payload.put("account", org.json.JSONObject.NULL).put("kosync", org.json.JSONObject.NULL)
                .put("keys", org.json.JSONObject())
            repository.prepareRestore(payload, values)()
            assertNull(account.current())
            assertNull(kosync.current())
            assertNull(keys.get("https://voice.example:443"))
            assertTrue(repository.restoreListedMainLibrary(profile))
            assertNull(account.current())
            assertEquals("https://library.example/", repository.listedMainLibrary()?.getString("baseUrl"))
        } finally {
            db.close()
            CredentialCipher.keyForTesting = null
        }
    }

    /**
     * The catalogs beside the automatic connection.
     *
     * They live in the same table as the account but nothing used to carry them,
     * so a restore brought back the main library and left the added shares to be
     * typed in again. Their ids travel because a book's url spells its catalog's
     * (`browse:<id>:…`), and their passwords only inside the encrypted payload.
     */
    @Test
    fun `the catalogs travel with their passwords and come back under their ids`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
        fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        CredentialCipher.keyForTesting = newKey()
        try {
            val app = AppSettingsRepository(PreferenceDataStoreFactory.create(scope = backgroundScope) {
                File(folder.root, "catalogs-app.preferences_pb")
            })
            val services = ServerConnections(
                app, ServerKeys(folder.root, SecretCipher("catalogs-services").apply { keyForTesting = newKey() }),
                scope = backgroundScope,
            )
            val kosync = KosyncAccountRepository(db.kosyncPeerDao(), db.syncPeerStateDao())
            val account = RemoteAccountRepository(
                dao = db.remoteServerDao(), bookDao = db.bookDao(), progressDao = db.readingProgressDao(),
                bookRemoval = BookRemoval(db.bookDao(), db.readingSessionDao(), db.syncPeerStateDao(),
                    db.workIdentityDao(), db.readingProgressDao(), db.annotationDao(), db.annotationSyncDao()),
                seriesExtraDao = db.seriesExtraDao(), peerStateDao = db.syncPeerStateDao(), setups = emptyMap(),
                inTransaction = { work -> db.withTransaction { work() } },
            )
            val dao = db.remoteServerDao()
            val repository = ConnectionBackupRepository(
                account, kosync, app, services, ServiceAccounts(context, services),
                beforeReplace = {}, serverDao = dao,
            )
            dao.upsert(
                RemoteServer(
                    kind = ServerKind.WEBDAV, baseUrl = "https://nas.local/books", catalogUrl = "https://nas.local/books",
                    username = "ada", passwordCipher = RemoteServer.seal("share-pw"), apiKeyCipher = null,
                    accountId = null, userId = null, koboTokenCipher = null, canDownload = true,
                    addedAt = 10, catalogSyncedAt = null, positionSyncedAt = null, syncToken = null,
                ),
            )
            dao.upsert(
                RemoteServer(
                    id = 2, kind = ServerKind.WEBDAV, baseUrl = "https://nas.local/notes",
                    catalogUrl = "https://nas.local/notes", username = "ada",
                    passwordCipher = RemoteServer.seal("notes-pw"), apiKeyCipher = null, accountId = null,
                    userId = null, koboTokenCipher = null, canDownload = true, addedAt = 11,
                    catalogSyncedAt = null, positionSyncedAt = null, syncToken = null, displayName = "笔记",
                ),
            )
            dao.upsert(
                RemoteServer(
                    id = 3, kind = ServerKind.KOMGA, baseUrl = "https://komga.local", catalogUrl = "https://komga.local",
                    username = "reader", passwordCipher = null, apiKeyCipher = RemoteServer.seal("key-123"),
                    accountId = null, userId = null, koboTokenCipher = null, canDownload = true,
                    addedAt = 12, catalogSyncedAt = null, positionSyncedAt = null, syncToken = null,
                ),
            )
            // validate() reads the app's AI server list, which a device that
            // never added one does not have.
            app.addServer("Voice", "https://voice.example/v1")
            val values = app.backupValues()

            val payload = repository.export()
            val catalogs = payload.getJSONArray("catalogs")
            assertEquals(2, catalogs.length())
            assertEquals(0, payload.getInt("catalogsSkipped"))
            ConnectionBackupRepository.validate(payload, values)
            assertTrue(payload.toString().contains("notes-pw"))

            // The plain list is what an archive without a password carries.
            val listed = repository.listedCatalogs()!!
            assertEquals(2, listed.length())
            assertFalse(listed.toString().contains("notes-pw"))
            assertFalse(listed.toString().contains("key-123"))

            // A device with none of them: rows, address, credentials.
            dao.delete(2)
            dao.delete(3)

            repository.prepareRestore(payload, values)()
            assertEquals(listOf(2L, 3L), dao.browseServers().map { it.id })
            assertEquals(
                "notes-pw",
                (dao.get(2)!!.credentials as RemoteCredentials.Basic).password,
            )
            assertEquals("key-123", (dao.get(3)!!.credentials as RemoteCredentials.ApiKey).key)
            assertEquals("笔记", dao.get(2)!!.displayName)

            // An id already spent on another share is left alone rather than replaced.
            dao.delete(3)
            dao.upsert(
                RemoteServer(
                    id = 3, kind = ServerKind.WEBDAV, baseUrl = "https://mine.local/books",
                    catalogUrl = "https://mine.local/books", username = "me",
                    passwordCipher = RemoteServer.seal("my-pw"), apiKeyCipher = null, accountId = null,
                    userId = null, koboTokenCipher = null, canDownload = true, addedAt = 13,
                    catalogSyncedAt = null, positionSyncedAt = null, syncToken = null,
                ),
            )
            dao.delete(2)

            // A share whose password this Keystore cannot open: left out of the
            // payload and counted, and still recoverable from the plain list as
            // a share to sign into.
            dao.upsert(
                RemoteServer(
                    id = 4, kind = ServerKind.WEBDAV, baseUrl = "https://broken.local/books",
                    catalogUrl = "https://broken.local/books", username = "bob",
                    passwordCipher = "not-a-cipher", apiKeyCipher = null, accountId = null,
                    userId = null, koboTokenCipher = null, canDownload = true, addedAt = 14,
                    catalogSyncedAt = null, positionSyncedAt = null, syncToken = null,
                ),
            )
            val withBroken = repository.export()
            assertEquals(1, withBroken.getInt("catalogsSkipped"))
            val brokenCatalogs = withBroken.getJSONArray("catalogs")
            assertEquals(
                "the unreadable share must not be in the payload",
                listOf(3L),
                (0 until brokenCatalogs.length()).map { brokenCatalogs.getJSONObject(it).getLong("id") },
            )
            val listedWithBroken = repository.listedCatalogs()!!
            dao.delete(4)
            assertTrue(repository.restoreListedCatalogs(listedWithBroken).restored >= 1)
            assertEquals(RemoteCredentials.Anonymous, dao.get(4)!!.credentials)
            dao.delete(4)

            repository.prepareRestore(payload, values)()
            assertEquals("https://mine.local/books", dao.get(3)!!.baseUrl)
            assertEquals("my-pw", (dao.get(3)!!.credentials as RemoteCredentials.Basic).password)
            assertEquals(listOf(2L, 3L), dao.browseServers().map { it.id })
        } finally {
            db.close()
            CredentialCipher.keyForTesting = null
        }
    }
}
