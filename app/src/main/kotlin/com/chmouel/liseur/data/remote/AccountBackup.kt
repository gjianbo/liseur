package com.chmouel.liseur.data.remote

import com.chmouel.liseur.data.calibre.CredentialCipher
import com.chmouel.liseur.data.db.RemoteServer
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** A saved credential this device can no longer decrypt, so it cannot go into a backup. */
internal class UnreadableCredentialException : IllegalStateException("Unreadable saved credential")

/** Explicit connection allowlist: no cursors, acknowledgements, or queued work. */
internal object AccountBackup {
    fun encode(server: RemoteServer): JSONObject = JSONObject().apply {
        put("kind", server.kind.name)
        put("baseUrl", server.baseUrl)
        put("catalogUrl", server.catalogUrl ?: JSONObject.NULL)
        put("username", server.username ?: JSONObject.NULL)
        put("displayName", server.displayName ?: JSONObject.NULL)
        put("preferredFormat", server.preferredFormat ?: JSONObject.NULL)
        put(
            "accountId",
            server.accountId.takeUnless { server.kind == ServerKind.LISEUR_SYNC } ?: JSONObject.NULL,
        )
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
            // liseur-sync's credential is a device token minted for this phone,
            // never a password the reader typed: it stays here and the restored
            // device pairs again. Carrying it would make two devices one device
            // in the server's op log, and revoking it on either would break both.
            "liseurToken" to null,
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
        val accountId = if (kind == ServerKind.LISEUR_SYNC) null else text("accountId")
        val liseurToken = text("liseurToken")?.also { require(it.isNotEmpty()) }
            ?.takeUnless { kind == ServerKind.LISEUR_SYNC }
            ?.let(seal)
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
            ServerKind.LISEUR_SYNC -> server.accountId == null && server.liseurTokenCipher == null
            ServerKind.BOOKORBIT -> server.orbitAccessCipher != null && server.orbitRefreshCipher != null
            ServerKind.CUSTOM, ServerKind.WEBDAV ->
                server.passwordCipher == null || server.username != null
        })
        return server
    }

    /** One catalog entry of an encrypted payload, back as the row it came from. */
    fun decodeCatalog(json: JSONObject, seal: (String) -> String = { it }): RemoteServer {
        val id = json.getLong("id")
        require(id > RemoteServer.SINGLE_ID)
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
        .put("baseUrl", server.baseUrl)
        .put("catalogUrl", server.catalogUrl ?: JSONObject.NULL)
        .put("username", server.username ?: JSONObject.NULL)
        .put("displayName", server.displayName ?: JSONObject.NULL)
        .put("preferredFormat", server.preferredFormat ?: JSONObject.NULL)

    fun decodeListedCatalog(json: JSONObject): RemoteServer? {
        val id = json.getLong("id")
        if (id <= RemoteServer.SINGLE_ID) return null
        val kind = runCatching { ServerKind.valueOf(json.getString("kind")) }.getOrNull() ?: return null
        val base = runCatching { json.getString("baseUrl") }.getOrNull() ?: return null
        if (runCatching { validateUrl(base) }.isFailure) return null
        val catalog = json.text("catalogUrl")?.also { if (runCatching { validateUrl(it) }.isFailure) return null }
        return RemoteServer(
            id = id, kind = kind, baseUrl = base, catalogUrl = catalog,
            username = json.text("username"), passwordCipher = null, apiKeyCipher = null,
            accountId = null, userId = null, koboTokenCipher = null, canDownload = false,
            addedAt = System.currentTimeMillis(), catalogSyncedAt = null, positionSyncedAt = null,
            syncToken = null, displayName = json.text("displayName"),
            preferredFormat = json.text("preferredFormat"),
        )
    }

    fun validateUrl(value: String) {
        val url = requireNotNull(value.toHttpUrlOrNull())
        require(url.username.isEmpty() && url.password.isEmpty() && url.fragment == null)
    }
}

/** A nullable string of the payload; a missing key and a JSON null read the same. */
private fun JSONObject.text(name: String): String? =
    if (!has(name) || get(name) == JSONObject.NULL) null else get(name) as? String
