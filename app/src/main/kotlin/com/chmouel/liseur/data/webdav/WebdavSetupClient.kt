package com.chmouel.liseur.data.webdav

import com.chmouel.liseur.data.remote.FolderPicker
import com.chmouel.liseur.data.remote.RemoteCredentials
import com.chmouel.liseur.data.remote.RemoteHttpFailure
import com.chmouel.liseur.data.remote.RemoteUrl
import com.chmouel.liseur.data.remote.ServerCapabilities
import com.chmouel.liseur.data.remote.ServerSetup
import com.chmouel.liseur.data.remote.SetupFailure
import com.chmouel.liseur.data.remote.SetupResult
import com.chmouel.liseur.data.remote.StartDirectory
import com.chmouel.liseur.data.remote.SyncFailure
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Checks that an address answers WebDAV, and saves the spelling that did.
 *
 * The check is a `PROPFIND` at depth 0, which is the smallest question
 * that can only be answered by a DAV endpoint: an ordinary web server
 * answers 405, a login page answers 200 with HTML and fails the parse, a
 * wrong password answers 401. Nothing is asked of a server beyond that,
 * because WebDAV publishes no capabilities to ask about — which file
 * types and how many there are comes out of the first walk.
 *
 * A reader may also name a folder to start in, and that folder is what
 * gets probed. Starting at the share root and letting the app walk is
 * wrong for the case this exists for: a share whose root holds films,
 * photos and a backup beside the books would be listed at the reader on
 * every visit.
 */
class WebdavSetupClient(private val webdav: WebdavClient = WebdavClient.shared()) :
    ServerSetup, StartDirectory, FolderPicker {

    private val picker by lazy { WebdavFolderPicker(webdav) }

    override suspend fun folders(
        address: String,
        path: String,
        credentials: RemoteCredentials,
        allowHttp: Boolean,
    ): List<String> = picker.folders(address, path, credentials, allowHttp)

    override suspend fun connect(
        rawUrl: String,
        credentials: RemoteCredentials,
        allowHttp: Boolean,
    ): SetupResult = connectAt(rawUrl, "", credentials, allowHttp)

    override suspend fun connectAt(
        rawUrl: String,
        startPath: String,
        credentials: RemoteCredentials,
        allowHttp: Boolean,
    ): SetupResult = withContext(Dispatchers.IO) {
        // Kept as typed apart from the scheme and a trailing slash: a DAV
        // root is often `/dav` or `/remote.php/dav/files/<user>`, and a
        // normaliser that ate the path would talk to the web UI instead.
        val root = RemoteUrl.normaliseBase(rawUrl, keepTrailingSlash = true)
            ?: return@withContext SetupResult.Failure(SetupFailure.WrongServer)
        val folder = startFolder(root, startPath)
            ?: return@withContext SetupResult.Failure(SetupFailure.FolderMissing)

        when (val probed = probe(root, folder, credentials, startPath.isNotBlank())) {
            is Probe.Ok -> SetupResult.Success(probed.capabilities)
            is Probe.Failed -> {
                val worthRetrying = probed.reason is SetupFailure.Unreachable && root.isHttps()
                when {
                    !worthRetrying -> SetupResult.Failure(probed.reason)
                    !allowHttp -> SetupResult.Failure(
                        SetupFailure.Unreachable(probed.reason.message, httpMayWork = true),
                    )
                    else -> when (val retried = probe(RemoteUrl.withHttp(root), folder.asHttp(), credentials, startPath.isNotBlank())) {
                        is Probe.Ok -> SetupResult.Success(retried.capabilities)
                        is Probe.Failed -> SetupResult.Failure(probed.reason)
                    }
                }
            }
        }
    }

    private fun probe(
        root: String,
        folder: HttpUrl,
        credentials: RemoteCredentials,
        namedFolder: Boolean,
    ): Probe = try {
        val entries = webdav.probe(folder, credentials)
        if (entries.isEmpty()) {
            Probe.Failed(SetupFailure.WrongServer)
        } else {
            Probe.Ok(
                ServerCapabilities(
                    // The share is the account; the folder is only where
                    // its shelf begins, so a reader who moves the start
                    // folder keeps their library rather than arriving as
                    // somebody else.
                    baseUrl = root,
                    canDownload = true,
                    accountId = null,
                    displayName = folder.host,
                    catalogUrl = folder.toString(),
                ),
            )
        }
    } catch (error: RemoteHttpFailure) {
        Probe.Failed(error.reason.setupFailure(credentials, namedFolder))
    } catch (error: IOException) {
        Probe.Failed(SetupFailure.Unreachable(error.message ?: "No answer", httpMayWork = root.isHttps()))
    }

    /** The folder the shelf starts in; see [startFolderUrl]. */
    internal fun startFolder(root: String, startPath: String): HttpUrl? = startFolderUrl(root, startPath)

    /** The same folder over plain HTTP, for the retry the reader allowed. */
    private fun HttpUrl.asHttp(): HttpUrl = newBuilder().scheme("http").build()

    private sealed interface Probe {
        data class Ok(val capabilities: ServerCapabilities) : Probe
        data class Failed(val reason: SetupFailure) : Probe
    }

    private fun SyncFailure.setupFailure(credentials: RemoteCredentials, namedFolder: Boolean): SetupFailure =
        when (this) {
            // Anonymous is "the reader left both fields empty", so blaming a
            // username they never gave would send them looking for a mistake
            // they did not make.
            SyncFailure.Unauthorised, SyncFailure.Forbidden ->
                if (credentials is RemoteCredentials.Anonymous) SetupFailure.SignInRequired else SetupFailure.BadCredentials
            SyncFailure.InsecureTransport -> SetupFailure.InsecureTransport
            // 404 on a folder the reader named is that folder; on the
            // address they typed it is the address.
            SyncFailure.NotFound -> if (namedFolder) SetupFailure.FolderMissing else SetupFailure.WrongServer
            SyncFailure.Malformed -> SetupFailure.WrongServer
            else -> SetupFailure.Unreachable("The server did not answer as WebDAV", httpMayWork = false)
        }

    private fun String.isHttps() = startsWith("https://", ignoreCase = true)
}
