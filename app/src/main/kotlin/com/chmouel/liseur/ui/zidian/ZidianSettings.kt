package com.chmouel.liseur.ui.zidian

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.chmouel.liseur.R
import com.chmouel.liseur.data.zidian.ZidianInstaller

/**
 * Settings card for the Chinese–Chinese dictionary: download it once, see the
 * progress, remove it.
 */
@Composable
internal fun ZidianSettings(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by ZidianInstaller.state(context).collectAsState()
    var removing by rememberSaveable { mutableStateOf(false) }
    val operation = state.operation

    Column(modifier) {
        if (state.isInstalled && !state.isBusy) {
            ListItem(
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                headlineContent = { Text(stringResource(R.string.zidian_title)) },
                supportingContent = {
                    Text(stringResource(R.string.zidian_installed, formatBytes(state.installedBytes)))
                },
                trailingContent = {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = stringResource(R.string.zidian_remove),
                        modifier = Modifier
                            .clickable(role = Role.Button) { removing = true }
                            .padding(12.dp),
                    )
                },
            )
        } else {
            ListItem(
                modifier = if (state.isBusy) {
                    Modifier
                } else {
                    Modifier.clickable(role = Role.Button) {
                        ZidianInstaller.clearFailure()
                        ZidianInstaller.install(context)
                    }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                leadingContent = {
                    Icon(
                        Icons.Outlined.Download,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                headlineContent = { Text(stringResource(R.string.zidian_title)) },
                supportingContent = {
                    Text(
                        text = progressLabel(operation),
                        color = if (operation is ZidianInstaller.Operation.Failed) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                },
            )
        }
        if (operation is ZidianInstaller.Operation.Downloading) {
            val total = operation.total
            LinearProgressIndicator(
                progress = { if (total != null && total > 0) operation.bytes.toFloat() / total else 0f },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
    }

    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text(stringResource(R.string.zidian_remove_title)) },
            text = { Text(stringResource(R.string.zidian_remove_body)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = false
                    ZidianInstaller.remove(context)
                }) {
                    Text(stringResource(R.string.zidian_remove))
                }
            },
            dismissButton = {
                TextButton(onClick = { removing = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun progressLabel(operation: ZidianInstaller.Operation): String = when (operation) {
    is ZidianInstaller.Operation.Downloading -> {
        val total = operation.total
        if (total != null && total > 0) {
            stringResource(R.string.zidian_downloading, formatBytes(operation.bytes), formatBytes(total))
        } else {
            stringResource(R.string.zidian_downloading_unknown, formatBytes(operation.bytes))
        }
    }
    ZidianInstaller.Operation.Verifying -> stringResource(R.string.zidian_verifying)
    ZidianInstaller.Operation.Installing -> stringResource(R.string.zidian_installing)
    is ZidianInstaller.Operation.Failed -> stringResource(R.string.zidian_error)
    ZidianInstaller.Operation.Idle -> stringResource(R.string.zidian_detail)
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000L -> "%.0f kB".format(bytes / 1_000.0)
    else -> "$bytes B"
}
