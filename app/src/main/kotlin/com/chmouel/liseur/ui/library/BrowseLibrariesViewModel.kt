package com.chmouel.liseur.ui.library

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.chmouel.liseur.container
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.opds.FreeCatalog
import com.chmouel.liseur.data.opds.GutenbergBrowse
import com.chmouel.liseur.data.remote.BrowseCatalogRepository
import com.chmouel.liseur.data.remote.BrowseCategory
import com.chmouel.liseur.data.remote.BrowseListing
import com.chmouel.liseur.data.remote.BrowseOwned
import com.chmouel.liseur.data.remote.BrowseHealth
import com.chmouel.liseur.data.remote.BrowseReconnectResult
import com.chmouel.liseur.data.remote.DownloadFormat
import com.chmouel.liseur.data.remote.DownloadFormats
import com.chmouel.liseur.data.remote.RemoteBook
import com.chmouel.liseur.data.remote.ServerKind
import com.chmouel.liseur.data.remote.SetupFailure
import java.net.URI
import java.net.URLDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BrowseLibrariesState(
    val saved: List<RemoteServer> = emptyList(),
    val savedLoaded: Boolean = false,
    val serverId: Long? = null,
    val path: List<BrowseCategory> = emptyList(),
    val listing: BrowseListing = BrowseListing(),
    val owned: Map<String, BrowseOwned> = emptyMap(),
    val selecting: Boolean = false,
    val selected: Map<String, RemoteBook> = emptyMap(),
    val detail: RemoteBook? = null,
    val pending: List<RemoteBook>? = null,
    val formOpen: Boolean = false,
    val connecting: Boolean = false,
    val connectionFailure: SetupFailure? = null,
    val reconnecting: RemoteServer? = null,
    val reconnectIdentityMismatch: Boolean = false,
    /**
     * The share that has answered, waiting for a name and a start
     * folder.
     *
     * Adding a library is two decisions: is this the server I want, and
     * what do I call it. A name typed against an address nobody has
     * answered yet is a name for nothing, and saving before the
     * sign-in would leave half a library behind on every wrong
     * password. So the form holds here between the two.
     */
    val signedIn: PendingBrowseConnection? = null,
    /** The free-catalog chooser is open; nothing in it has been contacted yet. */
    val chooserOpen: Boolean = false,
    /** The kind a freshly opened connection form starts on, when one was asked for. */
    val formKind: ServerKind? = null,
    /** The chooser was opened from the empty library rather than from this screen. */
    val chooserFromLibrary: Boolean = false,
    /** That chooser closed with nothing picked: the browser has no reason to stay open. */
    val leaveForLibrary: Boolean = false,
    /** The free catalog being probed and saved, if any. */
    val connectingPreset: FreeCatalog? = null,
    /** The free catalog whose last attempt failed, kept so the chooser can retry it. */
    val presetFailure: FreeCatalog? = null,
    /** A listing fetch is running; the previous listing stays on screen for a refresh. */
    val loading: Boolean = false,
    val loadFailed: Boolean = false,
    /** The next page of an OPDS section is being read. */
    val loadingMore: Boolean = false,
    val moreFailed: Boolean = false,
    /** An add, category snapshot or removal is running. */
    val working: Boolean = false,
    /** A pull on the saved list is checking each library, one request apiece. */
    val refreshingSaved: Boolean = false,
    /**
     * What the last pull found, by catalog id.
     *
     * Kept beside the rows rather than in them: it is this run's answer about a
     * connection, not something saved, and it is what a reader sees change when
     * they pull. Empty until they do.
     */
    val health: Map<Long, BrowseHealth> = emptyMap(),
) {
    val server: RemoteServer? get() = saved.firstOrNull { it.id == serverId }

    fun canAdd(book: RemoteBook): Boolean = canAddBrowseBook(book, owned, server?.canDownload == true)

    val addable: List<RemoteBook> get() = listing.books.filter(::canAdd)

    /** The saved connection for [preset], if the reader already has it. */
    fun savedCatalog(preset: FreeCatalog): RemoteServer? = saved.firstOrNull(preset::matches)

    /** Back has a step to undo inside the browser before it leaves it. */
    val canGoBack: Boolean
        get() = pending != null || detail != null || selecting || chooserOpen || formOpen ||
            path.isNotEmpty() || serverId != null
}

/**
 * A share that has answered, waiting for the reader to name it and say
 * where its shelf begins.
 *
 * The whole submission travels with it rather than being re-read from
 * the form at save time: the fields stay on screen, a rotation rebuilds
 * them, and saving must mean the server the reader actually signed in
 * to.
 */
data class PendingBrowseConnection(
    val kind: ServerKind,
    val address: String,
    /**
     * The address the server answered on, which is not always the one
     * typed: a share that only listens on plain HTTP after the retry
     * saves and reports the http address.
     */
    val resolvedAddress: String = address,
    val username: String,
    val password: String,
    val apiKey: String,
    val deviceToken: String,
    val allowHttp: Boolean,
)

/** One-off outcomes, told once through a snackbar. */
sealed interface BrowseEvent {
    data class Added(val count: Int) : BrowseEvent
    data object AddFailed : BrowseEvent
    data object RemoveFailed : BrowseEvent
    data object CategoryIncomplete : BrowseEvent
    data object NothingToAdd : BrowseEvent

    /** What a pull on the saved list found, for the one line it gets. */
    data class SavedChecked(val connected: Int, val needsSignIn: Int, val unreachable: Int) : BrowseEvent
}

internal fun canAddBrowseBook(book: RemoteBook, owned: Map<String, BrowseOwned>, canDownload: Boolean): Boolean =
    canDownload && book.downloadHref != null && book.remoteId !in owned

/**
 * The size of [books] when every one of them says, otherwise null. Each
 * book counts the format the catalog's [preferredFormat] will fetch, and
 * says nothing when that format omits its length.
 */
internal fun browseKnownSize(books: Collection<RemoteBook>, preferredFormat: String? = null): Long? =
    books.map { DownloadFormats.sizeOf(DownloadFormats.pick(it.formats, preferredFormat), it.sizeBytes) }
        .takeIf { sizes -> sizes.isNotEmpty() && sizes.all { it != null } }
        ?.sumOf { it ?: 0L }

/**
 * A short name for a saved catalog: its host, plus its path and query
 * when it has them. A query can pick which catalog an OPDS root serves,
 * so two saved at one path differ only there.
 */
internal fun browseCatalogName(baseUrl: String): String {
    val uri = runCatching { URI(baseUrl.trim()) }.getOrNull()
    val host = uri?.host?.removePrefix("www.")
        ?: return baseUrl.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
    val port = uri.port.takeIf { it != -1 }?.let { ":$it" }.orEmpty()
    val path = uri.rawPath.orEmpty().trimEnd('/')
    val query = uri.rawQuery?.let(::shownQuery)?.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
    return host + port + path + query
}

private val CREDENTIAL_PARAM = Regex("key|token|pass|secret|auth|sig|session", RegexOption.IGNORE_CASE)

/** The query as shown on screen, with the value of anything that looks like a credential hidden. */
private fun shownQuery(raw: String): String = raw.split('&').filter { it.isNotEmpty() }.joinToString("&") { part ->
    val name = part.substringBefore('=')
    val decoded = runCatching { URLDecoder.decode(name, Charsets.UTF_8.name()) }.getOrDefault(name)
    if ('=' in part && CREDENTIAL_PARAM.containsMatchIn(decoded)) "$name=…" else part
}

internal fun BrowseListing.append(page: BrowseListing): BrowseListing = BrowseListing(
    categories = categories + page.categories,
    books = books + page.books,
    complete = complete && page.complete,
    nextPage = page.nextPage,
).unique()

/** The grid keys every entry by its id; a repeated one would crash it. */
internal fun BrowseListing.unique(): BrowseListing = copy(
    categories = categories.distinctBy { it.id },
    books = books.distinctBy { it.remoteId },
)

class BrowseLibrariesViewModel(
    private val catalogs: BrowseCatalogRepository,
    private val beginConnection: () -> () -> Unit = { {} },
) : ViewModel() {
    private val _state = MutableStateFlow(BrowseLibrariesState())
    val state = _state.asStateFlow()

    private val _events = Channel<BrowseEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private var loadJob: Job? = null
    private var moreJob: Job? = null
    private var listingGeneration = 0L
    private val pagesAsked = mutableSetOf<String>()
    private var ownedJob: Job? = null
    private var categoryJob: Job? = null
    private var categoryGeneration = 0L
    private var connectJob: Job? = null
    private var connectionGeneration = 0L
    private var presetJob: Job? = null
    private var savedCheckJob: Job? = null
    private val browserFallbackJobs = mutableSetOf<Job>()
    private var browserFallbackGeneration = 0
    private var presetGeneration = 0L
    /** Completed by the first emission of the saved list, so a preset is matched against it. */
    private val savedReady = CompletableDeferred<Unit>()

    private fun abandonConnection() {
        connectionGeneration++
        connectJob?.cancel()
        connectJob = null
        _state.update { it.copy(connecting = false) }
    }

    private fun abandonPreset() {
        presetGeneration++
        presetJob?.cancel()
        presetJob = null
        _state.update { it.copy(connectingPreset = null) }
    }

    private fun abandonCategory() {
        categoryGeneration++
        if (categoryJob?.isActive == true) {
            categoryJob?.cancel()
            _state.update { it.copy(working = false) }
        }
        categoryJob = null
    }

    init {
        viewModelScope.launch {
            catalogs.saved.collect { saved ->
                _state.update { it.copy(saved = saved, savedLoaded = true) }
                savedReady.complete(Unit)
            }
        }
    }

    /**
     * Opens the connection form, optionally already on [kind].
     *
     * A shortcut that names a kind is the difference between "connect
     * something" and "connect my share": the picker is a list of six,
     * and a reader who pressed a WebDAV button has already answered it.
     */
    fun openForm(kind: ServerKind? = null) {
        // A form opened fresh never inherits a sign-in: the address it
        // would be about belongs to a screen the reader has left.
        abandonConnection()
        _state.update {
            it.copy(
                formOpen = true, formKind = kind, connectionFailure = null, signedIn = null,
                reconnecting = null, reconnectIdentityMismatch = false,
            )
        }
    }

    fun openReconnect(id: Long) {
        val current = _state.value
        if (id <= RemoteServer.SINGLE_ID || current.formOpen || current.connecting || current.working) return
        val server = current.saved.firstOrNull { it.id == id } ?: return
        abandonConnection()
        _state.update {
            it.copy(
                formOpen = true, formKind = server.kind, connectionFailure = null, signedIn = null,
                reconnecting = server, reconnectIdentityMismatch = false,
            )
        }
    }

    /**
     * Closes the form, unless a request is already on its way.
     *
     * A save that has been sent cannot be called back: cancelling it
     * while the write is in flight leaves the reader with either a
     * library they did not see being added or a request they never learn
     * the answer to. So the form stays put and says it is busy.
     */
    fun closeForm() {
        if (_state.value.connecting) return
        abandonConnection()
        _state.update {
            it.copy(
                formOpen = false, connectionFailure = null, signedIn = null,
                reconnecting = null, reconnectIdentityMismatch = false,
            )
        }
    }

    fun reconnect(username: String, password: String, apiKey: String, deviceToken: String) {
        val current = _state.value
        val server = current.reconnecting ?: return
        if (current.connecting) return
        val generation = connectionGeneration
        _state.update { it.copy(connecting = true, connectionFailure = null, reconnectIdentityMismatch = false) }
        connectJob = viewModelScope.launch {
            val result = runCatching { catalogs.reconnect(server, username, password, apiKey, deviceToken) }
                .getOrElse { error ->
                    if (error is CancellationException || error !is Exception) throw error
                    Log.e(TAG, "Could not update saved catalog ${server.id}: ${error.javaClass.simpleName}")
                    BrowseReconnectResult.Failed(SetupFailure.Unreachable("", httpMayWork = false))
                }
            if (generation != connectionGeneration) return@launch
            when (result) {
                BrowseReconnectResult.Connected -> {
                    _state.update {
                        // The sign-in just succeeded, so the last check's
                        // "needs a sign-in" is no longer true of this row.
                        it.copy(
                            formOpen = false, connecting = false, formKind = null, reconnecting = null,
                            health = it.health - server.id,
                        )
                    }
                    if (_state.value.serverId == server.id) reload()
                }
                BrowseReconnectResult.IdentityMismatch ->
                    _state.update { it.copy(connecting = false, reconnectIdentityMismatch = true) }
                is BrowseReconnectResult.Failed ->
                    _state.update { it.copy(connecting = false, connectionFailure = result.failure) }
            }
        }
    }

    /**
     * Phase one of adding a library: ask the server whether these
     * credentials work. Nothing is saved, and nothing is named.
     *
     * A name typed against an address that never answered is a name for
     * nothing, and a row saved before the sign-in leaves half a library
     * behind on every wrong password. So this either lands in
     * [BrowseLibrariesState.signedIn] or reports why it did not.
     */
    fun signIn(
        kind: ServerKind,
        address: String,
        username: String,
        password: String,
        apiKey: String,
        deviceToken: String,
        allowHttp: Boolean,
    ) {
        if (_state.value.connecting || _state.value.reconnecting != null) return
        val generation = connectionGeneration
        _state.update { it.copy(connecting = true, connectionFailure = null) }
        connectJob = viewModelScope.launch {
            try {
                val result = catalogs.probe(kind, address, username, password, apiKey, deviceToken, allowHttp)
                if (generation != connectionGeneration) return@launch
                val answered = result.capabilities
                if (answered != null) {
                    _state.update {
                        it.copy(
                            connecting = false,
                            connectionFailure = null,
                            signedIn = PendingBrowseConnection(
                                kind = kind,
                                address = address,
                                resolvedAddress = answered.baseUrl,
                                username = username,
                                password = password,
                                apiKey = apiKey,
                                // A liseur-sync sign-in is not a read: the
                                // server mints a device token, and minting
                                // a second one at save time would leave an
                                // orphan registration behind. The token the
                                // probe already got is the one to save with.
                                deviceToken = answered.liseurToken ?: deviceToken,
                                allowHttp = allowHttp,
                            ),
                        )
                    }
                } else {
                    _state.update { it.copy(connecting = false, connectionFailure = result.failure) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation != connectionGeneration) return@launch
                Log.e(TAG, "Could not reach catalog", error)
                _state.update {
                    it.copy(
                        connecting = false,
                        connectionFailure = SetupFailure.Unreachable(error.message.orEmpty(), httpMayWork = false),
                    )
                }
            }
        }
    }

    /**
     * Phase one, undone: back to the address and the password.
     *
     * The screen drops the name and the start folder with it. Both
     * describe the share that was signed in to, and a name or a folder
     * carried across to a different server would be a library called
     * one thing pointing at another.
     */
    fun signOut() {
        abandonConnection()
        _state.update { it.copy(signedIn = null, connectionFailure = null) }
    }

    /**
     * Phase two: name the share, say where its shelf begins, and save.
     *
     * The server is asked once more, at the chosen folder — a folder
     * that moved since the sign-in refuses the save instead of
     * producing a library pointing at nothing — and only then does a
     * row exist.
     */
    fun save(displayName: String, startPath: String) {
        val pending = _state.value.signedIn ?: return
        if (_state.value.connecting) return
        val generation = connectionGeneration
        val reportConnection = beginConnection()
        _state.update { it.copy(connecting = true, connectionFailure = null) }
        connectJob = viewModelScope.launch {
            try {
                val result = catalogs.connect(
                    pending.kind,
                    // The address that answered, not the one typed: a share
                    // reached over plain HTTP after the retry must be saved
                    // as the address that worked.
                    pending.resolvedAddress,
                    pending.username,
                    pending.password,
                    pending.apiKey,
                    pending.deviceToken,
                    pending.allowHttp,
                    startPath,
                    displayName,
                )
                if (generation != connectionGeneration) return@launch
                if (result.id != null) {
                    runCatching { reportConnection() }
                    // Back to the shelf list, not into the new library:
                    // adding a source and picking a book from it are two
                    // decisions, and the second one is the reader's to
                    // make with the whole list in front of them.
                    _state.update {
                        it.copy(formOpen = false, connecting = false, formKind = null, signedIn = null)
                    }
                } else {
                    _state.update { it.copy(connecting = false, connectionFailure = result.failure) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation != connectionGeneration) return@launch
                Log.e(TAG, "Could not save catalog", error)
                _state.update {
                    it.copy(
                        connecting = false,
                        connectionFailure = SetupFailure.Unreachable(error.message.orEmpty(), httpMayWork = false),
                    )
                }
            }
        }
    }

    /**
     * Opens the free-catalog chooser. Nothing is contacted until a preset is picked.
     *
     * [fromLibrary] records that an empty library opened it, because closing
     * it without picking anything has no screen to come back to. The answer
     * belongs here rather than in the screen: it survives a rotation, and
     * the screen then reads it instead of guessing from a state it may have
     * caught one frame too early.
     */
    fun openFreeCatalogs(fromLibrary: Boolean = false) {
        if (_state.value.chooserOpen) return
        abandonPreset()
        _state.update {
            it.copy(chooserOpen = true, chooserFromLibrary = fromLibrary, presetFailure = null)
        }
    }

    fun closeChooser() {
        abandonPreset()
        _state.update {
            it.copy(
                chooserOpen = false,
                presetFailure = null,
                leaveForLibrary = it.chooserFromLibrary,
                chooserFromLibrary = false,
            )
        }
    }

    /** The screen has left the browser for the library; the request is spent. */
    fun leaveForLibraryHandled() {
        _state.update { it.copy(leaveForLibrary = false) }
    }

    /**
     * Opens [preset]: the saved connection when there is one, otherwise
     * a new anonymous Custom connection probed from its address.
     */
    fun connectPreset(preset: FreeCatalog) {
        val current = _state.value
        // A tap that lands as the sheet closes, or a second tap while
        // the first probe runs, must not start a connection.
        if (!current.chooserOpen || current.connectingPreset != null) return
        current.savedCatalog(preset)?.let { existing ->
            leaveChooserFor(existing.id)
            return
        }
        val generation = presetGeneration
        val reportConnection = beginConnection()
        _state.update { it.copy(connectingPreset = preset, presetFailure = null) }
        presetJob = viewModelScope.launch {
            // The saved list comes from the database. Matching before it
            // has landed would save a second copy of a catalog the
            // reader already has.
            savedReady.await()
            if (generation != presetGeneration) return@launch
            _state.value.savedCatalog(preset)?.let { existing ->
                leaveChooserFor(existing.id)
                return@launch
            }
            val id = try {
                catalogs.connect(ServerKind.CUSTOM, preset.address, "", "", "", "", false).id
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Could not save a free catalog", error)
                null
            }
            if (generation != presetGeneration) return@launch
            if (id != null) {
                runCatching { reportConnection() }
                leaveChooserFor(id)
            } else {
                _state.update { it.copy(connectingPreset = null, presetFailure = preset) }
            }
        }
    }

    /**
     * Opens a free catalog, closing whatever opened the chooser.
     *
     * A chooser opened from the connection form must not leave the form
     * behind it: the screen draws the form first, and the reader would
     * arrive at a catalog they could not see.
     */
    private fun leaveChooserFor(serverId: Long) {
        abandonPreset()
        _state.update {
            it.copy(
                chooserOpen = false,
                chooserFromLibrary = false,
                presetFailure = null,
                formOpen = false,
                connectionFailure = null,
                reconnecting = null,
                reconnectIdentityMismatch = false,
            )
        }
        openServer(serverId)
    }

    fun openServer(id: Long) {
        clearBrowserFallback()
        abandonCategory()
        _state.update {
            it.copy(
                serverId = id,
                path = emptyList(),
                listing = BrowseListing(),
                owned = emptyMap(),
                selecting = false,
                selected = emptyMap(),
                detail = null,
                pending = null,
            )
        }
        ownedJob?.cancel()
        ownedJob = viewModelScope.launch {
            catalogs.observeOwned(id).collect { owned ->
                _state.update { current ->
                    if (current.serverId != id) return@update current
                    current.copy(
                        owned = owned,
                        selected = current.selected.filterKeys { it !in owned },
                    )
                }
            }
        }
        load(keep = false, fresh = true)
    }

    fun openCategory(category: BrowseCategory) {
        // A catalog that lists a folder inside itself — a server
        // answering with a differently encoded `href` does — would
        // otherwise be enterable for ever, one level deeper at a time
        // with the same folder on screen and nothing else in it. The
        // client guards its own listing; this is the second lock, for
        // any future source that gets the same shape wrong.
        if (_state.value.path.any { it.id == category.id }) return
        abandonCategory()
        _state.update { it.copy(path = it.path + category, selecting = false, selected = emptyMap(), pending = null) }
        load(keep = false)
    }

    /** Jumps back to [depth] categories deep; 0 is the catalog's top. */
    fun openPath(depth: Int) {
        if (depth >= _state.value.path.size) return
        abandonCategory()
        _state.update { it.copy(path = it.path.take(depth), selecting = false, selected = emptyMap(), pending = null) }
        load(keep = false)
    }

    private val _browserFallbacks = MutableStateFlow<List<String>>(emptyList())
    val browserFallbacks = _browserFallbacks.asStateFlow()

    fun dismissBrowserFallback() {
        _browserFallbacks.update { it.drop(1) }
    }

    private fun clearBrowserFallback() {
        browserFallbackGeneration++
        browserFallbackJobs.forEach { it.cancel() }
        browserFallbackJobs.clear()
        _browserFallbacks.value = emptyList()
    }

    /** Leaving the browser: a catalog still being connected to is dropped. */
    fun leave() {
        clearBrowserFallback()
        abandonConnection()
        abandonPreset()
        savedCheckJob?.cancel()
        savedCheckJob = null
        _state.update { it.copy(refreshingSaved = false) }
        _state.update {
            it.copy(
                chooserOpen = false,
                chooserFromLibrary = false,
                leaveForLibrary = false,
                // A screen that has been left must not come back holding a
                // sign-in: the password would sit in memory, and the form
                // would open in a phase about a server nobody is asking
                // about any more.
                formOpen = false,
                signedIn = null,
                reconnecting = null,
                reconnectIdentityMismatch = false,
            )
        }
    }

    fun back(): Boolean {
        val current = _state.value
        when {
            current.chooserOpen -> closeChooser()
            current.pending != null -> _state.update { it.copy(pending = null) }
            current.detail != null -> _state.update { it.copy(detail = null) }
            current.selecting -> clearSelection()
            current.formOpen -> closeForm()
            current.path.isNotEmpty() -> openPath(current.path.size - 1)
            current.serverId != null -> closeServer()
            else -> {
                abandonConnection()
                return false
            }
        }
        return true
    }

    private fun closeServer() {
        clearBrowserFallback()
        abandonCategory()
        listingGeneration++
        loadJob?.cancel()
        moreJob?.cancel()
        ownedJob?.cancel()
        _state.update {
            it.copy(
                serverId = null,
                path = emptyList(),
                listing = BrowseListing(),
                owned = emptyMap(),
                selecting = false,
                selected = emptyMap(),
                pending = null,
                loading = false,
                loadFailed = false,
                loadingMore = false,
                moreFailed = false,
            )
        }
    }

    fun reload() = load(keep = true, fresh = true)

    /**
     * The pull on the list of saved libraries: ask each one whether it still
     * answers, and say what the answers were.
     *
     * The rows themselves come from the database and cannot go stale, so a
     * pull that only re-read them would do visibly nothing — which is exactly
     * what a reader who pulled was complaining about. What can change is
     * whether a server is reachable and whether it still accepts the password
     * on file, so that is what is asked, one small request per library, and
     * the cards say the answer.
     *
     * Sequential on purpose: ten libraries is ten requests, and a NAS that is
     * asleep should be one slow answer rather than ten at once.
     */
    fun refreshSaved() {
        val current = _state.value
        if (current.refreshingSaved || !current.savedLoaded) return
        savedCheckJob?.cancel()
        savedCheckJob = viewModelScope.launch {
            _state.update { it.copy(refreshingSaved = true, health = emptyMap()) }
            var connected = 0
            var needsSignIn = 0
            var unreachable = 0
            try {
                // The free catalogs are the shortcut above the list, not cards
                // in it; checking them would spend a request nobody can see
                // the answer to.
                for (server in _state.value.saved.filterNot { FreeCatalog.of(it) != null }) {
                    val health = try {
                        catalogs.health(server)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(TAG, "Could not check saved catalog ${server.id}: ${error.javaClass.simpleName}")
                        BrowseHealth.UNREACHABLE
                    }
                    when (health) {
                        BrowseHealth.CONNECTED -> connected++
                        BrowseHealth.SIGN_IN_REQUIRED -> needsSignIn++
                        BrowseHealth.UNREACHABLE -> unreachable++
                    }
                    _state.update { it.copy(health = it.health + (server.id to health)) }
                }
            } finally {
                _state.update { it.copy(refreshingSaved = false) }
            }
            // Nothing saved is nothing to report: a snackbar counting zero
            // libraries would be the loudest thing on an empty screen.
            if (connected + needsSignIn + unreachable > 0) {
                _events.trySend(BrowseEvent.SavedChecked(connected, needsSignIn, unreachable))
            }
        }
    }

    private fun load(keep: Boolean, fresh: Boolean = false) {
        val serverId = _state.value.serverId ?: return
        val categoryId = _state.value.path.lastOrNull()?.id
        val generation = ++listingGeneration
        loadJob?.cancel()
        moreJob?.cancel()
        pagesAsked.clear()
        _state.update {
            it.copy(
                loading = true,
                loadFailed = false,
                loadingMore = false,
                moreFailed = false,
                listing = if (keep) it.listing else BrowseListing(),
            )
        }
        loadJob = viewModelScope.launch {
            val listing = try {
                catalogs.listing(serverId, categoryId, fresh = fresh)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Could not load catalog listing", error)
                null
            }
            _state.update { current ->
                if (generation != listingGeneration || current.serverId != serverId ||
                    current.path.lastOrNull()?.id != categoryId
                ) {
                    current
                } else if (listing == null) {
                    current.copy(loading = false, loadFailed = true)
                } else {
                    current.copy(loading = false, listing = listing.unique())
                }
            }
        }
    }

    /** Reads the next page of the open section, once per page. */
    fun loadMore() {
        val current = _state.value
        val serverId = current.serverId ?: return
        val next = current.listing.nextPage ?: return
        if (current.loading || current.loadingMore || !pagesAsked.add(next)) return
        val categoryId = current.path.lastOrNull()?.id
        val generation = listingGeneration
        _state.update { it.copy(loadingMore = true, moreFailed = false) }
        moreJob = viewModelScope.launch {
            val page = try {
                catalogs.listing(serverId, categoryId, next)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Could not load the next catalog page", error)
                null
            }
            if (page == null && generation == listingGeneration) pagesAsked.remove(next)
            _state.update { current ->
                if (generation != listingGeneration || current.serverId != serverId ||
                    current.path.lastOrNull()?.id != categoryId ||
                    current.listing.nextPage != next
                ) {
                    current
                } else if (page == null) {
                    current.copy(loadingMore = false, moreFailed = true)
                } else {
                    current.copy(loadingMore = false, listing = current.listing.append(page))
                }
            }
        }
    }

    fun retryMore() {
        _state.update { it.copy(moreFailed = false) }
        loadMore()
    }

    fun showDetail(book: RemoteBook) = _state.update { it.copy(detail = book) }

    fun dismissDetail() = _state.update { it.copy(detail = null) }

    fun chooseFormat(format: DownloadFormat) {
        val serverId = _state.value.serverId ?: return
        viewModelScope.launch { catalogs.setPreferredFormat(serverId, format.key) }
    }

    fun startSelection(book: RemoteBook) = _state.update { current ->
        if (!current.canAdd(book)) return@update current
        current.copy(selecting = true, detail = null, selected = current.selected + (book.remoteId to book))
    }

    fun toggle(book: RemoteBook) = _state.update { current ->
        if (!current.canAdd(book)) return@update current
        val selected = if (book.remoteId in current.selected) {
            current.selected - book.remoteId
        } else {
            current.selected + (book.remoteId to book)
        }
        current.copy(selected = selected, selecting = selected.isNotEmpty())
    }

    /** Selects every book that can be added here, or clears the selection when all already are. */
    fun selectAll() = _state.update { current ->
        val addable = current.addable
        if (addable.isNotEmpty() && addable.all { it.remoteId in current.selected }) {
            current.copy(selected = emptyMap(), selecting = false)
        } else {
            current.copy(selected = addable.associateBy { it.remoteId }, selecting = addable.isNotEmpty())
        }
    }

    fun clearSelection() = _state.update { it.copy(selecting = false, selected = emptyMap()) }

    fun prepareSelected() {
        val current = _state.value
        val pending = current.selected.values.filter(current::canAdd)
        if (pending.isNotEmpty()) _state.update { it.copy(pending = pending) }
    }

    /** One book from the detail sheet: the sheet already showed what it costs, so no second question. */
    fun addNow(book: RemoteBook) {
        if (!_state.value.canAdd(book)) return
        _state.update { it.copy(detail = null) }
        add(listOf(book))
    }

    fun prepareCategory() {
        val current = _state.value
        val serverId = current.serverId ?: return
        val categoryId = current.path.lastOrNull()?.id ?: return
        if (current.server?.let(GutenbergBrowse::isRoot) == true &&
            GutenbergBrowse.isVirtual(categoryId) && !GutenbergBrowse.isShelf(categoryId)
        ) return
        if (current.working) return
        val generation = categoryGeneration
        _state.update { it.copy(working = true) }
        categoryJob = viewModelScope.launch {
            try {
                val snapshot = catalogs.categoryBooks(serverId, categoryId)
                if (generation != categoryGeneration || _state.value.serverId != serverId ||
                    _state.value.path.lastOrNull()?.id != categoryId
                ) return@launch
                val owned = _state.value.owned
                val canDownload = _state.value.server?.canDownload == true
                val pending = snapshot.books.filter { canAddBrowseBook(it, owned, canDownload) }
                _state.update {
                    it.copy(working = false, pending = pending.takeIf { books -> snapshot.complete && books.isNotEmpty() })
                }
                when {
                    !snapshot.complete -> _events.send(BrowseEvent.CategoryIncomplete)
                    pending.isEmpty() -> _events.send(BrowseEvent.NothingToAdd)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation != categoryGeneration) return@launch
                Log.w(TAG, "Could not read category", error)
                _state.update { it.copy(working = false) }
                _events.send(BrowseEvent.CategoryIncomplete)
            }
        }
    }

    fun dismissPending() = _state.update { it.copy(pending = null) }

    fun confirmAdd() {
        val pending = _state.value.pending ?: return
        _state.update { it.copy(pending = null) }
        add(pending)
    }

    private fun add(books: List<RemoteBook>) {
        val serverId = _state.value.serverId ?: return
        val generation = browserFallbackGeneration
        val path = _state.value.path
        _state.update { it.copy(working = true) }
        viewModelScope.launch {
            try {
                val (count, singleDownload) = catalogs.add(serverId, books)
                // The reader may have moved on while the add ran; a
                // selection made somewhere else is not this add's to clear.
                _state.update {
                    if (it.serverId == serverId && it.path == path) {
                        it.copy(working = false, selecting = false, selected = emptyMap())
                    } else {
                        it.copy(working = false)
                    }
                }
                _events.send(if (count > 0) BrowseEvent.Added(count) else BrowseEvent.NothingToAdd)
                if (singleDownload != null && generation == browserFallbackGeneration) {
                    browserFallbackJobs.removeAll { it.isCompleted }
                    browserFallbackJobs += viewModelScope.launch {
                        catalogs.browserFallback(singleDownload)?.let { url ->
                            _browserFallbacks.update { it + url }
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Could not add books", error)
                _state.update { it.copy(working = false) }
                _events.send(BrowseEvent.AddFailed)
            }
        }
    }

    fun remove(id: Long) {
        if (_state.value.working) return
        _state.update { it.copy(working = true) }
        viewModelScope.launch {
            try {
                catalogs.remove(id)
                if (_state.value.serverId == id) closeServer()
                _state.update { it.copy(working = false) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Could not remove saved catalog", error)
                _state.update { it.copy(working = false) }
                _events.send(BrowseEvent.RemoveFailed)
            }
        }
    }

    /**
     * Gives a saved connection the reader's own name.
     *
     * The list follows the database, so the new name is on screen as
     * soon as the write lands; a blank name puts the address back.
     */
    fun rename(id: Long, name: String) {
        viewModelScope.launch {
            runCatching { catalogs.rename(id, name) }
                .onFailure { Log.e(TAG, "Could not rename saved catalog", it) }
        }
    }

    /**
     * The folders inside [path] of the share being connected, for the
     * start-folder picker.
     *
     * Read with the form's own address and credentials rather than a
     * saved account's, because the connection has not been saved yet:
     * the picker is part of filling the form in, and a reader who has
     * typed the address and password is already able to read it.
     */
    suspend fun folders(path: String): Result<List<String>> {
        // Read from the sign-in rather than from the form: the password
        // is typed into a field that a rotation does not keep, and the
        // sign-in is the copy that was accepted by the server. Its
        // allowHttp comes along for the same reason — a reader who took
        // the plain-HTTP retry must not have the folder list fail on an
        // https address that never answered.
        val pending = _state.value.signedIn ?: return Result.failure(IllegalStateException("Not signed in"))
        return try {
            Result.success(
                catalogs.folders(
                    pending.kind,
                    pending.resolvedAddress,
                    path,
                    pending.username,
                    pending.password,
                    allowHttp = pending.allowHttp,
                ),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    companion object {
        private const val TAG = "BrowseLibraries"

        val Factory = viewModelFactory {
            initializer {
                val container = checkNotNull(this[APPLICATION_KEY]).container
                BrowseLibrariesViewModel(container.browseCatalog) {
                    val capture = container.usageReporting.beginSession()
                    val report: () -> Unit = { capture(com.chmouel.liseur.insights.UsageEvent.LIBRARY_CONNECTED) }
                    report
                }
            }
        }
    }
}
