package com.chmouel.liseur.data.library

import com.chmouel.liseur.data.calibre.CredentialCipher
import com.chmouel.liseur.data.db.KosyncPeer
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.db.RemoteServerDao
import com.chmouel.liseur.data.kosync.KosyncAccountRepository
import com.chmouel.liseur.data.remote.AccountBackup
import com.chmouel.liseur.data.remote.RemoteAccountRepository
import com.chmouel.liseur.data.remote.UnreadableCredentialException
import com.chmouel.liseur.data.settings.AppSettingsRepository
import com.chmouel.liseur.data.settings.ServerSettings
import com.chmouel.liseur.providers.ServerConnections
import com.chmouel.liseur.providers.ServiceAccounts
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

internal class ConnectionBackupRepository(
    private val accounts: RemoteAccountRepository,
    private val kosync: KosyncAccountRepository,
    private val settings: AppSettingsRepository,
    private val services: ServerConnections,
    private val serviceAccounts: ServiceAccounts,
    private val beforeReplace: suspend () -> Unit,
    /** Adds what the build's reading trackers keep to an export. */
    private val exportTrackers: suspend (JSONObject) -> Unit = {},
    /** Reads the trackers' part of a backup up front, and returns what puts it back. */
    private val prepareTrackers: (JSONObject) -> (suspend () -> Unit) = { {} },
    /**
     * The saved catalogs, when there is a database to read them from.
     *
     * Null in the tests that only care about the account: a browse-only
     * catalog is a second connection, and one of them missing from an archive
     * is a library the reader has to add again by hand.
     */
    private val serverDao: RemoteServerDao? = null,
    private val mInTransaction: suspend (suspend () -> Unit) -> Unit = { it() },
) {
    suspend fun export(): JSONObject {
        val keys = JSONObject()
        val servers = requireNotNull(settings.settings.first().servers.readable)
        servers.mapNotNull { ServerConnections.originOf(it.url) }.distinct().forEach { origin ->
            services.key(origin)?.let { keys.put(origin, it) }
        }
        val (catalogs, catalogsSkipped) = catalogsForExport()
        val backup = JSONObject().put("version", 1)
            .put("account", accounts.current()?.let(AccountBackup::encode) ?: JSONObject.NULL)
            .put("kosync", kosync.current()?.let { peer ->
                JSONObject().put("baseUrl", peer.baseUrl).put("username", peer.username)
                    .put("key", (peer.credentials ?: throw UnreadableCredentialException()).key)
            } ?: JSONObject.NULL)
            .put("keys", keys)
            .put("gemini", serviceAccounts.backupKey() ?: JSONObject.NULL)
            .put("catalogs", catalogs)
            .put("catalogsSkipped", catalogsSkipped)
        exportTrackers(backup)
        return backup
    }

    private suspend fun catalogsForExport(): Pair<JSONArray, Int> =
        serverDao?.let { CatalogBackup.export(it) } ?: (JSONArray() to 0)

    /**
     * The catalogs, named and addressed but carrying no secret.
     *
     * Written into the archive whether or not it has a password, so the links
     * come back on a new device even when the reader chose not to protect the
     * archive; the passwords then stay behind and each catalog asks for a
     * sign-in. Null when there is nothing to list.
     */
    suspend fun listedCatalogs(): JSONArray? = serverDao?.let { CatalogBackup.listed(it) }

    suspend fun listedMainLibrary(): JSONObject? = (accounts.current() ?: settings.restoredMainLibrary.first())
        ?.takeIf { AccountBackup.listedUrl(it.baseUrl) != null }
        ?.let(AccountBackup::encodeListedCatalog)

    suspend fun restoreListedMainLibrary(profile: RemoteServer): Boolean {
        if (accounts.current() != null) return false
        settings.setRestoredMainLibrary(profile)
        return true
    }

    fun prepareRestore(payload: JSONObject, app: JSONObject): suspend () -> Unit {
        // Seal account credentials before retiring any account, so Keystore failures cannot drop it.
        val account = payload.nullableObject("account")?.let { AccountBackup.decode(it, CredentialCipher::encrypt) }
        val peer = payload.nullableObject("kosync")?.let {
            KosyncPeer(baseUrl = it.getString("baseUrl"), username = it.getString("username"),
                keyCipher = KosyncPeer.seal(it.getString("key")), addedAt = System.currentTimeMillis())
        }
        val keys = payload.getJSONObject("keys").let { json ->
            json.keys().asSequence().associateWith { json.getString(it) }
        }
        val catalogs = payload.nullableArray("catalogs")
            ?.let { array -> List(array.length()) { AccountBackup.decodeCatalog(array.getJSONObject(it), CredentialCipher::encrypt) } }
            .orEmpty()
        val trackers = prepareTrackers(payload)
        return {
            beforeReplace()
            services.restoreCredentials(app, keys) {
                settings.restoreBackupValues(app, replaceServices = true)
                serviceAccounts.restoreKey(payload.nullableText("gemini"))
                accounts.restoreBackup(account)
                settings.setRestoredMainLibrary(null)
                kosync.restoreBackup(peer)
                restoreCatalogs(catalogs)
                trackers()
            }
        }
    }

    /**
     * Puts the archived catalogs back under the ids they were saved with.
     *
     * A book's url spells its catalog's id (`browse:<id>:…`), so a catalog under
     * a new id would orphan every book taken from it. An id already holding
     * another connection is left alone: overwriting it would be worse than the
     * catalog not coming back, and the reader is told how many came back.
     */
    private suspend fun restoreCatalogs(catalogs: List<RemoteServer>) {
        val dao = serverDao ?: return
        mInTransaction { CatalogBackup.restore(dao, catalogs) }
    }

    /**
     * Adds the catalogs an archive listed without their passwords.
     *
     * Only the ones this device does not already hold: a catalog that came back
     * with its password from the encrypted payload must not be replaced by the
     * same catalog without one.
     */
    suspend fun restoreListedCatalogs(listed: JSONArray): CatalogRestoreResult {
        val dao = serverDao ?: return CatalogRestoreResult(skipped = listed.length())
        var result = CatalogRestoreResult()
        mInTransaction { result = CatalogBackup.restoreListedWithReport(dao, listed) }
        return result
    }

    companion object {
        fun validate(payload: JSONObject, app: JSONObject) {
            require(payload.opt("version") == 1)
            payload.nullableObject("account")?.let { AccountBackup.decode(it) }
            payload.nullableObject("kosync")?.let {
                AccountBackup.validateUrl(it.getString("baseUrl"))
                require((it.get("username") as? String)?.isNotBlank() == true)
                require((it.get("key") as? String)?.matches(Regex("[0-9a-f]{32}")) == true)
            }
            val servers = ServerSettings.decodeServers(app.getString(ServerSettings.SERVERS_NAME))
            val origins = servers.mapNotNull { ServerConnections.originOf(it.url) }.toSet()
            val keys = payload.getJSONObject("keys")
            keys.keys().asSequence().forEach { origin ->
                require(origin in origins && (keys.get(origin) as? String)?.isNotBlank() == true)
            }
            payload.nullableText("gemini")?.let { require(it.isNotBlank()) }
            // Every catalog is decoded here, before anything is written: an
            // archive with one bad entry is refused whole rather than leaving
            // half the libraries on a device and half of them missing.
            payload.nullableArray("catalogs")?.let { array ->
                val seen = hashSetOf<Long>()
                for (index in 0 until array.length()) {
                    require(seen.add(AccountBackup.decodeCatalog(array.getJSONObject(index)).id))
                }
            }
        }
    }
}

private fun JSONObject.nullableObject(key: String): JSONObject? =
    if (get(key) == JSONObject.NULL) null else get(key) as? JSONObject ?: error("Invalid connection object")

private fun JSONObject.nullableText(key: String): String? =
    if (get(key) == JSONObject.NULL) null else get(key) as? String ?: error("Invalid credential")

private fun JSONObject.nullableArray(key: String): JSONArray? =
    if (!has(key) || get(key) == JSONObject.NULL) null else getJSONArray(key)
