package com.chmouel.liseur.data.library

import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.db.RemoteServerDao
import com.chmouel.liseur.data.remote.AccountBackup
import com.chmouel.liseur.data.remote.UnreadableCredentialException
import org.json.JSONArray

/**
 * The browse-only catalogs in a settings backup.
 *
 * A reader's shelf is the library's automatic connection *and* every catalog
 * they added beside it. Only the first was ever in an archive, so restoring on
 * a new device brought back the main connection and left the other shares to be
 * added again by hand, from addresses the reader had to remember.
 *
 * Two shapes travel, because the archive has an optional password and the
 * addresses are worth having either way:
 *
 * - with a password, each catalog goes into the encrypted connections payload
 *   with the password or key that reaches it;
 * - always, the same catalogs go into `settings.json` with the address, the
 *   kind, the login name and the reader's own label, and nothing that signs in.
 *
 * An id is part of a catalog's identity here: a book taken from one carries
 * `browse:<id>:…` in its url, so a catalog restored under a new id would leave
 * every book it lent the shelf pointing at nothing.
 */
internal object CatalogBackup {

    /** Every saved catalog, with the passwords it holds, and how many could not be read. */
    suspend fun export(dao: RemoteServerDao): Pair<JSONArray, Int> {
        val array = JSONArray()
        var skipped = 0
        for (server in dao.browseServers()) {
            val encoded = try {
                AccountBackup.encodeCatalog(server)
            } catch (e: UnreadableCredentialException) {
                // A credential this Keystore cannot open is counted and left
                // out: failing the whole export over one share would cost the
                // reader every other setting too.
                skipped++
                continue
            } catch (e: IllegalArgumentException) {
                skipped++
                continue
            }
            array.put(encoded)
        }
        return array to skipped
    }

    /** The catalogs as listable rows: no password, no key, no token. */
    suspend fun listed(dao: RemoteServerDao): JSONArray? {
        val rows = dao.browseServers()
        if (rows.isEmpty()) return null
        return JSONArray().apply { rows.forEach { put(AccountBackup.encodeListedCatalog(it)) } }
    }

    /**
     * Puts catalogs back under the ids they were saved with.
     *
     * An id that already holds a connection is normally left alone: overwriting
     * it would hand this device's books to a server they never came from, and
     * the reader can still add the missing catalog by hand.
     *
     * The exception is a row this archive itself once restored without its
     * password — an anonymous row at the same id, of the same kind, at the same
     * address. Upgrading that one is the whole point of exporting with a
     * password: without it, restoring a plain archive first and a protected one
     * after would leave the password behind for good, because both the payload
     * and the list skip an id that is already there.
     */
    suspend fun restore(dao: RemoteServerDao, catalogs: List<RemoteServer>): Int {
        var restored = 0
        for (catalog in catalogs) {
            val existing = dao.get(catalog.id)
            if (existing != null && !isAnonymousRowOf(existing, catalog)) continue
            dao.upsert(catalog)
            restored++
        }
        return restored
    }

    /** Whether [existing] is the passwordless shape of [catalog], waiting to be signed into. */
    private fun isAnonymousRowOf(existing: RemoteServer, catalog: RemoteServer): Boolean =
        existing.kind == catalog.kind &&
            existing.baseUrl == catalog.baseUrl &&
            !holdsSecret(existing) &&
            holdsSecret(catalog)

    /**
     * Whether the row has a secret of its own to sign in with.
     *
     * Every kind keeps it in a different column, and a WebDAV row without one
     * still answers `Anonymous` rather than null, so the answer is read off the
     * columns rather than off `credentials`.
     */
    private fun holdsSecret(server: RemoteServer): Boolean =
        listOf(
            server.passwordCipher,
            server.apiKeyCipher,
            server.koboTokenCipher,
            server.liseurTokenCipher,
            server.orbitAccessCipher,
            server.orbitRefreshCipher,
        ).any { it != null }

    /**
     * The same, from the list that carries no secrets.
     *
     * Those rows cannot reach their server until the reader signs in again;
     * what they restore is the shelf's shape, so the addresses are there to
     * sign into rather than remembered.
     */
    suspend fun restoreListed(dao: RemoteServerDao, listed: JSONArray): Int {
        var restored = 0
        for (index in 0 until listed.length()) {
            val entry = runCatching { listed.getJSONObject(index) }.getOrNull() ?: continue
            val catalog = runCatching { AccountBackup.decodeListedCatalog(entry) }.getOrNull() ?: continue
            if (dao.get(catalog.id) != null) continue
            dao.upsert(catalog)
            restored++
        }
        return restored
    }
}
