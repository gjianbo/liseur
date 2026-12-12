package com.chmouel.liseur.ui.markdown

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.chmouel.liseur.R
import com.chmouel.liseur.data.markdown.MdChapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup

@Composable
internal fun MdSearchDialog(
    chapters: List<MdChapter>,
    initial: String,
    onDismiss: () -> Unit,
    onMatch: (String, String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf(initial) }
    val matches by produceState<List<MdChapter>?>(null, query, chapters) {
        value = null
        val text = query.trim()
        if (text.isNotEmpty()) {
            delay(160)
            value = withContext(Dispatchers.Default) {
                chapters.asSequence().filter {
                    Jsoup.parseBodyFragment(it.html).text().contains(text, ignoreCase = true)
                }.take(100).toList()
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.reader_search)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.search_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (matches?.isEmpty() == true) Text(stringResource(R.string.search_no_results, query))
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(matches.orEmpty(), key = { it.chapterId }) { chapter ->
                        TextButton(onClick = { onMatch(chapter.chapterId, query.trim()) }) {
                            Text(chapter.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
