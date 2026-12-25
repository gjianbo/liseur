package com.chmouel.liseur.data.remote

import com.chmouel.liseur.data.bookorbit.BookOrbitCatalogClient
import com.chmouel.liseur.data.calibre.BookDownloadRepository
import com.chmouel.liseur.data.calibre.CalibreUrl
import com.chmouel.liseur.data.calibre.DownloadProgress
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.BookDao
import com.chmouel.liseur.data.db.BookMetadataDao
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.db.BookOrbitBindingDao
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.db.RemoteServerDao
import com.chmouel.liseur.data.library.BookRemoval
import com.chmouel.liseur.data.liseursync.LiseurSyncCatalogClient
import com.chmouel.liseur.data.opds.GutenbergBrowse
import com.chmouel.liseur.data.opds.OpdsCatalogClient
import com.chmouel.liseur.data.webdav.WebdavCatalogClient
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class BrowseCategory(val id: String, val title: String)

data class BrowseListing(
    val categories: List<BrowseCategory> = emptyList(),
    val books: List<RemoteBook> = emptyList(),
    val complete: Boolean = true,
    /** Where the rest of this section continues, when only its first pages were read. */
    val nextPage: String? = null,
    /** How many requests reading this listing took. */
    val requests: Int = 0,
)

/** One full read of a non-OPDS catalog: its books and, for liseur-sync, its named folders. */
internal data class BrowseWalk(
    val books: List<RemoteBook>,
    val complete: Boolean,
    val folders: Map<String, BrowseCategory> = emptyMap(),
)

/**
 * The last catalog walked, so moving between its categories does not
 * read the whole catalog again. Keyed by the connection's identity: a
 * reconnected or re-keyed server walks afresh.
 */
internal class BrowseWalkCache {
    data class Key(
        val serverId: Long,
        val addedAt: Long,
        val accountKey: String,
        val credentialVersion: String? = null,
    )

    private val lock = Mutex()
    private var entry: Pair<Key, BrowseWalk>? = null
    private var generation = 0L
    private var requested: Key? = null

    suspend fun get(key: Key, fresh: Boolean, walk: suspend () -> BrowseWalk): BrowseWalk {
        val request = lock.withLock {
            entry?.takeIf { !fresh && it.first == key }?.second?.let { return it }
            requested = key
            ++generation
        }
        val result = walk()
        lock.withLock { if (generation == request) entry = key to result }
        return result
    }

    suspend fun forget(serverId: Long) = lock.withLock {
        if (requested?.serverId == serverId) {
            generation++
            requested = null
        }
        if (entry?.first?.serverId == serverId) entry = null
    }
}

/** Keep Coil's URL based cover cache separate for each saved connection. */
internal fun browseCoverUrl(url: String, server: RemoteServer): String {
    val separator = if ('#' in url) '&' else '#'
    return "$url${separator}liseur-browse=${browseCoverScope(server)}"
}

/** [url], retagged for [server] after a book moves to it from another saved connection. */
internal fun rescopedBrowseCoverUrl(url: String, server: RemoteServer): String =
    browseCoverUrl(url.replace(BROWSE_COVER_TAG, ""), server)

private val BROWSE_COVER_TAG = Regex("[#&]liseur-browse=[0-9a-f]*$")

internal fun browseCoverScope(server: RemoteServer): String {
    val identity = "${server.id}|${server.addedAt}|${server.accountKey}"
    val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
        .take(12).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    return digest
}

internal fun BrowseCoverSource.matches(server: RemoteServer): Boolean =
    serverId == server.id && scope != null && scope == browseCoverScope(server)

data class BrowseConnectionResult(val id: Long? = null, val failure: SetupFailure? = null)

internal sealed interface BrowseReconnectResult {
    data object Connected : BrowseReconnectResult
    data object IdentityMismatch : BrowseReconnectResult
    data class Failed(val failure: SetupFailure) : BrowseReconnectResult
}

internal val RemoteServer.isAnonymousBrowse: Boolean
    get() = (kind == ServerKind.CUSTOM || kind == ServerKind.WEBDAV) &&
        username.isNullOrBlank() && passwordCipher == null

internal val RemoteServer.canEnterBrowseLogin: Boolean
    get() = when (kind) {
        ServerKind.LISEUR_SYNC -> liseurAccountId != null
        ServerKind.BOOKORBIT -> accountId != null
        else -> false
    }

internal val RemoteServer.canEnterBrowseToken: Boolean
    get() = kind == ServerKind.LISEUR_SYNC && (liseurAccountId != null || liseurDeviceId != null)

private fun matchesBrowseAddress(saved: String, answered: String): Boolean {
    val first = saved.toHttpUrlOrNull() ?: return false
    val second = answered.toHttpUrlOrNull() ?: return false
    return RemoteUrl.sameAddress(first.toString(), second.toString())
}

private fun RemoteServer.browseReconnectAddress(): String? {
    val root = baseUrl.toHttpUrlOrNull() ?: return null
    val storedCatalog = catalogUrl ?: return null
    val catalog = storedCatalog.toHttpUrlOrNull() ?: return null
    if (listOf(root, catalog).any { it.username.isNotEmpty() || it.password.isNotEmpty() || it.fragment != null }) {
        return null
    }
    if (root.scheme != catalog.scheme || root.host != catalog.host || root.port != catalog.port) return null
    if (kind == ServerKind.WEBDAV) {
        val prefix = root.encodedPath.trimEnd('/')
        val path = catalog.encodedPath
        return storedCatalog.takeIf { path.trimEnd('/') == prefix || path.startsWith("$prefix/") }
    }
    return if (kind == ServerKind.CUSTOM) storedCatalog else baseUrl
}

private fun RemoteServer.acceptsBrowseCredentials(credential: RemoteCredentials): Boolean = when (credential) {
    RemoteCredentials.Anonymous -> isAnonymousBrowse
    is RemoteCredentials.Basic -> !isAnonymousBrowse && credential.username.isNotBlank() &&
        credential.password.isNotBlank() && (credential.username == username || canEnterBrowseLogin)
    is RemoteCredentials.ApiKey -> kind == ServerKind.KOMGA && credential.key.isNotBlank()
    is RemoteCredentials.Bearer -> canEnterBrowseToken
    RemoteCredentials.Deferred -> false
}

private fun RemoteServer.matchesBrowseAccount(found: ServerCapabilities, credential: RemoteCredentials): Boolean =
    when (kind) {
        ServerKind.CUSTOM, ServerKind.WEBDAV -> acceptsBrowseCredentials(credential)
        ServerKind.CALIBRE -> userId == null || userId == found.calibreUserId
        ServerKind.KOMGA -> if (accountId != null) {
            accountId == found.accountId
        } else {
            !username.isNullOrBlank() && username != "Komga" && username == found.displayName
        }
        ServerKind.BOOKORBIT -> accountId == null || accountId == found.accountId
        ServerKind.LISEUR_SYNC -> when {
            liseurAccountId != null -> liseurAccountId == found.liseurAccountId
            liseurDeviceId != null -> liseurDeviceId == found.accountId
            else -> credential is RemoteCredentials.Basic && credential.username == username
        }
    }

private fun RemoteServer.isSameBrowseConnection(other: RemoteServer): Boolean =
    id == other.id && kind == other.kind && addedAt == other.addedAt && accountKey == other.accountKey &&
        baseUrl == other.baseUrl && catalogUrl == other.catalogUrl && orbitEpoch == other.orbitEpoch &&
        passwordCipher == other.passwordCipher && apiKeyCipher == other.apiKeyCipher &&
        liseurTokenCipher == other.liseurTokenCipher

private fun RemoteServer.withBrowseSignIn(
    credential: RemoteCredentials,
    found: ServerCapabilities,
): RemoteServer? {
    if (kind == ServerKind.LISEUR_SYNC && found.liseurToken.isNullOrBlank()) return null
    if (kind == ServerKind.BOOKORBIT &&
        (found.orbitAccessToken.isNullOrBlank() || found.orbitRefreshToken.isNullOrBlank())
    ) {
        return null
    }
    val basic = credential as? RemoteCredentials.Basic
    val apiKey = credential as? RemoteCredentials.ApiKey
    return copy(
        username = basic?.username?.takeIf { canEnterBrowseLogin } ?: username,
        passwordCipher = basic?.takeIf { kind.signsWithStoredPassword }?.let { RemoteServer.seal(it.password) },
        apiKeyCipher = RemoteServer.seal(apiKey?.key),
        accountId = if (kind == ServerKind.LISEUR_SYNC) found.accountId else accountId ?: found.accountId,
        userId = userId ?: found.calibreUserId,
        liseurAccountId = liseurAccountId ?: found.liseurAccountId,
        liseurTokenCipher = RemoteServer.seal(found.liseurToken),
        orbitAccessCipher = RemoteServer.seal(found.orbitAccessToken),
        orbitRefreshCipher = RemoteServer.seal(found.orbitRefreshToken),
        orbitAccessExpires = found.orbitAccessExpiresAt,
        orbitSessionId = found.orbitSessionId,
        orbitEpoch = if (kind == ServerKind.BOOKORBIT) nextConnectionStamp(orbitEpoch) else orbitEpoch,
        canDownload = found.canDownload,
    )
}

/**
 * Whether a saved catalog can still be read, as a pull on the saved list says
 * it.
 *
 * The three answers a reader acts on differently: the share answers, it wants
 * a sign-in first, or nothing is there. A catalog that lost its password to a
 * restore is the middle one, and it is the answer worth having before opening
 * something that will only complain.
 */
enum class BrowseHealth {
    /** The server answered with the credential on file. */
    CONNECTED,

    /** The server refused the stored credential, or there is none to send. */
    SIGN_IN_REQUIRED,

    /** Nothing answered: offline, wrong address, or not this kind of server. */
    UNREACHABLE,
}

/** What a sign-in found, before anything is saved. */
data class BrowseProbeResult(
    val capabilities: ServerCapabilities? = null,
    val failure: SetupFailure? = null,
)

enum class BrowseOwnedState { QUEUED, DOWNLOADING, IN_LIBRARY, FAILED }

/** What the library already holds for one catalog book, and how far its download has got. */
data class BrowseOwned(val state: BrowseOwnedState, val fraction: Float? = null)

internal fun browseOwned(book: Book, progress: DownloadProgress?): BrowseOwned = when {
    progress?.queued == true -> BrowseOwned(BrowseOwnedState.QUEUED)
    progress != null -> BrowseOwned(BrowseOwnedState.DOWNLOADING, progress.fraction)
    book.localUri != null || book.downloadState == DownloadState.DOWNLOADED -> BrowseOwned(BrowseOwnedState.IN_LIBRARY)
    book.downloadState == DownloadState.QUEUED -> BrowseOwned(BrowseOwnedState.QUEUED)
    book.downloadState == DownloadState.DOWNLOADING -> BrowseOwned(BrowseOwnedState.DOWNLOADING)
    book.downloadState == DownloadState.FAILED -> BrowseOwned(BrowseOwnedState.FAILED)
    else -> BrowseOwned(BrowseOwnedState.IN_LIBRARY)
}

/** [browse] and every other saved catalog signed in to the same account. */
internal fun sameAccount(browse: RemoteServer, saved: List<RemoteServer>): Set<Long> =
    saved.filter { it.kind == browse.kind && it.accountKey == browse.accountKey }
        .mapTo(mutableSetOf(browse.id), RemoteServer::id)

/** Another saved catalog signed in to [removed]'s account, to keep its downloaded books. */
internal fun survivingSibling(removed: RemoteServer, saved: List<RemoteServer>): RemoteServer? =
    saved.firstOrNull { it.id != removed.id && it.kind == removed.kind && it.accountKey == removed.accountKey }

/**
 * Whether the library already holds this book from [browse]'s account: from [browse] itself,
 * from a same-account catalog in [siblings] (see [sameAccount]), or from the main connection.
 */
internal fun Book.belongsToBrowse(browse: RemoteServer, main: RemoteServer?, siblings: Set<Long>): Boolean =
    browseServerId in siblings ||
        (browseServerId == null && remoteUuid != null && main?.kind == browse.kind &&
            main.accountKey == browse.accountKey)

/** Saved catalog connections keep separate credentials and catalog walks. */
class BrowseCatalogRepository(
    private val servers: RemoteServerDao,
    private val books: BookDao,
    private val orbitBindings: BookOrbitBindingDao,
    private val removal: BookRemoval,
    private val downloads: BookDownloadRepository,
    private val router: RemoteRouter,
    private val setups: Map<ServerKind, ServerSetup>,
    private val orbitCatalog: (Long) -> BookOrbitCatalogClient,
    private val closeOrbit: suspend (RemoteServer) -> Unit = {},
    private val inTransaction: suspend (suspend () -> Unit) -> Unit,
    private val metadata: BookMetadataDao? = null,
    /**
     * FORK(gjianbo/liseur): how a Markdown bundle is fetched.
     *
     * Null where no Markdown support is wired up, in which case a bundle is
     * treated like any other book and the EPUB path will fail on it — the
     * honest outcome, rather than a catalog row for a book nothing can open.
     */
    private val bundleDownload: ((
        bookId: String,
        accountKey: String,
        sha256: String?,
    ) -> Unit)? = null,
    private val observedBooks: Flow<List<Book>> = books.observeAll(),
) {
    private val changing = Mutex()
    private val walks = BrowseWalkCache()
    /**
     * The setup clients that can list folders, found by asking the ones
     * already here rather than by a second map to keep in step.
     */
    private val pickers: Map<ServerKind, FolderPicker> =
        setups.mapNotNull { (kind, setup) -> (setup as? FolderPicker)?.let { kind to it } }.toMap()
    val saved: Flow<List<RemoteServer>> = servers.observeBrowseServers()

    suspend fun addedIds(serverId: Long): Set<String> {
        val browse = servers.get(serverId) ?: return emptySet()
        val main = servers.get()
        val siblings = sameAccount(browse, servers.browseServers())
        return books.allOnce().filter { it.belongsToBrowse(browse, main, siblings) }
            .mapNotNull { it.remoteUuid }.toSet()
    }

    /** Books from this catalog already in the library, keyed by remote id, with live download state. */
    fun observeOwned(serverId: Long): Flow<Map<String, BrowseOwned>> =
        combine(
            observedBooks,
            downloads.progress,
            saved,
            servers.observe(),
        ) { allBooks, progress, catalogs, main ->
            val browse = catalogs.firstOrNull { it.id == serverId }
            val siblings = browse?.let { sameAccount(it, catalogs) }.orEmpty()
            allBooks.filter { browse != null && it.belongsToBrowse(browse, main, siblings) }
                .mapNotNull { book ->
                    book.remoteUuid?.let { it to browseOwned(book, progress[book.url]) }
                }.toMap()
        }

    /**
     * Which of [remoteIds] the library already holds from [server]'s account: through the main
     * connection, this catalog, or another saved catalog signed in to the same account.
     */
    private suspend fun heldRemoteIds(server: RemoteServer, remoteIds: List<String>): Set<String> {
        val main = servers.get()
        val siblings = sameAccount(server, servers.browseServers())
        return remoteIds.distinct().chunked(HELD_LOOKUP_CHUNK).flatMap { chunk ->
            books.byRemoteUuidsWithin(chunk, siblings.toList())
        }.filter { it.belongsToBrowse(server, main, siblings) }
            .mapNotNull(Book::remoteUuid)
            .toSet()
    }

    suspend fun connect(
        kind: ServerKind,
        address: String,
        username: String,
        password: String,
        apiKey: String,
        deviceToken: String,
        allowHttp: Boolean,
        /**
         * Where inside the server the shelf begins, for the kinds that
         * are told rather than asked. Empty means the address itself.
         */
        startPath: String = "",
        /** The reader's own word for this connection, if they gave one. */
        displayName: String = "",
    ): BrowseConnectionResult {
        val credential = credentialsFor(kind, username, password, apiKey, deviceToken)
        val setup = setups[kind] ?: return BrowseConnectionResult(failure = SetupFailure.WrongServer)
        val result = if (setup is StartDirectory) {
            setup.connectAt(address, startPath, credential, allowHttp)
        } else {
            setup.connect(address, credential, allowHttp)
        }
        val capabilities = when (result) {
            is SetupResult.Failure -> return BrowseConnectionResult(failure = result.reason)
            is SetupResult.Success -> result.capabilities
        }
        if (capabilities.catalogUrl == null) {
            return BrowseConnectionResult(failure = SetupFailure.WrongServer)
        }
        return changing.withLock {
            var id = 0L
            inTransaction {
                id = servers.nextBrowseId()
                servers.upsert(
                    RemoteServer(
                        id = id,
                        kind = kind,
                        baseUrl = capabilities.baseUrl,
                        catalogUrl = capabilities.catalogUrl,
                        username = username.trim().ifBlank {
                            // An open share and an open OPDS catalog have
                            // no user to name. The host is not one: it
                            // would show under the card as an account
                            // called `nas.local` and sit inside
                            // `accountKey`, which is how two logins to
                            // one share are told apart.
                            if (kind == ServerKind.CUSTOM || kind == ServerKind.WEBDAV) {
                                ""
                            } else {
                                capabilities.displayName
                            }
                        },
                        passwordCipher = (credential as? RemoteCredentials.Basic)
                            ?.takeIf { kind.signsWithStoredPassword }
                            ?.let { RemoteServer.seal(it.password) },
                        apiKeyCipher = (credential as? RemoteCredentials.ApiKey)
                            ?.let { RemoteServer.seal(it.key) },
                        accountId = capabilities.accountId,
                        userId = capabilities.calibreUserId,
                        koboTokenCipher = null,
                        canDownload = capabilities.canDownload,
                        addedAt = System.currentTimeMillis(),
                        catalogSyncedAt = null,
                        positionSyncedAt = null,
                        syncToken = null,
                        liseurTokenCipher = RemoteServer.seal(
                            capabilities.liseurToken ?: (credential as? RemoteCredentials.Bearer)?.token,
                        ),
                        liseurAccountId = capabilities.liseurAccountId,
                        orbitAccessCipher = RemoteServer.seal(capabilities.orbitAccessToken),
                        orbitRefreshCipher = RemoteServer.seal(capabilities.orbitRefreshToken),
                        orbitAccessExpires = capabilities.orbitAccessExpiresAt,
                        orbitSessionId = capabilities.orbitSessionId,
                        orbitEpoch = System.currentTimeMillis(),
                        displayName = displayName.trim().ifBlank { null },
                    ),
                )
            }
            BrowseConnectionResult(id = id)
        }
    }

    /**
     * Asks the server whether this address and these credentials work,
     * and saves nothing.
     *
     * Adding a share is two decisions and this is the first one: a
     * name and a start folder only mean something about a server that
     * answered. A probe that saved a row would leave half a library
     * behind every time a password was wrong.
     *
     * Nothing is asked about the start folder here — it is chosen after
     * the sign-in and probed again by [connect], so a folder that moved
     * in the meantime refuses the save rather than producing a library
     * pointing at nothing.
     */
    /**
     * Asks a saved catalog whether it still answers, without reading it whole.
     *
     * The setup client is the same one the add form uses, and its `connect` is
     * one request that proves the address and the credential together: a
     * `PROPFIND` at depth 0 for a share, a token introspection for liseur-sync,
     * an account read for Komga. Nothing is written and nothing is learned
     * twice, so a pull on a list of ten libraries costs ten small requests.
     *
     * The catalog's cached walk is dropped on the way, because the point of the
     * gesture is to look again: a share that no longer lists a book must not
     * keep offering it out of a walk read before the reader left.
     */
    internal suspend fun health(server: RemoteServer): BrowseHealth {
        val address = server.catalogUrl ?: server.baseUrl
        val credential = server.credentials ?: return BrowseHealth.SIGN_IN_REQUIRED
        walks.forget(server.id)
        if (server.kind == ServerKind.BOOKORBIT) {
            // BookOrbit's access token lives minutes; the browser renews it
            // from the refresh token through the session the client already
            // holds. The setup client only knows the stored bearer, so asking
            // it would call a healthy catalog expired.
            return try {
                orbitCatalog(server.id).search(server.baseUrl, credential, "")
                BrowseHealth.CONNECTED
            } catch (error: CancellationException) {
                throw error
            } catch (error: RemoteHttpFailure) {
                when (error.reason) {
                    SyncFailure.Unauthorised, SyncFailure.Forbidden -> BrowseHealth.SIGN_IN_REQUIRED
                    else -> BrowseHealth.UNREACHABLE
                }
            } catch (error: IOException) {
                BrowseHealth.UNREACHABLE
            }
        }
        val setup = setups[server.kind] ?: return BrowseHealth.UNREACHABLE
        val allowHttp = server.baseUrl.startsWith("http://", ignoreCase = true)
        return when (val result = setup.connect(address, credential, allowHttp)) {
            is SetupResult.Success -> BrowseHealth.CONNECTED
            is SetupResult.Failure -> when (result.reason) {
                SetupFailure.SignInRequired, SetupFailure.BadCredentials,
                SetupFailure.InsufficientScopes,
                -> BrowseHealth.SIGN_IN_REQUIRED
                else -> BrowseHealth.UNREACHABLE
            }
        }
    }

    suspend fun probe(
        kind: ServerKind,
        address: String,
        username: String,
        password: String,
        apiKey: String,
        deviceToken: String,
        allowHttp: Boolean,
    ): BrowseProbeResult {
        val credential = credentialsFor(kind, username, password, apiKey, deviceToken)
        val setup = setups[kind] ?: return BrowseProbeResult(failure = SetupFailure.WrongServer)
        return when (val result = setup.connect(address, credential, allowHttp)) {
            is SetupResult.Failure -> BrowseProbeResult(failure = result.reason)
            is SetupResult.Success ->
                if (result.capabilities.catalogUrl == null) {
                    BrowseProbeResult(failure = SetupFailure.WrongServer)
                } else {
                    BrowseProbeResult(capabilities = result.capabilities)
                }
        }
    }

    internal suspend fun reconnect(
        expected: RemoteServer,
        username: String,
        password: String,
        apiKey: String,
        deviceToken: String,
    ): BrowseReconnectResult {
        val current = servers.get(expected.id)?.takeIf {
            it.id > RemoteServer.SINGLE_ID && it.isSameBrowseConnection(expected)
        } ?: return BrowseReconnectResult.IdentityMismatch
        val catalog = current.catalogUrl ?: return BrowseReconnectResult.Failed(SetupFailure.WrongServer)
        val address = current.browseReconnectAddress() ?: return BrowseReconnectResult.IdentityMismatch
        val credential = credentialsFor(current.kind, username, password, apiKey, deviceToken)
        if (!current.acceptsBrowseCredentials(credential)) return BrowseReconnectResult.IdentityMismatch
        val setup = setups[current.kind] ?: return BrowseReconnectResult.Failed(SetupFailure.WrongServer)
        val result = setup.reconnect(
            address, credential, allowHttp = false, prior = PriorConnection(current.baseUrl, current.liseurDeviceId),
        )
        val found = when (result) {
            is SetupResult.Success -> result.capabilities
            is SetupResult.Failure -> {
                val failure = result.reason
                if (failure == SetupFailure.SignInRequired && current.isAnonymousBrowse) {
                    return BrowseReconnectResult.IdentityMismatch
                }
                return BrowseReconnectResult.Failed(
                    if (failure is SetupFailure.Unreachable) failure.copy(httpMayWork = false) else failure,
                )
            }
        }
        val answeredCatalog = found.catalogUrl ?: return BrowseReconnectResult.Failed(SetupFailure.WrongServer)
        if (!matchesBrowseAddress(address, found.baseUrl) || !matchesBrowseAddress(catalog, answeredCatalog) ||
            !current.matchesBrowseAccount(found, credential)
        ) {
            return BrowseReconnectResult.IdentityMismatch
        }
        return changing.withLock {
            var outcome: BrowseReconnectResult = BrowseReconnectResult.IdentityMismatch
            inTransaction {
                val latest = servers.get(expected.id)?.takeIf { it.isSameBrowseConnection(current) }
                    ?: return@inTransaction
                val replacement = latest.withBrowseSignIn(credential, found)
                if (replacement == null) {
                    outcome = BrowseReconnectResult.Failed(SetupFailure.WrongServer)
                } else {
                    servers.upsert(replacement)
                    outcome = BrowseReconnectResult.Connected
                }
            }
            if (outcome == BrowseReconnectResult.Connected) walks.forget(expected.id)
            outcome
        }
    }

    private fun credentialsFor(
        kind: ServerKind,
        username: String,
        password: String,
        apiKey: String,
        deviceToken: String,
    ): RemoteCredentials = when (kind) {
        ServerKind.CALIBRE, ServerKind.BOOKORBIT -> RemoteCredentials.Basic(username.trim(), password)
        ServerKind.KOMGA -> RemoteCredentials.ApiKey(apiKey.trim())
        ServerKind.LISEUR_SYNC -> if (deviceToken.isNotBlank()) {
            RemoteCredentials.Bearer(deviceToken.trim())
        } else {
            RemoteCredentials.Basic(username.trim(), password)
        }
        ServerKind.CUSTOM, ServerKind.WEBDAV -> if (username.isBlank() && password.isBlank()) {
            RemoteCredentials.Anonymous
        } else {
            RemoteCredentials.Basic(username.trim(), password)
        }
    }

    /**
     * Names a saved connection, or clears the name with a blank one.
     *
     * A saved list of books is read by name, and an address is not a
     * name: two shares on one NAS, or one share signed into twice, give
     * the list two lines that read the same. Only the label changes —
     * the address, the login and the books already taken from it stay
     * exactly where they were.
     */
    suspend fun rename(serverId: Long, name: String) {
        servers.setDisplayName(serverId, name.trim().ifBlank { null })
    }

    /**
     * The folders a reader can choose as a start folder, for the kinds
     * whose server can be asked.
     *
     * A kind that cannot be asked answers an empty list rather than
     * failing: the form offers the choice only where it exists, and a
     * path this returns nothing for is a path the reader typed by hand.
     */
    suspend fun folders(
        kind: ServerKind,
        address: String,
        path: String,
        username: String,
        password: String,
        allowHttp: Boolean = false,
    ): List<String> {
        val picker = pickers[kind] ?: return emptyList()
        val credentials = if (username.isBlank() && password.isBlank()) {
            RemoteCredentials.Anonymous
        } else {
            RemoteCredentials.Basic(username.trim(), password)
        }
        return picker.folders(address, path, credentials, allowHttp)
    }

    /**
     * One section of a catalog. OPDS sections are read a page at a time so the first books show
     * quickly; pass the previous listing's [BrowseListing.nextPage] as [page] to continue.
     * Other kinds are walked whole once and reused across categories until [fresh] is asked.
     */
    suspend fun listing(
        serverId: Long,
        categoryId: String? = null,
        page: String? = null,
        fresh: Boolean = false,
        requestBudget: Int = OpdsCatalogClient.MAX_REQUESTS,
    ): BrowseListing {
        val server = servers.get(serverId)?.takeIf { it.id != RemoteServer.SINGLE_ID }
            ?: return BrowseListing(complete = false)
        val credential = server.credentials ?: return BrowseListing(complete = false)
        val address = server.catalogUrl ?: return BrowseListing(complete = false)
        if (server.kind == ServerKind.CUSTOM || server.kind == ServerKind.CALIBRE) {
            val client = router.catalogFor(ServerKind.CUSTOM) as? OpdsCatalogClient
                ?: return BrowseListing(complete = false)
            val root = if (server.kind == ServerKind.CALIBRE) {
                CalibreUrl.resolve(address, "/opds")
            } else {
                address
            }
            val gutenberg = GutenbergBrowse.isRoot(server)
            if (gutenberg && categoryId != null) {
                GutenbergBrowse.listing(categoryId)?.let { return it }
                if (GutenbergBrowse.isVirtual(categoryId) && !GutenbergBrowse.isShelf(categoryId)) {
                    return BrowseListing(complete = false)
                }
            }
            val section = if (gutenberg && categoryId != null) {
                GutenbergBrowse.feedUrl(categoryId) ?: categoryId
            } else {
                categoryId ?: root
            }
            val listing = client.browseSection(
                root, credential, page ?: section, pageLimit = 1, requestBudget = requestBudget,
            )
            return if (gutenberg && categoryId == null && page == null) {
                listing.copy(categories = GutenbergBrowse.rootCategories() + listing.categories)
            } else {
                listing
            }
        }
        val client = if (server.kind == ServerKind.BOOKORBIT) {
            orbitCatalog(serverId)
        } else {
            router.catalogFor(server.kind)
        } ?: return BrowseListing(complete = false)
        if (server.kind == ServerKind.WEBDAV) {
            // A share is browsed a folder at a time, never walked whole:
            // the point of a start folder is that the rest of the disk
            // stays unread until the reader asks for it.
            val client = router.catalogFor(ServerKind.WEBDAV) as? WebdavCatalogClient
                ?: return BrowseListing(complete = false)
            val root = address.toHttpUrlOrNull() ?: return BrowseListing(complete = false)
            val folder = categoryId?.let { id ->
                runCatching { root.newBuilder().addPathSegments(id).addPathSegment("").build() }.getOrNull()
            } ?: root
            return client.browse(root, folder, credential)
        }
        val key = BrowseWalkCache.Key(
            serverId, server.addedAt, server.accountKey,
            server.apiKeyCipher ?: server.liseurTokenCipher ?: server.orbitEpoch.toString(),
        )
        val walk = walks.get(key, fresh) {
            val found = mutableListOf<RemoteBook>()
            val result = client.allBooks(address, credential) { found += it }
            val folders = if (server.kind == ServerKind.LISEUR_SYNC) {
                (client as? LiseurSyncCatalogClient)?.browseFolders(address, credential)
                    ?.associateBy(BrowseCategory::id).orEmpty()
            } else {
                emptyMap()
            }
            BrowseWalk(found.distinctBy(RemoteBook::remoteId), result.complete, folders)
        }
        val grouped = walk.books.groupBy { book -> categoryKey(server.kind, book) }
        val namedFolders = walk.folders
        val sections = grouped.keys.filterNotNull().map { key ->
            namedFolders[key] ?: BrowseCategory(
                key,
                grouped.getValue(key).first().seriesName ?: key.substringAfter(':'),
            )
        }.sortedBy { it.title.lowercase() }
        return BrowseListing(
            categories = if (categoryId == null) sections else emptyList(),
            books = if (categoryId == null) grouped[null].orEmpty() else grouped[categoryId].orEmpty(),
            complete = walk.complete,
        )
    }

    /** A complete recursive snapshot is required before offering a category-wide add. */
    suspend fun categoryBooks(serverId: Long, categoryId: String): BrowseListing {
        val server = servers.get(serverId) ?: return BrowseListing(complete = false)
        if (GutenbergBrowse.isRoot(server) && GutenbergBrowse.isVirtual(categoryId) &&
            !GutenbergBrowse.isShelf(categoryId)
        ) return BrowseListing(complete = false)
        if (server.kind != ServerKind.CUSTOM && server.kind != ServerKind.CALIBRE) {
            return listing(serverId, categoryId)
        }
        val queue = ArrayDeque(listOf(categoryId))
        val seen = mutableSetOf<String>()
        val found = linkedMapOf<String, RemoteBook>()
        var complete = true
        var spent = 0
        while (queue.isNotEmpty() && seen.size < MAX_CATEGORY_SECTIONS && spent < OpdsCatalogClient.MAX_REQUESTS) {
            val section = queue.removeFirst()
            if (!seen.add(section)) continue
            var cursor: String? = null
            var pages = 0
            do {
                val page = listing(serverId, section, cursor, requestBudget = OpdsCatalogClient.MAX_REQUESTS - spent)
                spent += page.requests
                complete = complete && page.complete
                page.books.forEach { found[it.remoteId] = it }
                page.categories.forEach { if (it.id !in seen) queue.addLast(it.id) }
                cursor = page.nextPage
            } while (cursor != null && ++pages < OpdsCatalogClient.MAX_REQUESTS && spent < OpdsCatalogClient.MAX_REQUESTS)
            if (cursor != null) complete = false
        }
        if (queue.isNotEmpty()) complete = false
        return BrowseListing(books = found.values.toList(), complete = complete)
    }

    /** Remembers [key] as the format to download from [serverId], for every book added from it. */
    suspend fun setPreferredFormat(serverId: Long, key: String) {
        if (serverId == RemoteServer.SINGLE_ID) return
        servers.setPreferredFormat(serverId, key)
    }

    internal suspend fun browserFallback(id: java.util.UUID): String? =
        downloads.awaitDownload(id)?.outputData?.getString(BookDownloadRepository.KEY_BROWSER_URL)

    suspend fun add(serverId: Long, selected: List<RemoteBook>) = changing.withLock {
        val server = servers.get(serverId)?.takeIf { it.id != RemoteServer.SINGLE_ID && it.canDownload }
            ?: return@withLock (0 to null)
        val address = server.catalogUrl ?: return@withLock (0 to null)
        val chosen = selected.filter { it.downloadHref != null }.distinctBy(RemoteBook::remoteId)
        // FORK(gjianbo/liseur): a Markdown bundle is fetched by its own worker
        // and registers itself as an `md:` shelf row, so it must not get a
        // catalog row here — that would put two cards in the library for one
        // book, and the EPUB reader on the wrong one.
        val (bundles, candidates) = chosen.partition { it.isMarkdownBundle && bundleDownload != null }
        val added = mutableListOf<com.chmouel.liseur.data.db.Book>()
        inTransaction {
            val current = servers.get(serverId)
            if (current?.addedAt != server.addedAt || current.accountKey != server.accountKey) return@inTransaction
            val held = heldRemoteIds(server, candidates.map(RemoteBook::remoteId))
            val described = LinkedHashMap<String, CatalogRead>()
            candidates.filter { it.remoteId !in held }.forEach { remote ->
                val url = bookUrl(serverId, server.kind, remote.remoteId)
                val existing = books.getByUrl(url)
                described[url] = CatalogRead(remote, existing?.linkGeneration ?: 0)
                if (existing == null) {
                    val merged = mergeCatalogEntry(
                        remote, null, url, address, System.currentTimeMillis(), server.kind,
                    )
                    val book = merged.copy(
                        browseServerId = serverId,
                        // The player can resolve recordings only through the main connection.
                        hasAudiobook = false,
                        coverUrl = merged.coverUrl?.let { browseCoverUrl(it, server) },
                    )
                    books.upsert(book)
                    added += book
                }
            }
            metadata?.storeCatalog(described)
        }
        // Queued after the transaction, so a download never holds the lock its
        // own import will need.
        // The digest goes with the request: the worker checks what arrived
        // against what the catalog said it would be, because a bundle that
        // half-arrived is still a well-formed ZIP and would import as a book
        // missing its last chapters.
        bundles.forEach {
            bundleDownload?.invoke(it.remoteId, server.accountKey, it.sha256)
        }
        val single = selected.size == 1
        val requests = added.map { downloads.enqueue(it, guardSpace = !single) }
        added.size + bundles.size to requests.singleOrNull().takeIf { single }
    }

    suspend fun remove(serverId: Long) = changing.withLock {
        if (serverId == RemoteServer.SINGLE_ID) return@withLock
        if (servers.get(serverId) == null) return@withLock
        walks.forget(serverId)
        val owned = books.fromBrowseServer(serverId)
        owned.forEach { downloads.stopWork(it) }
        var removedServer: RemoteServer? = null
        var adopted: List<Book> = emptyList()
        downloads.withBookLocks(owned.map { it.url }) {
            // A worker may have finished while cancellation was being requested.
            // Classify its row only after it has released the book lock.
            books.fromBrowseServer(serverId).filter { it.localUri == null }.forEach {
                downloads.removeDownloadLocked(it)
            }
            inTransaction {
                // Read again here: a refresh of the same account may have
                // adopted a row into the main library since [owned]. Its
                // binding is now the main connection's, and its download,
                // cancelled above all the same, has to start again.
                val stillOwned = books.fromBrowseServer(serverId)
                val removing = servers.get(serverId)
                // A second saved connection to the same account keeps the
                // downloaded books linked, so it does not offer them again.
                val heir = removing?.let { survivingSibling(it, servers.browseServers()) }
                val inherited = if (heir == null) {
                    emptySet()
                } else {
                    stillOwned.filter { it.localUri != null }.onEach {
                        books.moveToBrowseServer(it.url, heir.id, it.coverUrl?.let { url -> rescopedBrowseCoverUrl(url, heir) })
                    }.mapTo(mutableSetOf()) { it.url }
                }
                adopted = owned.map { it.url }.chunked(HELD_LOOKUP_CHUNK).flatMap { books.getByUrls(it) }
                    .filter {
                        it.browseServerId == null && it.localUri == null &&
                            it.downloadState in IN_FLIGHT
                    }
                removal.deleteByUrls(books.undownloadedFromBrowseServer(serverId).map { it.url })
                books.unlinkDownloadedFromBrowseServer(serverId)
                stillOwned.filter { it.url !in inherited }.forEach { orbitBindings.clearBook(it.url) }
                removedServer = removing
                servers.delete(serverId)
            }
        }
        adopted.forEach { downloads.enqueue(it) }
        removedServer?.takeIf { it.kind == ServerKind.BOOKORBIT }?.let {
            try {
                closeOrbit(it)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // The local removal already committed; logout is best effort.
            }
        }
    }

    private fun categoryKey(kind: ServerKind, book: RemoteBook): String? = when (kind) {
        ServerKind.LISEUR_SYNC -> book.folderId?.let { "folder:$it" }
        ServerKind.KOMGA -> (book.seriesId ?: book.seriesName)?.let { "series:$it" }
        ServerKind.BOOKORBIT -> (book.seriesId ?: book.seriesName)?.let { "series:$it" }
        ServerKind.CALIBRE, ServerKind.CUSTOM -> book.seriesName?.let { "series:$it" }
        // A share states no series: folders there are browsing, and the
        // catalog client leaves the field empty so every file stays one
        // book of its own.
        ServerKind.WEBDAV -> null
    }

    companion object {
        const val MAX_CATEGORY_SECTIONS = 200
        private const val HELD_LOOKUP_CHUNK = 500
        private val IN_FLIGHT = setOf(DownloadState.QUEUED, DownloadState.DOWNLOADING)
        fun bookUrl(serverId: Long, kind: ServerKind, remoteId: String): String =
            "browse:$serverId:${kind.urlPrefix}:$remoteId"
    }
}
