package com.chmouel.liseur.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.chmouel.liseur.R
import com.chmouel.liseur.ui.BusyIndicator
import com.chmouel.liseur.ui.settings.Notice
import com.chmouel.liseur.ui.settings.NoticeTone

/**
 * Walks a share's folders so the reader picks a start folder instead of
 * spelling one.
 *
 * One level per screen, like the file manager on the server's own web
 * interface: entering a folder asks the server what is inside it, and
 * the answer is the list. Nothing is walked ahead of the reader, so a
 * share holding twenty thousand files costs one request per step.
 *
 * The chosen folder is the path shown at the top, relative to the share
 * root — the same spelling the connection stores — and the share root
 * itself is a legitimate answer, which is what an empty path means.
 *
 * @param startPath the folder the form already holds, where the walk opens
 * @param listFolders reads the folders inside one path; a [Result] so a
 *   refused or unreachable share is told apart from an empty folder
 */
@Composable
internal fun WebdavFolderPickerDialog(
    startPath: String,
    listFolders: suspend (String) -> Result<List<String>>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var path by rememberSaveable { mutableStateOf(startPath.trim('/').trim()) }
    var folders by remember { mutableStateOf<List<String>?>(null) }
    var failed by remember { mutableStateOf(false) }
    // The listing is keyed by path, so coming back to a folder is one
    // request and not a cache: a share can change between two looks.
    LaunchedEffect(path) {
        folders = null
        failed = false
        val result = listFolders(path)
        folders = result.getOrNull()
        failed = result.isFailure
    }
    val shown = path.ifEmpty { stringResource(R.string.webdav_picker_root) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(stringResource(R.string.webdav_picker_title))
                Text(
                    shown,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            val listed = folders
            when {
                failed -> Notice(stringResource(R.string.webdav_picker_failed), NoticeTone.PROBLEM)
                listed == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    BusyIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
                else -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        if (path.isNotEmpty()) {
                            item(key = "..") {
                                FolderRow(
                                    icon = { Icon(Icons.Outlined.ArrowUpward, contentDescription = null) },
                                    label = stringResource(R.string.webdav_picker_up),
                                    onClick = { path = path.substringBeforeLast('/', "").trim('/') },
                                )
                            }
                        }
                        items(listed, key = { it }) { name ->
                            FolderRow(
                                icon = { Icon(Icons.Outlined.Folder, contentDescription = null) },
                                label = name,
                                onClick = { path = if (path.isEmpty()) name else "$path/$name" },
                            )
                        }
                    }
                    if (listed.isEmpty()) {
                        Text(
                            stringResource(R.string.webdav_picker_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(path) }, enabled = !failed) {
                Text(stringResource(R.string.webdav_picker_use))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun FolderRow(icon: @Composable () -> Unit, label: String, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = icon,
        headlineContent = { Text(label) },
    )
}
