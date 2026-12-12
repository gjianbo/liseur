package com.chmouel.liseur.ui.markdown

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.chmouel.liseur.R
import com.chmouel.liseur.container
import com.chmouel.liseur.data.markdown.MdImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Downloads a Markdown zip from a link and imports it, with transfer progress. */
@Composable
fun MdLinkImportDialog(onDismiss: () -> Unit, onImported: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var invalidUrl by remember { mutableStateOf(false) }
    var failureReason by remember { mutableStateOf<String?>(null) }
    val errorText = if (invalidUrl) {
        stringResource(R.string.invalid_zip_url)
    } else {
        failureReason?.let { stringResource(R.string.import_failed_reason, it) }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.add_from_link)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = {
                        url = it
                        invalidUrl = false
                        failureReason = null
                    },
                    label = { Text(stringResource(R.string.zip_url)) },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (busy) {
                    val fraction = progress
                    if (importing || fraction == null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (importing) {
                        Text(stringResource(R.string.importing))
                    } else if (fraction != null) {
                        Text(stringResource(R.string.downloading_percent, (fraction * 100).toInt()))
                    }
                }
                errorText?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                enabled = url.isNotBlank() && !busy,
                onClick = {
                    busy = true
                    importing = false
                    progress = null
                    invalidUrl = false
                    failureReason = null
                    scope.launch {
                        try {
                            val target = url.trim()
                            val result = withContext(Dispatchers.IO) {
                                val downloaded = context.container.mdLinkDownloader.download(target) { read, total ->
                                    withContext(Dispatchers.Main.immediate) {
                                        progress = if (total > 0) read.toFloat() / total else null
                                    }
                                }
                                try {
                                    withContext(Dispatchers.Main.immediate) { importing = true }
                                    context.container.mdImporter.importZip(downloaded, sourceUrl = target)
                                } finally {
                                    downloaded.delete()
                                }
                            }
                            when (result) {
                                is MdImporter.Result.Ok -> onImported()
                                is MdImporter.Result.Fail -> failureReason = result.reason
                            }
                        } catch (_: IllegalArgumentException) {
                            invalidUrl = true
                        } catch (e: IOException) {
                            failureReason = e.message
                        } finally {
                            busy = false
                        }
                    }
                },
            ) {
                Text(stringResource(R.string.import_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
