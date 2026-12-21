package com.chmouel.liseur.data.library

import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.db.RemoteServerDao
import com.chmouel.liseur.data.remote.AccountBackup
import com.chmouel.liseur.data.remote.ServerKind
import com.chmouel.liseur.data.remote.UnreadableCredentialException
import org.json.JSONArray
import org.json.JSONException

data class CatalogRestoreResult(val restored: Int = 0, val skipped: Int = 0)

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
                AccountBackup.encodeCatalog(server).also { AccountBackup.decodeCatalog(it) }
            } catch (e: UnreadableCredentialException) {
                // A credential this Keystore cannot open is counted and left
                // out: failing the whole export over one share would cost the
                // reader every other setting too.
                skipped++
                continue
            } catch (e: IllegalStateException) {
                skipped++
                continue
            } catch (e: JSONException) {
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
        val rows = dao.browseServers().filter { AccountBackup.listedUrl(it.baseUrl) != null }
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
            if (existing != null && !isUnsignedRowOf(existing, catalog) &&
                !isPasswordlessShapeOf(catalog, existing)
            ) continue
            dao.upsert(keepingSecret(existing, catalog))
            restored++
        }
        return restored
    }

    /**
     * Whether [catalog] is the same connection as [existing] but without the
     * secret that reaches it.
     *
     * An archive exported without a password, restored onto a device whose copy
     * of that catalog still signs in, must not take the working credential
     * away: the archive is silent about the password, not saying there is none.
     * This is the mirror of [isUnsignedRowOf], which upgrades the device's
     * passwordless row when the archive has the secret.
     */
    private fun isPasswordlessShapeOf(catalog: RemoteServer, existing: RemoteServer): Boolean =
        !holdsSecret(catalog) && holdsSecret(existing) && sameListedCatalog(existing, catalog)

    /** [catalog], wearing whatever [existing] had to sign in with where it has nothing itself. */
    private fun keepingSecret(existing: RemoteServer?, catalog: RemoteServer): RemoteServer {
        if (existing == null || holdsSecret(catalog)) return catalog
        return catalog.copy(
            passwordCipher = existing.passwordCipher,
            apiKeyCipher = existing.apiKeyCipher,
            koboTokenCipher = existing.koboTokenCipher,
            liseurTokenCipher = existing.liseurTokenCipher,
            orbitAccessCipher = existing.orbitAccessCipher,
            orbitRefreshCipher = existing.orbitRefreshCipher,
            orbitSessionId = existing.orbitSessionId,
            orbitAccessExpires = existing.orbitAccessExpires,
            accountId = catalog.accountId ?: existing.accountId,
            liseurAccountId = catalog.liseurAccountId ?: existing.liseurAccountId,
        )
    }

    /** Whether [existing] is the passwordless shape of [catalog], waiting to be signed into. */
    private fun isUnsignedRowOf(existing: RemoteServer, catalog: RemoteServer): Boolean =
        !holdsSecret(existing) && holdsSecret(catalog) && sameListedCatalog(existing, catalog)

    private fun sameListedCatalog(left: RemoteServer, right: RemoteServer): Boolean =
        left.kind == right.kind && left.username.orEmpty() == right.username.orEmpty() &&
            AccountBackup.listedUrl(left.baseUrl) == AccountBackup.listedUrl(right.baseUrl) &&
            left.catalogUrl?.let(AccountBackup::listedUrl) == right.catalogUrl?.let(AccountBackup::listedUrl) &&
            (left.userId == null || right.userId == null || left.userId == right.userId) &&
            (left.kind == ServerKind.LISEUR_SYNC || left.accountId == null || right.accountId == null ||
                left.accountId == right.accountId) &&
            (left.liseurAccountId == null || right.liseurAccountId == null ||
                left.liseurAccountId == right.liseurAccountId)

    /**
     * Whether the row has a secret of its own to sign in with.
     *
     * Every kind keeps it in a different column, and a WebDAV row without one
     * still answers `Anonymous` rather than null, so the answer is read off the
     * columns rather than off `credentials`.
     */
    private fun holdsSecret(server: RemoteServer): Boolean =
        AccountBackup.hasUrlCredential(server.baseUrl) ||
            server.catalogUrl?.let(AccountBackup::hasUrlCredential) == true || listOf(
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
    suspend fun restoreListed(dao: RemoteServerDao, listed: JSONArray): Int = restoreListedWithReport(dao, listed).restored

    suspend fun restoreListedWithReport(dao: RemoteServerDao, listed: JSONArray): CatalogRestoreResult {
        var restored = 0
        var skipped = 0
        val seen = hashSetOf<Long>()
        for (index in 0 until listed.length()) {
            val catalog = listed.optJSONObject(index)?.let(AccountBackup::decodeListedCatalog)
            if (catalog == null || !seen.add(catalog.id)) {
                skipped++
                continue
            }
            val existing = dao.get(catalog.id)
            if (existing != null) {
                if (!sameListedCatalog(existing, catalog)) skipped++
                continue
            }
            dao.upsert(catalog)
            restored++
        }
        return CatalogRestoreResult(restored, skipped)
    }
}
