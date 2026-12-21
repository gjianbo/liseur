package com.chmouel.liseur.ui.library

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.ConfigurationCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.chmouel.liseur.R
import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.opds.FreeCatalog
import com.chmouel.liseur.data.opds.GutenbergBrowse
import com.chmouel.liseur.data.remote.BrowseCategory
import java.util.Locale
import com.chmouel.liseur.data.remote.BrowseHealth
import com.chmouel.liseur.data.remote.BrowseOwned
import com.chmouel.liseur.data.remote.BrowseOwnedState
import com.chmouel.liseur.data.remote.browseCoverUrl
import com.chmouel.liseur.data.remote.canEnterBrowseLogin
import com.chmouel.liseur.data.remote.canEnterBrowseToken
import com.chmouel.liseur.data.remote.DownloadFormats
import com.chmouel.liseur.data.remote.isAnonymousBrowse
import com.chmouel.liseur.data.remote.RemoteBook
import com.chmouel.liseur.data.remote.RemoteUrl
import com.chmouel.liseur.data.remote.ServerKind
import com.chmouel.liseur.domain.displayTitle
import com.chmouel.liseur.ui.BusyIndicator
import com.chmouel.liseur.ui.LiseurModalBottomSheet
import com.chmouel.liseur.ui.Segment
import com.chmouel.liseur.ui.SegmentedChoiceRow
import com.chmouel.liseur.ui.coverMinSize
import com.chmouel.liseur.ui.settings.AccountError
import com.chmouel.liseur.ui.settings.LiseurSyncSignIn
import com.chmouel.liseur.ui.settings.Notice
import com.chmouel.liseur.ui.settings.NoticeTone
import com.chmouel.liseur.ui.settings.ServerKindLogo
import com.chmouel.liseur.ui.settings.ServerKindRow
import com.chmouel.liseur.ui.settings.ServerKindSheet
import com.chmouel.liseur.ui.settings.homeUrl
import com.chmouel.liseur.ui.settings.labelRes
import com.chmouel.liseur.ui.settings.linkRes
import com.chmouel.liseur.ui.settings.messageRes
import com.chmouel.liseur.ui.settings.toUiError
import com.chmouel.liseur.ui.windowWidth
import com.chmouel.liseur.ui.withoutBottom

@Composable
fun BrowseLibrariesRoute(
    onExit: () -> Unit,
    openFreeCatalogs: Boolean = false,
    onFreeCatalogsOpened: () -> Unit = {},
    model: BrowseLibrariesViewModel = viewModel(factory = BrowseLibrariesViewModel.Factory),
) {
    val state by model.state.collectAsStateWithLifecycle()
    // The empty library's card opens the chooser over this screen.
    LaunchedEffect(openFreeCatalogs) {
        if (openFreeCatalogs) {
            model.openFreeCatalogs(fromLibrary = true)
            onFreeCatalogsOpened()
        }
    }
    // Dismissing that chooser without picking anything leaves the reader on
    // an empty list they did not ask to see, so it returns to the library.
    // The view model decides it: no effect here reads a chooser that the
    // composition has not caught up with yet.
    LaunchedEffect(state.leaveForLibrary) {
        if (state.leaveForLibrary) {
            model.leaveForLibraryHandled()
            onExit()
        }
    }
    val back = { if (!model.back()) onExit() }
    // Back is the browser's only while it has a step of its own to undo.
    // At the list of saved catalogs it falls through to the app's
    // navigation, which closes the browser with the predictive preview.
    BackHandler(enabled = state.canGoBack) { model.back() }
    // However the browser is closed, a catalog still being connected to is
    // dropped; a rotation is not closing it.
    val activity = LocalActivity.current
    DisposableEffect(model) {
        onDispose { if (activity?.isChangingConfigurations != true) model.leave() }
    }
    val browserFallbacks by model.browserFallbacks.collectAsStateWithLifecycle()
    browserFallbacks.firstOrNull()?.let { BrowserDownloadDialog(it, model::dismissBrowserFallback) }
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val openLibrary by rememberUpdatedState(onExit)
    LaunchedEffect(model) {
        model.events.collect { event ->
            val message = when (event) {
                is BrowseEvent.Added -> resources.getQuantityString(R.plurals.browse_added_count, event.count, event.count)
                BrowseEvent.AddFailed -> resources.getString(R.string.browse_add_failed)
                BrowseEvent.RemoveFailed -> resources.getString(R.string.browse_remove_failed)
                BrowseEvent.CategoryIncomplete -> resources.getString(R.string.browse_incomplete)
                BrowseEvent.NothingToAdd -> resources.getString(R.string.browse_nothing_to_add)
                // The pull has already said what it found on each card; this is
                // only for the reader whose libraries all answered, where the
                // cards look untouched and the gesture would otherwise seem to
                // have done nothing at all.
                is BrowseEvent.SavedChecked -> resources.getString(
                    R.string.browse_saved_checked,
                    event.connected + event.needsSignIn + event.unreachable,
                    event.connected,
                    event.needsSignIn,
                    event.unreachable,
                )
            }
            val action = if (event is BrowseEvent.Added) resources.getString(R.string.browse_open_library) else null
            val result = snackbar.showSnackbar(
                message = message,
                actionLabel = action,
                withDismissAction = action == null,
                duration = if (action != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) openLibrary()
        }
    }
    when {
        state.formOpen -> BrowseConnectionScreen(state, model, snackbar)
        state.serverId == null -> SavedCatalogsScreen(state, model, snackbar, onBack = back)
        else -> CatalogScreen(state, model, snackbar, onBack = back)
    }
    if (state.chooserOpen) FreeCatalogSheet(state, model)
    state.pending?.let { pending -> ConfirmAddDialog(pending, state.server?.preferredFormat, model) }
    state.detail?.let { book -> BookDetailSheet(book, state, model) }
}

@Composable
private fun ConfirmAddDialog(pending: List<RemoteBook>, preferredFormat: String?, model: BrowseLibrariesViewModel) {
    val context = LocalContext.current
    val count = pending.size
    val knownSize = browseKnownSize(pending, preferredFormat)
    AlertDialog(
        onDismissRequest = model::dismissPending,
        icon = { Icon(Icons.Outlined.CloudDownload, contentDescription = null) },
        title = { Text(stringResource(R.string.browse_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(pluralStringResource(R.plurals.browse_download_count, count, count))
                if (knownSize != null) {
                    Text(
                        stringResource(R.string.browse_download_size, Formatter.formatShortFileSize(context, knownSize)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = model::confirmAdd) { Text(stringResource(R.string.browse_add_download)) }
        },
        dismissButton = {
            TextButton(onClick = model::dismissPending) { Text(stringResource(R.string.cancel)) }
        },
    )
}

// Saved catalogs

@Composable
private fun browseConnectionName(server: RemoteServer): String =
    // The reader's own name outranks everything: two shares on one NAS,
    // or one share signed into twice, would otherwise read as the same
    // line twice in a list whose whole job is telling them apart.
    server.displayName?.takeIf { it.isNotBlank() }
        ?: FreeCatalog.of(server)?.let { freeCatalogName(it) }
        ?: browseCatalogName(server.baseUrl)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SavedCatalogsScreen(
    state: BrowseLibrariesState,
    model: BrowseLibrariesViewModel,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
) {
    var removing by remember { mutableStateOf<RemoteServer?>(null) }
    var renaming by remember { mutableStateOf<RemoteServer?>(null) }
    // Adding a library starts with what kind it is, the way adding an
    // account anywhere else does. Picking one opens the form already on
    // that kind, so the reader answers "what" before "where".
    var picking by rememberSaveable { mutableStateOf(false) }
    if (picking) {
        ServerKindSheet(
            // Shown as the current choice rather than none: this fork's
            // reader is here for a share far more often than for an
            // OPDS catalog, and the sheet has no "nothing yet" state.
            selected = ServerKind.WEBDAV,
            onPick = { kind -> picking = false; model.openForm(kind) },
            onDismiss = { picking = false },
            showSync = false,
        )
    }
    removing?.let { server ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.browse_remove_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(browseConnectionName(server), fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.browse_remove_detail))
                }
            },
            confirmButton = {
                TextButton(onClick = { model.remove(server.id); removing = null }) {
                    Text(stringResource(R.string.remove))
                }
            },
            dismissButton = {
                TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    renaming?.let { server ->
        RenameCatalogDialog(
            server = server,
            onRename = { name -> model.rename(server.id, name); renaming = null },
            onDismiss = { renaming = null },
        )
    }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.browse_title)) },
                    navigationIcon = { BackButton(onBack) },
                    actions = {
                        IconButton(onClick = { picking = true }) {
                            Icon(
                                Icons.Outlined.Add,
                                contentDescription = stringResource(R.string.browse_add_connection),
                            )
                        }
                    },
                )
                if (state.working) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        when {
            !state.savedLoaded -> Unit
            else -> PullToRefreshBox(
                isRefreshing = state.refreshingSaved,
                onRefresh = model::refreshSaved,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding.withoutBottom())
                    .consumeWindowInsets(padding),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    // The bottom inset is the list's, so cards scroll on under
                    // the navigation bar; 96dp keeps the last one clear of the FAB.
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 8.dp,
                        bottom = 96.dp + padding.calculateBottomPadding(),
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "free-catalogs") { FreeCatalogsShortcut(onClick = model::openFreeCatalogs) }
                    // A free catalog is saved as an anonymous Custom row the
                    // first time it is opened, because its books need an
                    // owner and reopening must not probe again. That row is
                    // the shortcut above, not a second card: the shortcut
                    // already opens straight into it, and two entries for
                    // one catalog read as two catalogs.
                    val saved = state.saved.filterNot { FreeCatalog.of(it) != null }
                    if (saved.isEmpty()) {
                        item(key = "empty") { SavedCatalogsEmpty() }
                    }
                    items(saved, key = { it.id }) { server ->
                        SavedCatalogCard(
                            server = server,
                            health = state.health[server.id],
                            onOpen = { model.openServer(server.id) },
                            onRename = { renaming = server },
                            onReconnect = { model.openReconnect(server.id) },
                            onRemove = { removing = server },
                            isWorking = state.working,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedCatalogCard(
    server: RemoteServer,
    health: BrowseHealth?,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onReconnect: () -> Unit,
    onRemove: () -> Unit,
    isWorking: Boolean,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val name = browseConnectionName(server)
    OutlinedCard(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { ServerKindLogo(server.kind, Modifier.size(40.dp)) },
            headlineContent = {
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            },
            supportingContent = {
                val kind = stringResource(server.kind.labelRes())
                val user = server.username?.takeIf { it.isNotBlank() }
                val line = if (user == null) kind else "$kind · $user"
                Column {
                    Text(line, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // Only after a pull, and only when it has something to
                    // say: an untested library is not a broken one.
                    if (health != null && health != BrowseHealth.CONNECTED) {
                        Text(
                            stringResource(
                                if (health == BrowseHealth.SIGN_IN_REQUIRED) {
                                    R.string.browse_health_sign_in
                                } else {
                                    R.string.browse_health_unreachable
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            trailingContent = {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            Icons.Outlined.MoreVert,
                            contentDescription = stringResource(R.string.browse_catalog_options, name),
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        BrowseReconnectMenuItem(enabled = !isWorking) { menuOpen = false; onReconnect() }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browse_rename)) },
                            leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                            onClick = { menuOpen = false; onRename() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.remove)) },
                            leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                            onClick = { menuOpen = false; onRemove() },
                        )
                    }
                }
            },
        )
    }
}

@Composable
private fun BrowseReconnectMenuItem(enabled: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(R.string.catalog_reconnect)) },
        leadingIcon = { Icon(Icons.Outlined.Refresh, contentDescription = null) },
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun SavedCatalogsEmpty(modifier: Modifier = Modifier) {
    // The list with nothing in it yet. The way out is the add button in
    // the app bar, so this says what is missing and stops: three buttons
    // here competed with it and each other.
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Outlined.CloudDownload,
            contentDescription = null,
            modifier = Modifier.size(40.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.browse_empty),
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.browse_empty_detail),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Names one saved connection, or clears its name back to the address.
 *
 * The field starts on what the list currently shows, so renaming is
 * editing a name rather than retyping one, and an emptied field means
 * "call it what it is" — the same thing a connection made without a
 * name shows.
 */
@Composable
private fun RenameCatalogDialog(server: RemoteServer, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(server.displayName.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.browse_rename_title)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.browse_rename_field)) },
                placeholder = { Text(stringResource(R.string.browse_rename_placeholder)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onRename(name) }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

// Connection form

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowseConnectionScreen(
    state: BrowseLibrariesState,
    model: BrowseLibrariesViewModel,
    snackbar: SnackbarHostState,
) {
    val reconnecting = state.reconnecting
    val isAnonymous = reconnecting?.isAnonymousBrowse == true
    var kind by rememberSaveable { mutableStateOf(state.formKind ?: ServerKind.CALIBRE) }
    var address by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf(reconnecting?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var deviceToken by remember { mutableStateOf("") }
    var signIn by rememberSaveable { mutableStateOf(LiseurSyncSignIn.PASSWORD) }
    // The second step's answers: what this library is called and where
    // its shelf begins. Both only mean something about a server that has
    // answered, which is why they appear after the sign-in and not on
    // the form that asks for the address.
    var displayName by rememberSaveable { mutableStateOf("") }
    var startPath by rememberSaveable { mutableStateOf("") }
    var pickingFolder by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var secretShown by rememberSaveable { mutableStateOf(false) }
    var confirmingHttp by rememberSaveable { mutableStateOf(false) }
    val signedIn = state.signedIn
    val busy = state.connecting
    val canUseToken = reconnecting == null || reconnecting.canEnterBrowseToken
    val usesToken = kind == ServerKind.LISEUR_SYNC && signIn == LiseurSyncSignIn.TOKEN && canUseToken
    val asked: (Boolean) -> Unit = { allowHttp ->
        val login = if (usesToken) "" else username
        val secret = if (usesToken) "" else password
        val token = if (usesToken) deviceToken else ""
        if (reconnecting == null) {
            model.signIn(kind, address, login, secret, apiKey, token, allowHttp)
        } else {
            model.reconnect(login, secret, apiKey, token)
        }
    }
    val ready = !busy && (reconnecting != null || address.isNotBlank()) && when (kind) {
        ServerKind.CALIBRE, ServerKind.BOOKORBIT -> username.isNotBlank() && password.isNotBlank()
        ServerKind.KOMGA -> apiKey.isNotBlank()
        ServerKind.LISEUR_SYNC -> if (usesToken) {
            deviceToken.isNotBlank()
        } else {
            username.isNotBlank() && password.isNotBlank()
        }
        ServerKind.CUSTOM, ServerKind.WEBDAV -> if (reconnecting == null) {
            username.isBlank() == password.isBlank()
        } else {
            isAnonymous || (username.isNotBlank() && password.isNotBlank())
        }
    }
    // A row with no name cannot be told from the next one in a list, and
    // the address it would fall back to is already in the field above.
    val named = !busy && displayName.isNotBlank()
    val secretMask = if (secretShown) VisualTransformation.None else PasswordVisualTransformation()
    val secretToggle: @Composable () -> Unit = {
        IconButton(onClick = { secretShown = !secretShown }) {
            Icon(
                imageVector = if (secretShown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                contentDescription = stringResource(if (secretShown) R.string.hide_password else R.string.show_password),
            )
        }
    }
    val textField: @Composable (String, (String) -> Unit, Int, Boolean, ImeAction) -> Unit =
        { value, onChange, label, secret, ime ->
            OutlinedTextField(
                value = value,
                onValueChange = onChange,
                label = { Text(stringResource(label)) },
                singleLine = true,
                enabled = !busy,
                visualTransformation = if (secret) secretMask else VisualTransformation.None,
                trailingIcon = if (secret) secretToggle else null,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text,
                    imeAction = ime,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    val userField: @Composable (Int) -> Unit = { label ->
        if (reconnecting == null || reconnecting.canEnterBrowseLogin) {
            textField(username, { username = it }, label, false, ImeAction.Next)
        } else if (username.isNotBlank()) {
            OutlinedTextField(
                value = username,
                onValueChange = {},
                label = { Text(stringResource(label)) },
                singleLine = true,
                readOnly = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    if (picking) {
        ServerKindSheet(
            selected = kind,
            onPick = { kind = it; picking = false },
            onDismiss = { picking = false },
            showSync = false,
        )
    }
    if (confirmingHttp) {
        AlertDialog(
            onDismissRequest = { confirmingHttp = false },
            title = { Text(stringResource(R.string.server_http_title)) },
            text = { Text(stringResource(R.string.server_http_warning)) },
            confirmButton = {
                TextButton(onClick = { confirmingHttp = false; asked(true) }) {
                    Text(stringResource(R.string.server_http_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingHttp = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    if (pickingFolder) {
        WebdavFolderPickerDialog(
            startPath = startPath,
            // The sign-in is what the server accepted; the fields hold a
            // password a rotation does not keep.
            listFolders = { path -> model.folders(path) },
            onPick = { picked -> startPath = picked; pickingFolder = false },
            onDismiss = { pickingFolder = false },
        )
    }
    val title = if (reconnecting == null) R.string.browse_add_connection else R.string.catalog_reconnect
    val intro = if (reconnecting == null) R.string.browse_form_intro else R.string.browse_reconnect_intro
    val submit = if (reconnecting == null) R.string.browse_sign_in else R.string.catalog_reconnect
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(title)) },
                navigationIcon = {
                    IconButton(onClick = model::closeForm, enabled = !busy) {
                        Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.cancel))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (signedIn == null) {
                if (reconnecting == null) {
                    BrowseServerAddressFields(kind, address, { address = it }, { picking = true }, enabled = !busy)
                } else {
                    SavedBrowseSignInTarget(reconnecting)
                }
                when (kind) {
                    ServerKind.CALIBRE, ServerKind.BOOKORBIT -> {
                        userField(R.string.server_username)
                        textField(password, { password = it }, R.string.server_password, true, ImeAction.Done)
                        if (kind == ServerKind.BOOKORBIT) {
                            FieldHelp(stringResource(R.string.server_bookorbit_password_help))
                        }
                    }
                    ServerKind.CUSTOM, ServerKind.WEBDAV -> {
                        if (reconnecting == null) {
                            userField(R.string.server_username_optional)
                            textField(
                                password, { password = it }, R.string.server_password_optional, true, ImeAction.Done,
                            )
                            FieldHelp(
                                stringResource(
                                    if (kind == ServerKind.WEBDAV) {
                                        R.string.server_webdav_credentials_help
                                    } else {
                                        R.string.server_custom_credentials_help
                                    },
                                ),
                            )
                        } else if (!isAnonymous) {
                            userField(R.string.server_username)
                            textField(password, { password = it }, R.string.server_password, true, ImeAction.Done)
                        }
                    }
                    ServerKind.KOMGA -> {
                        textField(apiKey, { apiKey = it }, R.string.server_api_key, true, ImeAction.Done)
                        FieldHelp(stringResource(R.string.server_api_key_help))
                    }
                    ServerKind.LISEUR_SYNC -> {
                        if (canUseToken) BrowseSyncWayPicker(signIn, { signIn = it }, enabled = !busy)
                        if (usesToken) {
                            textField(
                                deviceToken,
                                { deviceToken = it },
                                R.string.liseur_sync_token,
                                true,
                                ImeAction.Done,
                            )
                            FieldHelp(stringResource(R.string.liseur_sync_token_help))
                        } else {
                            userField(R.string.server_username)
                            textField(password, { password = it }, R.string.server_password, true, ImeAction.Done)
                        }
                    }
                }
                if (state.reconnectIdentityMismatch) {
                    Notice(stringResource(R.string.browse_reconnect_identity_mismatch), NoticeTone.PROBLEM)
                }
                state.connectionFailure?.let { failure ->
                    val error = failure.toUiError()
                    Notice(stringResource(error.messageRes(kind)), NoticeTone.PROBLEM)
                    if (reconnecting == null && error == AccountError.UNREACHABLE_TRY_HTTP) {
                        TextButton(onClick = { confirmingHttp = true }, enabled = !busy) {
                            Text(stringResource(R.string.server_try_http))
                        }
                    }
                }
                Button(
                    onClick = { asked(false) },
                    enabled = ready,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (busy) {
                        BusyIndicator(
                            Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text(stringResource(submit))
                    }
                }
            } else {
                // The server answered, so what is left is naming this
                // library and saying where its shelf begins.
                SignedInCard(
                    address = signedIn.resolvedAddress,
                    username = signedIn.username,
                    onChange = {
                        model.signOut()
                        displayName = ""
                        startPath = ""
                    },
                    enabled = !busy,
                )
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text(stringResource(R.string.browse_name_label)) },
                    placeholder = { Text(stringResource(R.string.browse_rename_placeholder)) },
                    singleLine = true,
                    enabled = !busy,
                    isError = displayName.isBlank(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                FieldHelp(stringResource(R.string.browse_name_help))
                if (signedIn.kind == ServerKind.WEBDAV) {
                    OutlinedTextField(
                        value = startPath,
                        onValueChange = { startPath = it },
                        label = { Text(stringResource(R.string.server_webdav_start_folder)) },
                        placeholder = { Text("电子书") },
                        singleLine = true,
                        enabled = !busy,
                        trailingIcon = {
                            IconButton(onClick = { pickingFolder = true }, enabled = !busy) {
                                Icon(
                                    Icons.Outlined.FolderOpen,
                                    contentDescription = stringResource(R.string.webdav_picker_open),
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            imeAction = ImeAction.Done,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FieldHelp(stringResource(R.string.server_webdav_start_folder_help))
                }
                state.connectionFailure?.let { failure ->
                    Notice(
                        stringResource(failure.toUiError().messageRes(signedIn.kind)),
                        NoticeTone.PROBLEM,
                    )
                }
                Button(
                    onClick = { model.save(displayName, startPath) },
                    enabled = named,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (busy) {
                        BusyIndicator(
                            Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text(stringResource(R.string.browse_save_connection))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun BrowseServerAddressFields(
    kind: ServerKind,
    address: String,
    onAddressChange: (String) -> Unit,
    onPickKind: () -> Unit,
    enabled: Boolean,
) {
    val uriHandler = LocalUriHandler.current
    Column {
        ServerKindRow(kind = kind, enabled = enabled, onClick = onPickKind, showSync = false)
        TextButton(
            onClick = { runCatching { uriHandler.openUri(kind.homeUrl()) } },
            contentPadding = PaddingValues(0.dp),
        ) {
            Text(stringResource(kind.linkRes()))
            Spacer(Modifier.width(6.dp))
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
        }
    }
    val label = if (kind == ServerKind.CUSTOM) R.string.server_url_opds else R.string.server_url
    OutlinedTextField(
        value = address,
        onValueChange = onAddressChange,
        label = { Text(stringResource(label)) },
        placeholder = {
            Text(
                when (kind) {
                    ServerKind.CUSTOM -> "books.example.com/opds"
                    ServerKind.WEBDAV -> "nas.local:5005/dav"
                    else -> "books.example.com"
                },
            )
        },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun BrowseSyncWayPicker(
    selected: LiseurSyncSignIn,
    onSelect: (LiseurSyncSignIn) -> Unit,
    enabled: Boolean,
) {
    SegmentedChoiceRow(Modifier.fillMaxWidth()) {
        LiseurSyncSignIn.entries.forEachIndexed { index, way ->
            Segment(
                index,
                LiseurSyncSignIn.entries.size,
                selected = selected == way,
                enabled = enabled,
                onClick = { onSelect(way) },
            ) {
                val label = when (way) {
                    LiseurSyncSignIn.PASSWORD -> R.string.liseur_sync_sign_in_password
                    LiseurSyncSignIn.TOKEN -> R.string.liseur_sync_sign_in_token
                }
                Text(stringResource(label))
            }
        }
    }
}

@Composable
private fun SavedBrowseSignInTarget(server: RemoteServer) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { ServerKindLogo(server.kind, Modifier.size(40.dp)) },
            headlineContent = { Text(browseConnectionName(server), fontWeight = FontWeight.SemiBold) },
            supportingContent = {
                val address = server.catalogUrl ?: server.baseUrl
                Text("${address.substringBefore("://")}://${browseCatalogName(address)}")
            },
        )
    }
}

/**
 * What the sign-in found, and the way back to the address.
 *
 * Shown instead of the fields rather than above them: once a share has
 * answered, the address and the password are no longer the question,
 * and leaving them editable would let a save name one server while the
 * fields show another.
 */
@Composable
private fun SignedInCard(address: String, username: String, onChange: () -> Unit, enabled: Boolean) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { Icon(Icons.Outlined.Check, contentDescription = null) },
            headlineContent = { Text(browseCatalogName(address), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                Text(
                    if (username.isBlank()) {
                        stringResource(R.string.browse_signed_in_anonymous)
                    } else {
                        stringResource(R.string.browse_signed_in_as, username)
                    },
                )
            },
            trailingContent = {
                TextButton(onClick = onChange, enabled = enabled) {
                    Text(stringResource(R.string.browse_sign_in_change))
                }
            },
        )
    }
}

@Composable
private fun FreeCatalogsShortcut(onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedCard(onClick = onClick, modifier = modifier.fillMaxWidth()) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { Icon(Icons.Outlined.AutoStories, contentDescription = null) },
            headlineContent = { Text(stringResource(R.string.browse_free_books), fontWeight = FontWeight.SemiBold) },
            supportingContent = { Text(stringResource(R.string.browse_free_books_detail)) },
            trailingContent = {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
            },
        )
    }
}

// Free catalog chooser

/**
 * The free catalogs, as one sheet.
 *
 * Nothing is contacted until a row is tapped: the sheet is a list of
 * choices, not a page that loads every catalog to show them. A failed
 * attempt stays here rather than closing, because the next thing a
 * reader wants is usually another catalog rather than the failure again.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FreeCatalogSheet(state: BrowseLibrariesState, model: BrowseLibrariesViewModel) {
    val failed = state.presetFailure
    LiseurModalBottomSheet(
        onDismissRequest = model::closeChooser,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding(),
        ) {
            Text(
                stringResource(R.string.browse_free_books),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp),
            )
            Text(
                stringResource(R.string.browse_free_no_account),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 8.dp),
            )
            FreeCatalog.entries.forEach { preset ->
                FreeCatalogRow(
                    preset = preset,
                    saved = state.savedCatalog(preset) != null,
                    connecting = state.connectingPreset == preset,
                    enabled = state.connectingPreset == null,
                    onPick = { model.connectPreset(preset) },
                )
            }
            if (failed != null) {
                Box(
                    Modifier
                        .padding(horizontal = 24.dp, vertical = 8.dp)
                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                ) {
                    InlineNotice(
                        text = stringResource(R.string.browse_free_catalog_failed, freeCatalogName(failed)),
                        action = stringResource(R.string.catalog_retry),
                        onAction = { model.connectPreset(failed) },
                        problem = true,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun FreeCatalogRow(
    preset: FreeCatalog,
    saved: Boolean,
    connecting: Boolean,
    enabled: Boolean,
    onPick: () -> Unit,
) {
    val savedLabel = stringResource(R.string.browse_free_catalog_saved)
    val connectingLabel = stringResource(R.string.browse_free_catalog_connecting)
    ListItem(
        modifier = Modifier
            .clickable(enabled = enabled, role = Role.Button, onClick = onPick)
            .semantics(mergeDescendants = true) {
                when {
                    connecting -> stateDescription = connectingLabel
                    saved -> stateDescription = savedLabel
                }
            },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = { Icon(freeCatalogIcon(preset), contentDescription = null) },
        headlineContent = { Text(freeCatalogName(preset), fontWeight = FontWeight.SemiBold) },
        supportingContent = { Text(freeCatalogDetail(preset)) },
        // A tick means "already saved" and nothing else, so it never
        // competes with the arrows that open a saved catalog below.
        trailingContent = when {
            connecting -> {
                { BusyIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) }
            }
            saved -> {
                { Icon(Icons.Outlined.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
            }
            else -> null
        },
    )
}

@Composable
private fun freeCatalogName(preset: FreeCatalog): String = stringResource(
    when (preset) {
        FreeCatalog.GUTENBERG -> R.string.browse_gutenberg_name
    },
)

@Composable
private fun freeCatalogDetail(preset: FreeCatalog): String = stringResource(
    when (preset) {
        FreeCatalog.GUTENBERG -> R.string.browse_gutenberg_detail
    },
)

private fun freeCatalogIcon(preset: FreeCatalog): ImageVector = when (preset) {
    FreeCatalog.GUTENBERG -> Icons.Outlined.AutoStories
}

@Composable
private fun FieldHelp(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

// Browsing a catalog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CatalogScreen(
    state: BrowseLibrariesState,
    model: BrowseLibrariesViewModel,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
) {
    val server = state.server
    val catalogName = server?.let { browseConnectionName(it) } ?: stringResource(R.string.browse_title)
    val addable = state.addable
    Scaffold(
        topBar = {
            Column {
                if (state.selecting) {
                    TopAppBar(
                        title = {
                            val count = state.selected.size
                            Text(pluralStringResource(R.plurals.browse_selected_count, count, count))
                        },
                        navigationIcon = {
                            IconButton(onClick = model::clearSelection) {
                                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.browse_clear_selection))
                            }
                        },
                        actions = {
                            if (addable.isNotEmpty()) {
                                IconButton(onClick = model::selectAll) {
                                    Icon(Icons.Outlined.SelectAll, contentDescription = stringResource(R.string.browse_select_all))
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            titleContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            navigationIconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            actionIconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ),
                    )
                } else {
                    CatalogTopBar(state, model, catalogName, onBack)
                }
                if (state.working) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        bottomBar = {
            AnimatedVisibility(
                visible = state.selecting && state.selected.isNotEmpty(),
                enter = expandVertically(),
                exit = shrinkVertically(),
            ) {
                SelectionAddBar(
                    state.selected.values,
                    state.server?.preferredFormat,
                    enabled = !state.working,
                    onAdd = model::prepareSelected,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val hasContent = state.listing.categories.isNotEmpty() || state.listing.books.isNotEmpty()
        PullToRefreshBox(
            isRefreshing = state.loading && hasContent,
            onRefresh = model::reload,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding.withoutBottom())
                .consumeWindowInsets(padding),
        ) {
            // The bottom inset, which includes the selection bar while it
            // shows, is the grid's own so covers scroll on under it.
            CatalogGrid(state, model, catalogName, hasContent, padding.calculateBottomPadding())
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CatalogTopBar(
    state: BrowseLibrariesState,
    model: BrowseLibrariesViewModel,
    catalogName: String,
    onBack: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val categoryId = state.path.lastOrNull()?.id
    val canAddCategory = categoryId != null && state.server?.canDownload == true &&
        (state.server?.let(GutenbergBrowse::isRoot) != true ||
            !GutenbergBrowse.isVirtual(categoryId) || GutenbergBrowse.isShelf(categoryId))
    TopAppBar(
        title = {
            Column {
                Text(
                    state.path.lastOrNull()?.let { browseCategoryLabel(it) } ?: catalogName,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                state.server?.takeIf { state.path.isEmpty() }?.let { server ->
                    Text(
                        stringResource(server.kind.labelRes()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        navigationIcon = { BackButton(onBack) },
        actions = {
            if (canAddCategory) {
                IconButton(onClick = model::prepareCategory, enabled = !state.working && !state.loading) {
                    Icon(Icons.Outlined.LibraryAdd, contentDescription = stringResource(R.string.browse_add_category))
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.more_options))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.browse_refresh)) },
                        leadingIcon = { Icon(Icons.Outlined.Refresh, contentDescription = null) },
                        onClick = { menuOpen = false; model.reload() },
                    )
                    state.server?.let { server ->
                        BrowseReconnectMenuItem(enabled = !state.working) {
                            menuOpen = false
                            model.openReconnect(server.id)
                        }
                    }
                    if (state.addable.isNotEmpty()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.browse_select_all)) },
                            leadingIcon = { Icon(Icons.Outlined.SelectAll, contentDescription = null) },
                            onClick = { menuOpen = false; model.selectAll() },
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun CatalogGrid(
    state: BrowseLibrariesState,
    model: BrowseLibrariesViewModel,
    catalogName: String,
    hasContent: Boolean,
    bottomInset: Dp,
) {
    val gridState = rememberLazyGridState()
    LaunchedEffect(state.serverId, state.path.map(BrowseCategory::id)) {
        gridState.scrollToItem(0)
    }
    val nearEnd by remember {
        derivedStateOf {
            val info = gridState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && last >= info.totalItemsCount - LOAD_MORE_AHEAD
        }
    }
    LaunchedEffect(nearEnd, state.listing.nextPage, state.moreFailed) {
        if (nearEnd && !state.moreFailed) model.loadMore()
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = coverMinSize(windowWidth())),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp + bottomInset),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.path.isNotEmpty()) {
            item(key = "breadcrumbs", span = { GridItemSpan(maxLineSpan) }) {
                Breadcrumbs(catalogName, state.path, model::openPath)
            }
        }
        if (state.loadFailed) {
            item(key = "load-failed", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.padding(bottom = 12.dp)) {
                    InlineNotice(
                        text = stringResource(R.string.browse_catalog_unavailable),
                        action = stringResource(R.string.catalog_retry),
                        onAction = model::reload,
                        problem = true,
                    )
                }
            }
        }
        if (!state.loading && !state.listing.complete && hasContent) {
            item(key = "partial", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.padding(bottom = 12.dp)) {
                    InlineNotice(text = stringResource(R.string.browse_partial), action = null, onAction = {})
                }
            }
        }
        if (state.loading && !hasContent) {
            items(SKELETON_TILES, key = { "skeleton:$it" }) { SkeletonTile(Modifier.padding(bottom = TILE_GAP)) }
            return@LazyVerticalGrid
        }
        if (!state.loadFailed && !hasContent) {
            item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    stringResource(R.string.browse_section_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 32.dp),
                )
            }
        }
        if (state.listing.categories.isNotEmpty()) {
            item(key = "collections-header", span = { GridItemSpan(maxLineSpan) }) {
                SectionHeader(stringResource(R.string.browse_section_collections), state.listing.categories.size)
            }
            val categories = state.listing.categories
            itemsIndexed(categories, key = { _, it -> "category:${it.id}" }, span = { _, _ -> GridItemSpan(maxLineSpan) }) { index, category ->
                CategoryRow(
                    category = category,
                    first = index == 0,
                    last = index == categories.lastIndex,
                    modifier = Modifier.padding(bottom = if (index == categories.lastIndex) 16.dp else 2.dp),
                ) { model.openCategory(category) }
            }
        }
        if (state.listing.books.isNotEmpty()) {
            item(key = "books-header", span = { GridItemSpan(maxLineSpan) }) {
                SectionHeader(
                    stringResource(R.string.browse_section_books),
                    state.listing.books.size,
                    more = state.listing.nextPage != null,
                ) {
                    if (!state.selecting && state.addable.isNotEmpty()) {
                        TextButton(onClick = model::selectAll) { Text(stringResource(R.string.browse_select_all)) }
                    }
                }
            }
            items(state.listing.books, key = { "book:${it.remoteId}" }) { book ->
                RemoteBookTile(
                    book = book,
                    server = state.server,
                    owned = state.owned[book.remoteId],
                    canAdd = state.canAdd(book),
                    selecting = state.selecting,
                    selected = book.remoteId in state.selected,
                    modifier = Modifier.padding(bottom = TILE_GAP),
                    onClick = { if (state.selecting) model.toggle(book) else model.showDetail(book) },
                    onLongClick = { if (state.canAdd(book)) model.startSelection(book) else model.showDetail(book) },
                )
            }
        }
        if (hasContent && state.listing.nextPage != null) {
            item(key = "more", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().heightIn(min = 56.dp), contentAlignment = Alignment.Center) {
                    when {
                        state.moreFailed -> InlineNotice(
                            text = stringResource(R.string.browse_load_failed),
                            action = stringResource(R.string.catalog_retry),
                            onAction = model::retryMore,
                            problem = true,
                        )
                        state.loadingMore -> BusyIndicator(Modifier.size(28.dp))
                        else -> TextButton(onClick = model::loadMore) { Text(stringResource(R.string.browse_load_more)) }
                    }
                }
            }
        }
    }
}

private const val LOAD_MORE_AHEAD = 6

private val TILE_GAP = 16.dp

private const val SKELETON_TILES = 9

@Composable
internal fun browseCategoryLabel(category: BrowseCategory): String {
    val language = GutenbergBrowse.languageCode(category.id)
    val shelf = GutenbergBrowse.shelfCategory(category.id)
    return when {
        category.id == GutenbergBrowse.LANGUAGES -> stringResource(R.string.browse_gutenberg_languages)
        category.id == GutenbergBrowse.CATEGORIES -> stringResource(R.string.browse_gutenberg_categories)
        language != null -> {
            val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.ENGLISH
            starterLanguageLabel(language, locale)
        }
        shelf != null -> starterCategoryLabel(shelf)
        else -> category.title
    }
}

@Composable
private fun Breadcrumbs(catalogName: String, path: List<BrowseCategory>, onOpen: (Int) -> Unit) {
    val scroll = rememberScrollState()
    LaunchedEffect(path.size, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(scroll),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val crumbs = listOf(catalogName) + path.map { browseCategoryLabel(it) }
        crumbs.forEachIndexed { depth, title ->
            val current = depth == crumbs.lastIndex
            if (depth > 0) {
                Icon(
                    Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
            TextButton(
                onClick = { onOpen(depth) },
                enabled = !current,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text(
                    title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.widthIn(max = 220.dp),
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, count: Int, more: Boolean = false, trailing: @Composable () -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp).heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.width(8.dp))
        Text(
            if (more) "$count+" else count.toString(),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        trailing()
    }
}

@Composable
private fun CategoryRow(
    category: BrowseCategory,
    first: Boolean,
    last: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val outer = 16.dp
    val inner = 4.dp
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(
            topStart = if (first) outer else inner,
            topEnd = if (first) outer else inner,
            bottomStart = if (last) outer else inner,
            bottomEnd = if (last) outer else inner,
        ),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.heightIn(min = 56.dp).padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.width(16.dp))
            Text(
                browseCategoryLabel(category),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

@Composable
private fun InlineNotice(text: String, action: String?, onAction: () -> Unit, problem: Boolean = false) {
    Surface(
        color = if (problem) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (problem) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp).heightIn(min = 40.dp),
        ) {
            if (problem) {
                Icon(Icons.Outlined.ErrorOutline, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
            }
            Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(end = 8.dp))
            if (action != null) TextButton(onClick = onAction) { Text(action) }
        }
    }
}

@Composable
private fun SkeletonTile(modifier: Modifier = Modifier) {
    Column(modifier) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
        )
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier
                .fillMaxWidth(0.8f)
                .height(12.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth(0.5f)
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
        )
    }
}

/** A throwaway [Book] so the catalog tile draws its cover exactly the way the library does. */
private fun previewBook(book: RemoteBook, server: RemoteServer?): Book {
    val cover = book.coverHref?.let { href ->
        when {
            server == null -> null
            server.kind.linksAreAbsolute -> href
            else -> RemoteUrl.resolve(server.baseUrl, href)
        }
    }
    return Book(
        url = "browse-preview:${server?.id}:${book.remoteId}",
        title = book.title,
        author = book.author,
        coverPath = null,
        source = null,
        addedAt = 0L,
        lastOpenedAt = null,
        coverUrl = if (cover != null && server != null) browseCoverUrl(cover, server) else null,
        browseServerId = server?.id,
        seriesName = book.seriesName,
        seriesIndex = book.seriesIndex,
        sizeBytes = book.sizeBytes,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RemoteBookTile(
    book: RemoteBook,
    server: RemoteServer?,
    owned: BrowseOwned?,
    canAdd: Boolean,
    selecting: Boolean,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val preview = remember(book, server) { previewBook(book, server) }
    val description = ownedDescription(owned, canAdd)
    val selectedText = stringResource(R.string.series_assign_selected)
    Column(
        modifier = modifier
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
                onLongClickLabel = if (canAdd) stringResource(R.string.browse_select) else null,
            )
            .semantics(mergeDescendants = true) {
                stateDescription = if (selected) "$selectedText, $description" else description
            },
    ) {
        Box {
            val shape = RoundedCornerShape(10.dp)
            BookCover(
                book = preview,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .alpha(if (!canAdd && owned == null) 0.5f else 1f)
                    .then(
                        if (selected) Modifier.border(BorderStroke(3.dp, MaterialTheme.colorScheme.primary), shape) else Modifier,
                    ),
            )
            when (owned?.state) {
                BrowseOwnedState.QUEUED, BrowseOwnedState.DOWNLOADING -> DownloadOverlay(
                    fraction = owned.fraction,
                    queued = owned.state == BrowseOwnedState.QUEUED,
                    modifier = Modifier.matchParentSize(),
                )
                BrowseOwnedState.IN_LIBRARY -> StatusBadge(
                    icon = Icons.Outlined.Check,
                    container = MaterialTheme.colorScheme.primaryContainer,
                    content = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                )
                BrowseOwnedState.FAILED -> StatusBadge(
                    icon = Icons.Outlined.ErrorOutline,
                    container = MaterialTheme.colorScheme.errorContainer,
                    content = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                )
                null -> if (selecting && canAdd) {
                    SelectionMark(selected, Modifier.align(Alignment.TopEnd).padding(6.dp))
                }
            }
            if (owned == null || owned.state == BrowseOwnedState.IN_LIBRARY) {
                SeriesIndexRibbon(index = book.seriesIndex, modifier = Modifier.align(Alignment.TopStart))
            }
        }
        Column(Modifier.padding(top = 6.dp).heightIn(min = 52.dp)) {
            Text(
                text = preview.displayTitle,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 18.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            // A source that knows no author says so by saying nothing: a
            // column of "Unknown author" under every tile of a shared
            // folder is noise, not information.
            book.author?.takeIf { it.isNotBlank() }?.let { author ->
                Spacer(Modifier.height(2.dp))
                Text(
                    text = author,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ownedDescription(owned: BrowseOwned?, canAdd: Boolean): String = when (owned?.state) {
    BrowseOwnedState.QUEUED -> stringResource(R.string.state_download_queued)
    BrowseOwnedState.DOWNLOADING -> stringResource(R.string.state_downloading)
    BrowseOwnedState.IN_LIBRARY -> stringResource(R.string.browse_already_added)
    BrowseOwnedState.FAILED -> stringResource(R.string.browse_download_failed)
    null -> if (canAdd) stringResource(R.string.state_on_server) else stringResource(R.string.browse_not_downloadable)
}

@Composable
private fun StatusBadge(
    icon: ImageVector,
    container: Color,
    content: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = CircleShape,
        color = container,
        contentColor = content,
        tonalElevation = 2.dp,
        modifier = modifier.size(28.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    Surface(
        shape = CircleShape,
        color = if (selected) MaterialTheme.colorScheme.primary else CoverBadgeScrim,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else CoverBadgeContent,
        border = BorderStroke(2.dp, if (selected) MaterialTheme.colorScheme.primary else CoverBadgeContent),
        modifier = modifier.size(28.dp),
    ) {
        if (selected) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun SelectionAddBar(
    selected: Collection<RemoteBook>,
    preferredFormat: String?,
    enabled: Boolean,
    onAdd: () -> Unit,
) {
    val context = LocalContext.current
    val count = selected.size
    val size = browseKnownSize(selected, preferredFormat)
    Surface(tonalElevation = 3.dp, shadowElevation = 3.dp) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                size?.let { stringResource(R.string.browse_download_size, Formatter.formatShortFileSize(context, it)) }
                    .orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Button(onClick = onAdd, enabled = enabled) {
                Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(pluralStringResource(R.plurals.browse_add_n, count, count))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookDetailSheet(book: RemoteBook, state: BrowseLibrariesState, model: BrowseLibrariesViewModel) {
    val context = LocalContext.current
    val server = state.server
    val preview = remember(book, server) { previewBook(book, server) }
    val owned = state.owned[book.remoteId]
    val canAdd = state.canAdd(book)
    val chosenFormat = DownloadFormats.pick(book.formats, server?.preferredFormat)
    LiseurModalBottomSheet(
        onDismissRequest = model::dismissDetail,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                BookCover(preview, Modifier.width(112.dp).aspectRatio(2f / 3f))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                    Text(preview.displayTitle, style = MaterialTheme.typography.titleLarge)
                    book.author?.takeIf { it.isNotBlank() }?.let { author ->
                        Text(
                            text = author,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    SeriesLine(preview)
                    DownloadFormats.sizeOf(chosenFormat, book.sizeBytes)?.let {
                        Text(
                            Formatter.formatShortFileSize(context, it),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (canAdd) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { model.addNow(book) },
                        enabled = !state.working,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.browse_add_to_library))
                    }
                    OutlinedButton(onClick = { model.startSelection(book) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.browse_select))
                    }
                    DownloadFormatPicker(
                        formats = book.formats,
                        chosen = chosenFormat,
                        enabled = !state.working,
                        onChoose = model::chooseFormat,
                    )
                }
            } else {
                Notice(
                    ownedDescription(owned, canAdd = false),
                    if (owned?.state == BrowseOwnedState.IN_LIBRARY) NoticeTone.GOOD else NoticeTone.NEUTRAL,
                )
            }
        }
    }
}

@Composable
private fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.back))
    }
}
