package com.chmouel.liseur.data.library

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.chmouel.liseur.data.calibre.CredentialCipher
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.data.remote.ServerKind
import com.chmouel.liseur.data.settings.AppSettingsRepository
import com.chmouel.liseur.data.settings.ReaderPreferencesRepository
import com.chmouel.liseur.data.settings.UserFontRepository
import java.io.File
import java.util.zip.ZipFile
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The catalogs a settings archive carries without a password.
 *
 * The encrypted payload needs a password to exist, so a reader who leaves the
 * box unticked used to restore a device with no libraries on it at all — the
 * addresses lived only in their head. `settings.json` now carries the same
 * catalogs with the address, the kind, the login name and their own label, and
 * nothing that signs in: enough to see the shelf and to sign into it, never
 * enough to reach a server on its own.
 */
@Config(sdk = [35], application = android.app.Application::class)
@RunWith(RobolectricTestRunner::class)
class SettingsBackupCatalogListTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var library: LiseurDatabase

    private var stores = 0
    private fun store(name: String) =
        PreferenceDataStoreFactory.create { folder.newFile("${stores++}-$name") }

    @Before
    fun open() {
        CredentialCipher.keyForTesting = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        context = ApplicationProvider.getApplicationContext()
        library = Room.inMemoryDatabaseBuilder(context, LiseurDatabase::class.java).build()
    }

    @After
    fun close() {
        library.close()
        CredentialCipher.keyForTesting = null
    }

    private fun repository(scope: CoroutineScope): SettingsBackupRepository {
        val dao = library.remoteServerDao()
        return SettingsBackupRepository(
            context,
            AppSettingsRepository(store("app.preferences_pb")),
            ReaderPreferencesRepository(store("reader.preferences_pb")),
            UserFontRepository(context, scope, loadCheck = { true }),
            AnnotationBackupRepository(context, library.annotationDao(), library.bookDao()),
            ReadingPositionBackupRepository(
                library.readingProgressDao(),
                library.bookDao(),
                {},
                inTransaction = { work -> library.withTransaction { work() } },
            ),
            CompanionBackupRepository({ error("no companion here") }, library.bookDao(), storeExists = { false }),
            exportListedCatalogs = { CatalogBackup.listed(dao) },
            restoreListedCatalogs = { listed -> CatalogBackup.restoreListed(dao, listed) },
        )
    }

    private suspend fun seedShare() = library.remoteServerDao().upsert(
        RemoteServer(
            id = 2,
            kind = ServerKind.WEBDAV,
            baseUrl = "https://nas.local/books",
            catalogUrl = "https://nas.local/books",
            username = "ada",
            passwordCipher = RemoteServer.seal("share-pw"),
            apiKeyCipher = null,
            accountId = null,
            userId = null,
            koboTokenCipher = null,
            canDownload = true,
            addedAt = 10,
            catalogSyncedAt = null,
            positionSyncedAt = null,
            syncToken = null,
            displayName = "书房",
        ),
    )

    @Test
    fun `an archive without a password still carries the catalog list`() = runTest {
        seedShare()
        val zip = Uri.fromFile(File(folder.root, "plain.zip"))
        val backup = repository(this)

        assertTrue(backup.exportTo(zip) is SettingsBackupExportResult.Exported)

        ZipFile(zip.path).use { archive ->
            assertNull("no password, no encrypted connections", archive.getEntry("connections.enc.json"))
            val settings = JSONObject(
                archive.getInputStream(archive.getEntry("settings.json")).reader().readText(),
            )
            val catalogs = settings.getJSONArray("catalogs")
            assertEquals(1, catalogs.length())
            val entry = catalogs.getJSONObject(0)
            assertEquals(2L, entry.getLong("id"))
            assertEquals("https://nas.local/books", entry.getString("baseUrl"))
            assertEquals("ada", entry.getString("username"))
            assertEquals("书房", entry.getString("displayName"))
            assertFalse("no password may be in the clear: $entry", entry.toString().contains("share-pw"))
        }

        // A device that has none of it.
        library.remoteServerDao().delete(2)

        val inspection = backup.inspect(zip) as SettingsBackupInspection.Ready
        val restored = backup.restore(inspection.archiveId)

        assertTrue("restore failed: $restored", restored is SettingsBackupRestoreResult.Restored)
        assertEquals(1, (restored as SettingsBackupRestoreResult.Restored).catalogsRestored)
        val row = library.remoteServerDao().get(2)
        assertNotNull("the catalog did not come back", row)
        assertEquals("https://nas.local/books", row!!.baseUrl)
        assertEquals("书房", row.displayName)
        assertEquals(
            "the list has no password, so the share comes back anonymous until signed into",
            RemoteCredentials.Anonymous,
            row.credentials,
        )
    }

    @Test
    fun `a catalog already on the shelf is not restored twice`() = runTest {
        seedShare()
        val zip = Uri.fromFile(File(folder.root, "plain.zip"))
        val backup = repository(this)
        assertTrue(backup.exportTo(zip) is SettingsBackupExportResult.Exported)

        val inspection = backup.inspect(zip) as SettingsBackupInspection.Ready
        val restored = backup.restore(inspection.archiveId)

        assertTrue(restored is SettingsBackupRestoreResult.Restored)
        // The row is still here with the password it had: the plain list must
        // not replace a connection that works with one that cannot sign in.
        assertEquals(0, (restored as SettingsBackupRestoreResult.Restored).catalogsRestored)
        assertEquals(1, library.remoteServerDao().browseServers().size)
        assertEquals(
            "share-pw",
            (library.remoteServerDao().get(2)!!.credentials as RemoteCredentials.Basic).password,
        )
    }

    /**
     * An export cannot silently drop a catalog's password.
     *
     * The count of catalogs whose credential this device could not read only
     * exists inside the encrypted payload, so it is lifted into the export
     * result: a reader who is never told would restore a shelf of catalogs that
     * look normal and cannot open.
     */
    @Test
    fun `an export reports the catalogs it could not carry`() = runTest {
        val zip = Uri.fromFile(File(folder.root, "skipping.zip"))
        val backup = SettingsBackupRepository(
            context,
            AppSettingsRepository(store("app.preferences_pb")),
            ReaderPreferencesRepository(store("reader.preferences_pb")),
            UserFontRepository(context, this, loadCheck = { true }),
            AnnotationBackupRepository(context, library.annotationDao(), library.bookDao()),
            ReadingPositionBackupRepository(
                library.readingProgressDao(),
                library.bookDao(),
                {},
                inTransaction = { work -> library.withTransaction { work() } },
            ),
            CompanionBackupRepository({ error("no companion here") }, library.bookDao(), storeExists = { false }),
            exportConnections = {
                JSONObject()
                    .put("version", 1)
                    .put("account", JSONObject.NULL)
                    .put("kosync", JSONObject.NULL)
                    .put("keys", JSONObject())
                    .put("gemini", JSONObject.NULL)
                    .put("catalogs", org.json.JSONArray())
                    .put("catalogsSkipped", 2)
            },
            prepareConnectionRestore = { _, _ -> suspend { } },
            exportListedCatalogs = { CatalogBackup.listed(library.remoteServerDao()) },
            restoreListedCatalogs = { listed -> CatalogBackup.restoreListed(library.remoteServerDao(), listed) },
        )
        seedShare()

        val exported = backup.exportTo(zip, password = "backup password".toCharArray())

        assertTrue("export failed: $exported", exported is SettingsBackupExportResult.Exported)
        assertEquals(2, (exported as SettingsBackupExportResult.Exported).catalogsSkipped)
    }
}
