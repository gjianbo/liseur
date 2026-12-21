package com.chmouel.liseur.data.library

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.calibre.CredentialCipher
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.db.RemoteServerDao
import com.chmouel.liseur.data.remote.AccountBackup
import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.data.remote.ServerKind
import javax.crypto.KeyGenerator
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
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
 * The reader's catalogs through a settings backup.
 *
 * A shelf is the automatic connection plus every catalog added beside it, and
 * for a long time only the first was in an archive: restoring on a new device
 * brought the main library back and left the shares to be added again by hand.
 *
 * What matters here is what travels with them. A password or a key that reaches
 * the server goes into the archive only in the encrypted payload; the plain
 * list carries the address and the login name, which is worth having on a device
 * that restored without a password, and cannot sign in with them until the
 * reader says so. And an id travels, because a book's url spells its catalog's.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class CatalogBackupTest {

    private lateinit var db: LiseurDatabase
    private lateinit var dao: RemoteServerDao

    @Before
    fun open() {
        CredentialCipher.keyForTesting = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LiseurDatabase::class.java)
            .build()
        dao = db.remoteServerDao()
    }

    @After
    fun close() {
        db.close()
        CredentialCipher.keyForTesting = null
    }

    private fun share(id: Long, url: String, user: String, password: String, name: String? = null) =
        RemoteServer(
            id = id,
            kind = ServerKind.WEBDAV,
            baseUrl = url,
            catalogUrl = url,
            username = user,
            passwordCipher = RemoteServer.seal(password),
            apiKeyCipher = null,
            accountId = null,
            userId = null,
            koboTokenCipher = null,
            canDownload = true,
            addedAt = 10 + id,
            catalogSyncedAt = null,
            positionSyncedAt = null,
            syncToken = null,
            displayName = name,
            preferredFormat = "EPUB",
        )

    private fun komga(id: Long, url: String, key: String) = RemoteServer(
        id = id,
        kind = ServerKind.KOMGA,
        baseUrl = url,
        catalogUrl = url,
        username = "reader",
        passwordCipher = null,
        apiKeyCipher = RemoteServer.seal(key),
        accountId = null,
        userId = null,
        koboTokenCipher = null,
        canDownload = true,
        addedAt = 20 + id,
        catalogSyncedAt = null,
        positionSyncedAt = null,
        syncToken = null,
    )

    private fun syncShare(id: Long, url: String, token: String) = RemoteServer(
        id = id,
        kind = ServerKind.LISEUR_SYNC,
        baseUrl = url,
        catalogUrl = url,
        username = "reader",
        passwordCipher = null,
        apiKeyCipher = null,
        accountId = "device-1",
        userId = null,
        koboTokenCipher = null,
        canDownload = true,
        addedAt = 30 + id,
        catalogSyncedAt = null,
        positionSyncedAt = null,
        syncToken = null,
        liseurTokenCipher = RemoteServer.seal(token),
    )

    @Test
    fun `every catalog travels with the credential that reaches it`() = runTest {
        dao.upsert(share(2, "https://nas.local/books", "ada", "share-pw", name = "书房"))
        dao.upsert(komga(3, "https://komga.local", "key-123"))

        val (exported, skipped) = CatalogBackup.export(dao)

        assertEquals(0, skipped)
        assertEquals(2, exported.length())
        val first = exported.getJSONObject(0)
        assertEquals(2L, first.getLong("id"))
        val webdav = first.getJSONObject("account")
        assertEquals("WEBDAV", webdav.getString("kind"))
        assertEquals("https://nas.local/books", webdav.getString("baseUrl"))
        assertEquals("ada", webdav.getString("username"))
        assertEquals("share-pw", webdav.getString("password"))
        // The reader's own label and the format they last picked, which the
        // archive used to drop.
        assertEquals("书房", webdav.getString("displayName"))
        assertEquals("EPUB", webdav.getString("preferredFormat"))

        val komgaAccount = exported.getJSONObject(1).getJSONObject("account")
        assertEquals("key-123", komgaAccount.getString("apiKey"))
    }

    @Test
    fun `a catalog this keystore cannot open is counted, not fatal`() = runTest {
        dao.upsert(share(2, "https://nas.local/books", "ada", "share-pw"))
        dao.upsert(
            share(3, "https://broken.local/books", "bob", "x").copy(passwordCipher = "not-a-cipher"),
        )

        val (exported, skipped) = CatalogBackup.export(dao)

        assertEquals("one unreadable share must not stop the export", 1, skipped)
        assertEquals(1, exported.length())
        assertEquals(2L, exported.getJSONObject(0).getLong("id"))
    }

    @Test
    fun `a plain Komga restore can be backed up again with a password`() = runTest {
        dao.upsert(komga(2, "https://komga.local", "key-123"))
        val listed = checkNotNull(CatalogBackup.listed(dao))
        dao.delete(2)
        assertEquals(1, CatalogBackup.restoreListed(dao, listed))

        val (backedUp, skipped) = CatalogBackup.export(dao)

        assertEquals(1, skipped)
        assertEquals(0, backedUp.length())
        assertEquals("https://komga.local/", CatalogBackup.listed(dao)?.getJSONObject(0)?.getString("baseUrl"))
    }

    @Test
    fun `an encrypted catalog does not claim a different login at the same address`() = runTest {
        val current = share(2, "https://nas.local/books", "ada", "pw").copy(passwordCipher = null)
        val archived = share(2, "https://nas.local/books", "bob", "other-pw")
        dao.upsert(current)

        assertEquals(0, CatalogBackup.restore(dao, listOf(archived)))
        assertEquals(current, dao.get(2))
    }

    @Test
    fun `a protected backup upgrades a plain URL without losing its catalog id`() = runTest {
        val root = "https://nas.local/books?shelf=technical&token=sample-secret"
        val archived = share(2, root, "", "").copy(passwordCipher = null)
        dao.upsert(archived)
        val plain = checkNotNull(CatalogBackup.listed(dao))
        dao.delete(2)

        assertEquals(1, CatalogBackup.restoreListed(dao, plain))
        assertEquals("https://nas.local/books?shelf=technical", dao.get(2)?.baseUrl)
        assertEquals(1, CatalogBackup.restore(dao, listOf(archived)))
        assertEquals(root, dao.get(2)?.catalogUrl)
    }

    @Test
    fun `a liseur-sync catalog travels with its device token and device id`() = runTest {
        dao.upsert(syncShare(2, "https://sync.local", "secret-token"))

        val (exported, _) = CatalogBackup.export(dao)
        val account = exported.getJSONObject(0).getJSONObject("account")

        assertEquals("LISEUR_SYNC", account.getString("kind"))
        assertEquals("https://sync.local", account.getString("baseUrl"))
        // A device token is a secret like a password: it signs in, it is never
        // shown again, and leaving it behind is what made a restored catalog
        // ask for a password the reader may no longer have.
        assertEquals("secret-token", account.getString("liseurToken"))
        // The id it was minted for goes with it, because the server files this
        // phone's ops under that id.
        assertEquals("device-1", account.getString("accountId"))

        val restored = AccountBackup.decodeCatalog(exported.getJSONObject(0), CredentialCipher::encrypt)
        assertEquals("secret-token", CredentialCipher.decrypt(restored.liseurTokenCipher!!))
        assertEquals("device-1", restored.accountId)
        assertEquals("https://sync.local", restored.baseUrl)
    }

    @Test
    fun `a tokenless archive leaves this device's liseur-sync pairing alone`() = runTest {
        val paired = syncShare(2, "https://sync.local", "live-token").copy(liseurAccountId = "user-1")
        dao.upsert(paired)
        // What an archive written before the token travelled looks like.
        val archived = paired.copy(liseurTokenCipher = null, accountId = null, liseurAccountId = null)

        assertEquals(1, CatalogBackup.restore(dao, listOf(archived)))

        val restored = checkNotNull(dao.get(2))
        assertEquals("live-token", CredentialCipher.decrypt(restored.liseurTokenCipher!!))
        assertEquals("device-1", restored.accountId)
        assertEquals("user-1", restored.liseurAccountId)
    }

    @Test
    fun `a restored catalog answers to the id its books were taken under`() = runTest {
        dao.upsert(share(2, "https://nas.local/books", "ada", "share-pw"))
        dao.upsert(share(7, "https://other.local/books", "bob", "other-pw"))
        val (exported, _) = CatalogBackup.export(dao)
        val catalogs = (0 until exported.length()).map {
            AccountBackup.decodeCatalog(exported.getJSONObject(it), CredentialCipher::encrypt)
        }

        // A new device, with nothing on the shelf.
        dao.delete(2)
        dao.delete(7)

        assertEquals(2, CatalogBackup.restore(dao, catalogs))

        val restored = dao.browseServers()
        assertEquals(listOf(2L, 7L), restored.map { it.id })
        assertEquals("share-pw", (dao.get(2)!!.credentials as RemoteCredentials.Basic).password)
        assertEquals("other-pw", (dao.get(7)!!.credentials as RemoteCredentials.Basic).password)
    }

    @Test
    fun `an id already holding another connection is left alone`() = runTest {
        dao.upsert(share(2, "https://nas.local/books", "ada", "share-pw"))
        val (exported, _) = CatalogBackup.export(dao)
        val catalogs = listOf(AccountBackup.decodeCatalog(exported.getJSONObject(0), CredentialCipher::encrypt))

        // The device that restores already spent id 2 on a different share.
        dao.delete(2)
        dao.upsert(share(2, "https://mine.local/books", "me", "my-pw"))

        assertEquals(0, CatalogBackup.restore(dao, catalogs))
        assertEquals("https://mine.local/books", dao.get(2)!!.baseUrl)
        assertEquals("my-pw", (dao.get(2)!!.credentials as RemoteCredentials.Basic).password)
    }

    @Test
    fun `the plain list carries the addresses and none of the passwords`() = runTest {
        dao.upsert(share(2, "https://nas.local/books", "ada", "share-pw", name = "书房"))
        dao.upsert(komga(3, "https://komga.local", "key-123"))

        val listed = CatalogBackup.listed(dao)!!
        val encoded = listed.toString()

        assertEquals(2, listed.length())
        assertTrue("no password may be in the clear: $encoded", !encoded.contains("share-pw"))
        assertTrue("no key may be in the clear: $encoded", !encoded.contains("key-123"))
        assertEquals("ada", listed.getJSONObject(0).getString("username"))
        assertEquals("书房", listed.getJSONObject(0).getString("displayName"))
        assertEquals("https://nas.local/books", listed.getJSONObject(0).getString("baseUrl"))
    }

    @Test
    fun `a listed catalog comes back as a shelf row that needs a sign-in`() = runTest {
        dao.upsert(share(2, "https://nas.local/books", "ada", "share-pw", name = "书房"))
        val listed = CatalogBackup.listed(dao)!!

        dao.delete(2)
        assertEquals(1, CatalogBackup.restoreListed(dao, listed))

        val row = dao.get(2)!!
        assertEquals("https://nas.local/books", row.baseUrl)
        assertEquals("ada", row.username)
        assertEquals("书房", row.displayName)
        assertEquals(
            "the list brings no password back, so the share can only be anonymous",
            RemoteCredentials.Anonymous,
            row.credentials,
        )
    }

    @Test
    fun `a listed entry naming the automatic connection is ignored`() = runTest {
        dao.upsert(share(2, "https://nas.local/books", "ada", "share-pw"))
        // Hand-mangled archive: id 1 is the library's own connection, never a
        // catalog, and must not be replaced by this path.
        val listed = org.json.JSONArray().put(
            JSONObject()
                .put("id", RemoteServer.SINGLE_ID)
                .put("kind", "WEBDAV")
                .put("baseUrl", "https://elsewhere.local")
                .put("displayName", "not a catalog"),
        )

        assertEquals(0, CatalogBackup.restoreListed(dao, listed))
        assertNull(dao.get(RemoteServer.SINGLE_ID))
    }

    @Test
    fun `a catalog whose password was never written is exported as one needing a sign-in`() = runTest {
        dao.upsert(share(2, "https://open.local/books", "", "").copy(passwordCipher = null))

        val (exported, skipped) = CatalogBackup.export(dao)

        assertEquals(0, skipped)
        val account = exported.getJSONObject(0).getJSONObject("account")
        assertTrue(account.isNull("password"))
        val restored = AccountBackup.decodeCatalog(exported.getJSONObject(0), CredentialCipher::encrypt)
        assertNotNull(restored.baseUrl)
        assertEquals(RemoteCredentials.Anonymous, restored.credentials)
    }

    /**
     * A payload written before this build knew about catalogs and labels.
     *
     * This is the shape every archive made by an earlier version has, so a
     * strict read of the keys added since would turn every one of them into
     * `INVALID_ARCHIVE` — the one file a reader reaches for when something has
     * already gone wrong would stop opening.
     */
    @Test
    fun `a payload from before the label and the format still reads`() {
        val old = JSONObject(
            """
            {"kind":"WEBDAV","baseUrl":"https://nas.local/books","catalogUrl":"https://nas.local/books",
             "username":"ada","accountId":null,"userId":null,"canDownload":true,"canManageLibrary":false,
             "canUpload":false,"canDelete":false,"canReadInsights":false,"canAdmin":false,
             "password":"share-pw","apiKey":null,"koboToken":null,"liseurToken":null,
             "orbitAccess":null,"orbitRefresh":null}
            """.trimIndent(),
        )

        val decoded = AccountBackup.decode(old, CredentialCipher::encrypt)

        assertEquals(ServerKind.WEBDAV, decoded.kind)
        assertEquals("https://nas.local/books", decoded.baseUrl)
        assertNull("no label in that archive", decoded.displayName)
        assertNull("no format in that archive", decoded.preferredFormat)
        assertEquals("share-pw", (decoded.credentials as RemoteCredentials.Basic).password)
    }

    @Test
    fun `an archive that predates a capability key still reads`() {
        val oldest = JSONObject(
            """
            {"kind":"CALIBRE","baseUrl":"https://calibre.example","catalogUrl":null,
             "username":"reader","accountId":"device","userId":3,
             "canDownload":true,"password":"calibre-pw","apiKey":null,"koboToken":null,
             "liseurToken":null}
            """.trimIndent(),
        )

        val decoded = AccountBackup.decode(oldest, CredentialCipher::encrypt)

        assertEquals(ServerKind.CALIBRE, decoded.kind)
        assertTrue("a missing capability reads as absent", !decoded.canUpload && !decoded.canAdmin)
        assertEquals(0L, decoded.orbitAccessExpires)
        assertNull(decoded.orbitSessionId)
        assertEquals("calibre-pw", (decoded.credentials as RemoteCredentials.Basic).password)
    }

    @Test
    fun `an anonymous row of the same share is upgraded by a payload that has its password`() = runTest {
        // First restore: a plain archive brings the share back with no password.
        dao.upsert(share(2, "https://nas.local/books", "ada", "x").copy(passwordCipher = null))
        val anonymous = dao.get(2)!!
        assertEquals(RemoteCredentials.Anonymous, anonymous.credentials)

        // Second restore: the protected archive of the same share.
        dao.upsert(share(2, "https://nas.local/books", "ada", "share-pw"))
        val (exported, _) = CatalogBackup.export(dao)
        val protected = listOf(AccountBackup.decodeCatalog(exported.getJSONObject(0), CredentialCipher::encrypt))
        dao.delete(2)
        dao.upsert(anonymous)

        assertEquals(1, CatalogBackup.restore(dao, protected))

        assertEquals(
            "the password the archive carries must not be dropped",
            "share-pw",
            (dao.get(2)!!.credentials as RemoteCredentials.Basic).password,
        )
    }

    @Test
    fun `a different share under the same id is still left alone`() = runTest {
        dao.upsert(share(2, "https://nas.local/books", "ada", "share-pw"))
        val (exported, _) = CatalogBackup.export(dao)
        val catalogs = listOf(AccountBackup.decodeCatalog(exported.getJSONObject(0), CredentialCipher::encrypt))

        dao.delete(2)
        // Same id, another address: upgrading this one would point the shelf's
        // books at a server they never came from.
        dao.upsert(share(2, "https://elsewhere.local/books", "bob", "bob-pw"))

        assertEquals(0, CatalogBackup.restore(dao, catalogs))
        assertEquals("https://elsewhere.local/books", dao.get(2)!!.baseUrl)
        assertEquals("bob-pw", (dao.get(2)!!.credentials as RemoteCredentials.Basic).password)
    }

    @Test
    fun `the plain list counts invalid duplicate and conflicting entries as skipped`() = runTest {
        dao.upsert(share(2, "https://nas.local/books", "ada", "share-pw"))
        val listed = checkNotNull(CatalogBackup.listed(dao))
        dao.delete(2)
        dao.upsert(share(2, "https://other.local/books", "bob", "bob-pw"))
        listed.put(listed.getJSONObject(0))
        listed.put(JSONObject().put("id", 5).put("kind", "NOT_A_KIND").put("baseUrl", "https://x.local/"))

        val result = CatalogBackup.restoreListedWithReport(dao, listed)

        assertEquals(0, result.restored)
        assertEquals(3, result.skipped)
    }
}
