package com.chmouel.liseur.data.remote

import com.chmouel.liseur.data.calibre.CredentialCipher
import com.chmouel.liseur.data.db.RemoteServer
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** A saved credential this device can no longer decrypt, so it cannot go into a backup. */
internal class UnreadableCredentialException : IllegalStateException("Unreadable saved credential")

/** Explicit connection allowlist: no cursors, acknowledgements, or queued work. */
internal object AccountBackup {
    private val CREDENTIAL_QUERY_NAME = Regex("key|token|pass|secret|auth|sig|session", RegexOption.IGNORE_CASE)

    fun encode(server: RemoteServer): JSONObject = JSONObject().apply {
        put("kind", server.kind.name)
        put("baseUrl", server.baseUrl)
        put("catalogUrl", server.catalogUrl ?: JSONObject.NULL)
        put("username", server.username ?: JSONObject.NULL)
        put("displayName", server.displayName ?: JSONObject.NULL)
        put("preferredFormat", server.preferredFormat ?: JSONObject.NULL)
        // For liseur-sync this column is the device id its token was minted
        // for: the server files this phone's ops under it, so it travels with
        // the token. The other kinds already carried their account id here.
        put("accountId", server.accountId ?: JSONObject.NULL)
        put("userId", server.userId ?: JSONObject.NULL)
        put("liseurAccountId", server.liseurAccountId ?: JSONObject.NULL)
        put("orbitSessionId", server.orbitSessionId ?: JSONObject.NULL)
        put("orbitAccessExpires", server.orbitAccessExpires)
        put("canDownload", server.canDownload)
        put("canManageLibrary", server.canManageLibrary)
        put("canUpload", server.canUpload)
        put("canDelete", server.canDelete)
        put("canReadInsights", server.canReadInsights)
        put("canAdmin", server.canAdmin)
        mapOf("password" to server.passwordCipher, "apiKey" to server.apiKeyCipher,
            "koboToken" to server.koboTokenCipher,
            // A liseur-sync device token is a secret like the others: it
            // signs in, it is never shown again, and it is the only way back
            // into an account whose password the server does not keep. So it
            // travels in the encrypted payload, and a restore is a working
            // library rather than a card asking for a password the reader may
            // no longer have. Two phones restored from one archive then share
            // this device's identity in the server's op log, which is what a
            // backup that names a password is: this device, movable.
            "liseurToken" to server.liseurTokenCipher,
            "orbitAccess" to server.orbitAccessCipher, "orbitRefresh" to server.orbitRefreshCipher,
        ).forEach { (name, cipher) ->
            put(name, cipher?.let { CredentialCipher.decrypt(it) ?: throw UnreadableCredentialException() } ?: JSONObject.NULL)
        }
    }

    /**
     * A browse-only catalog, with the row id it answers to.
     *
     * The id travels because a book's url spells it (`browse:<id>:…`), so a
     * restored catalog that came back under another id would leave every book
     * taken from it pointing at nothing.
     */
    fun encodeCatalog(server: RemoteServer): JSONObject = JSONObject()
        .put("id", server.id)
        .put("account", encode(server))

    /** With the identity seal this only validates; the restore seals on the destination device. */
    fun decode(json: JSONObject, seal: (String) -> String = { it }): RemoteServer {
        /**
         * Missing and null read the same.
         *
         * A payload written by an older build has fewer keys than this one
         * knows — the label and the format a catalog was read in were added
         * after the first archives went out. A strict read would turn every
         * backup made before that into `INVALID_ARCHIVE`, and a backup is the
         * one file a reader reaches for when something has already gone wrong.
         */
        fun text(name: String): String? = json.text(name)
        fun secret(name: String): String? = text(name)?.also { require(name == "password" || it.isNotEmpty()) }?.let(seal)
        // A key this build knows and an older one never wrote reads as false,
        // for the same reason: the capability is then simply absent, which is
        // what a server that predates it would have said.
        fun bool(name: String): Boolean = when (val value = json.opt(name)) {
            null, JSONObject.NULL -> false
            is Boolean -> value
            else -> error("Invalid account capability")
        }
        fun number(name: String): Long {
            val value = when (val raw = json.opt(name)) {
                null, JSONObject.NULL -> return 0
                else -> raw as? Number ?: error("Invalid account number")
            }
            val number = value.toDouble()
            require(number.isFinite() && number >= 0 && number % 1.0 == 0.0 && number < Long.MAX_VALUE.toDouble())
            return value.toLong()
        }
        fun int(name: String): Int? = if (json.opt(name) == null || json.opt(name) == JSONObject.NULL) null else
            number(name).also { require(it <= Int.MAX_VALUE) }.toInt()
        val kind = ServerKind.valueOf(json.getString("kind"))
        // The two keys a connection cannot do without: everything else may be
        // absent on an archive written before this build knew about it.
        val base = requireNotNull(text("baseUrl"))
        validateUrl(base)
        val catalog = text("catalogUrl")?.also(::validateUrl)
        // A liseur-sync row keeps both halves of its pairing or neither: the
        // device token signs in, and the device id next to it is what the
        // server files this phone's ops under. An archive from before they
        // travelled has neither, which reads as an account to pair again.
        val accountId = text("accountId")
        val liseurToken = text("liseurToken")?.also { require(it.isNotEmpty()) }?.let(seal)
        val server = RemoteServer(
            kind = kind, baseUrl = base, catalogUrl = catalog, username = text("username"),
            passwordCipher = secret("password"), apiKeyCipher = secret("apiKey"), accountId = accountId,
            userId = int("userId"), koboTokenCipher = secret("koboToken"),
            canDownload = bool("canDownload"), canManageLibrary = bool("canManageLibrary"),
            canUpload = bool("canUpload"), canDelete = bool("canDelete"), canReadInsights = bool("canReadInsights"),
            canAdmin = bool("canAdmin"), addedAt = System.currentTimeMillis(),
            catalogSyncedAt = null, positionSyncedAt = null, syncToken = null,
            liseurTokenCipher = liseurToken, liseurAccountId = text("liseurAccountId"),
            orbitAccessCipher = secret("orbitAccess"), orbitRefreshCipher = secret("orbitRefresh"),
            orbitAccessExpires = number("orbitAccessExpires"), orbitSessionId = int("orbitSessionId"),
            displayName = text("displayName"), preferredFormat = text("preferredFormat"),
        )
        require(when (kind) {
            ServerKind.CALIBRE -> server.username != null && server.passwordCipher != null
            ServerKind.KOMGA -> server.apiKeyCipher != null
            // Either a paired account or one whose archive predates the token
            // travelling. A token without a device id is still a credential
            // the server accepts; the id is only what a later pairing offers
            // back, so refusing it would make an older server's account
            // unreadable.
            ServerKind.LISEUR_SYNC -> true
            ServerKind.BOOKORBIT -> server.orbitAccessCipher != null && server.orbitRefreshCipher != null
            ServerKind.CUSTOM, ServerKind.WEBDAV ->
                server.passwordCipher == null || server.username != null
        })
        return server
    }

    /** One catalog entry of an encrypted payload, back as the row it came from. */
    fun decodeCatalog(json: JSONObject, seal: (String) -> String = { it }): RemoteServer {
        val id = checkNotNull(catalogId(json))
        return decode(json.getJSONObject("account"), seal).copy(id = id)
    }

    /**
     * What the plain list carries: where a catalog is and what it is called,
     * and no secret at all.
     *
     * A row built from this cannot reach its server until the reader signs in
     * again — that is the point. It exists so an archive without a password
     * still brings the libraries back as a list to sign into, rather than
     * leaving the shelf empty and the addresses nowhere.
     */
    fun encodeListedCatalog(server: RemoteServer): JSONObject = JSONObject()
        .put("id", server.id)
        .put("kind", server.kind.name)
        .put("baseUrl", listedUrl(server.baseUrl) ?: JSONObject.NULL)
        .put("catalogUrl", server.catalogUrl?.let(::listedUrl) ?: JSONObject.NULL)
        .put("username", server.username ?: JSONObject.NULL)
        .put("displayName", server.displayName ?: JSONObject.NULL)
        .put("preferredFormat", server.preferredFormat ?: JSONObject.NULL)
        .put("accountId", server.accountId.takeUnless { server.kind == ServerKind.LISEUR_SYNC } ?: JSONObject.NULL)
        .put("userId", server.userId ?: JSONObject.NULL)
        .put("liseurAccountId", server.liseurAccountId ?: JSONObject.NULL)

    fun decodeListedCatalog(json: JSONObject): RemoteServer? = catalogId(json)?.let { decodeListed(json, it) }

    fun decodeListedMain(json: JSONObject): RemoteServer? =
        if (json.opt("id") == RemoteServer.SINGLE_ID.toInt() || json.opt("id") == RemoteServer.SINGLE_ID) {
            decodeListed(json, RemoteServer.SINGLE_ID)
        } else {
            null
        }

    private fun decodeListed(json: JSONObject, id: Long): RemoteServer? {
        val kind = runCatching { ServerKind.valueOf(json.getString("kind")) }.getOrNull() ?: return null
        val base = json.text("baseUrl")?.let(::listedUrl) ?: return null
        val catalog = json.text("catalogUrl")?.let { listedUrl(it) ?: return null }
        return RemoteServer(
            id = id, kind = kind, baseUrl = base, catalogUrl = catalog,
            username = json.text("username"), passwordCipher = null, apiKeyCipher = null,
            accountId = json.text("accountId").takeUnless { kind == ServerKind.LISEUR_SYNC },
            userId = (json.opt("userId") as? Int)?.takeIf { it >= 0 }, koboTokenCipher = null, canDownload = false,
            addedAt = System.currentTimeMillis(), catalogSyncedAt = null, positionSyncedAt = null,
            syncToken = null, displayName = json.text("displayName"),
            preferredFormat = json.text("preferredFormat"),
            liseurAccountId = json.text("liseurAccountId").takeIf { kind == ServerKind.LISEUR_SYNC },
        )
    }

    private fun catalogId(json: JSONObject): Long? {
        val id = json.opt("id")
        return when (id) {
            null -> null
            is Int -> id.toLong()
            is Long -> id
            else -> null
        }?.takeIf { it > RemoteServer.SINGLE_ID && it < Long.MAX_VALUE }
    }

    fun listedUrl(value: String): String? {
        val url = value.toHttpUrlOrNull() ?: return null
        val builder = url.newBuilder().username("").password("").fragment(null)
        url.queryParameterNames.filter(CREDENTIAL_QUERY_NAME::containsMatchIn)
            .forEach(builder::removeAllQueryParameters)
        return builder.build().toString()
    }

    fun hasUrlCredential(value: String): Boolean {
        val url = value.toHttpUrlOrNull() ?: return false
        return url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.queryParameterNames.any(CREDENTIAL_QUERY_NAME::containsMatchIn)
    }

    /**
     * [restored], wearing the pairing this device already holds when it is the
     * same liseur-sync account and the archive brought no token.
     *
     * An archive written before the device token travelled — or one restored
     * from a build that never carried it — describes an account with an
     * address, a login name and nothing to sign in with. Writing that over a
     * phone that is already paired turns a working library into one that asks
     * for a password, which is a restore losing something it never had to
     * touch. Anything else about the account still comes from the archive.
     */
    fun keepingPairing(restored: RemoteServer, existing: RemoteServer?): RemoteServer {
        if (restored.kind != ServerKind.LISEUR_SYNC || restored.liseurTokenCipher != null) return restored
        if (existing == null || existing.kind != ServerKind.LISEUR_SYNC) return restored
        if (existing.liseurTokenCipher == null || !sameLiseurAccount(existing, restored)) return restored
        return restored.copy(
            liseurTokenCipher = existing.liseurTokenCipher,
            // The device id the token was minted for, when the archive did not
            // bring one: the pair is what the server recognises. The stable
            // account id goes along for the same reason the token does — it is
            // the account this pairing signs in to, and losing it would move
            // the account's sync state under a different key.
            accountId = restored.accountId ?: existing.accountId,
            liseurAccountId = restored.liseurAccountId ?: existing.liseurAccountId,
        )
    }

    /** Whether two rows describe one liseur-sync login on one server. */
    private fun sameLiseurAccount(left: RemoteServer, right: RemoteServer): Boolean {
        if (listedUrl(left.baseUrl) != listedUrl(right.baseUrl)) return false
        val leftAccount = left.liseurAccountId
        val rightAccount = right.liseurAccountId
        return if (leftAccount != null && rightAccount != null) {
            leftAccount == rightAccount
        } else {
            left.username != null && left.username == right.username
        }
    }

    fun validateUrl(value: String) {
        val url = requireNotNull(value.toHttpUrlOrNull())
        require(url.username.isEmpty() && url.password.isEmpty() && url.fragment == null)
    }
}

/** A nullable string of the payload; a missing key and a JSON null read the same. */
private fun JSONObject.text(name: String): String? =
    if (!has(name) || get(name) == JSONObject.NULL) null else get(name) as? String
