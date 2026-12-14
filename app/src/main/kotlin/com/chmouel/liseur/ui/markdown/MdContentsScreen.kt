package com.chmouel.liseur.ui.markdown

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.chmouel.liseur.R
import com.chmouel.liseur.data.markdown.MdBookmark
import com.chmouel.liseur.data.markdown.MdChapter
import com.chmouel.liseur.data.markdown.MdNote

/**
 * Everything the reader can use to move around a Markdown book.
 *
 * The EPUB reader's [com.chmouel.liseur.reader.chrome.ContentsScreen] cannot be
 * reused: it is written against Readium's `Publication`, `Link` and
 * `BookAnnotation`. This keeps its contract instead — the whole screen, the
 * current entry marked, one tab each for contents, bookmarks, highlights and
 * notes — so moving between the two readers does not change what the reader has
 * to learn.
 *
 * Tabs are the same four the EPUB reader offers, in the same order, with the
 * same labels.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MdContentsScreen(
    title: String,
    chapters: List<MdChapter>,
    currentChapterId: String?,
    bookmarks: List<MdBookmark>,
    highlights: List<MdNote>,
    notes: List<MdNote>,
    onChapterSelected: (String) -> Unit,
    onBookmarkSelected: (MdBookmark) -> Unit,
    onNoteSelected: (MdNote) -> Unit,
    onBookmarkDeleted: (MdBookmark) -> Unit,
    onNoteDeleted: (MdNote) -> Unit,
    onExport: () -> Unit,
    onClose: () -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(
        stringResource(R.string.reader_contents),
        stringResource(R.string.reader_bookmarks),
        stringResource(R.string.reader_highlights),
        stringResource(R.string.reader_notes),
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    IconButton(onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
                actions = {
                    // The same rule the EPUB contents screen uses: nothing to
                    // export from the table of contents, and nothing to export
                    // when nothing has been marked.
                    val marked = bookmarks.isNotEmpty() || highlights.isNotEmpty() || notes.isNotEmpty()
                    if (marked && tab != 0) {
                        IconButton(onClick = onExport) {
                            Icon(Icons.Outlined.Share, stringResource(R.string.annotation_export))
                        }
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            TabRow(selectedTabIndex = tab) {
                tabs.forEachIndexed { index, label ->
                    Tab(
                        selected = tab == index,
                        onClick = { tab = index },
                        text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
            when (tab) {
                0 -> ChapterList(chapters, currentChapterId, onChapterSelected)
                1 -> BookmarkList(bookmarks, onBookmarkSelected, onBookmarkDeleted)
                2 ->                 NoteList(
                    marks = highlights,
                    currentChapterId = currentChapterId,
                    onSelected = onNoteSelected,
                    onDeleted = onNoteDeleted,
                    emptyRes = R.string.reader_no_highlights,
                )
                else -> NoteList(
                    marks = notes,
                    currentChapterId = currentChapterId,
                    onSelected = onNoteSelected,
                    onDeleted = onNoteDeleted,
                    emptyRes = R.string.reader_no_notes,
                )
            }
        }
    }
}

@Composable
private fun ChapterList(
    chapters: List<MdChapter>,
    currentChapterId: String?,
    onSelected: (String) -> Unit,
) {
    val state = rememberLazyListState()
    LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
        items(chapters, key = { it.chapterId }) { chapter ->
            val here = chapter.chapterId == currentChapterId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelected(chapter.chapterId) }
                    .padding(
                        // Depth is shown by indentation, as in the EPUB reader's
                        // list: a document's tree is the thing being navigated.
                        start = 16.dp + (chapter.level.coerceAtLeast(0) * 12).dp,
                        end = 16.dp,
                        top = 12.dp,
                        bottom = 12.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    chapter.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (here) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (here) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun BookmarkList(
    bookmarks: List<MdBookmark>,
    onSelected: (MdBookmark) -> Unit,
    onDeleted: (MdBookmark) -> Unit,
) {
    if (bookmarks.isEmpty()) {
        EmptyMessage(R.string.md_no_bookmarks)
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(bookmarks, key = { "${it.chapterId}|${it.anchor}" }) { bookmark ->
            MarkRow(
                // A ribbon placed before the column existed has no passage to
                // show; its chapter is still worth opening.
                passage = bookmark.text,
                chapter = bookmark.chapter,
                note = null,
                onClick = { onSelected(bookmark) },
                onDelete = { onDeleted(bookmark) },
            )
            HorizontalDivider()
        }
    }
}

@Composable
private fun NoteList(
    marks: List<MdNote>,
    currentChapterId: String?,
    onSelected: (MdNote) -> Unit,
    onDeleted: (MdNote) -> Unit,
    emptyRes: Int,
) {
    if (marks.isEmpty()) {
        EmptyMessage(emptyRes)
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(marks, key = { it.noteId }) { mark ->
            MarkRow(
                passage = mark.selectedText,
                chapter = mark.chapter,
                note = mark.note,
                here = mark.chapterId == currentChapterId,
                onClick = { onSelected(mark) },
                onDelete = { onDeleted(mark) },
            )
            HorizontalDivider()
        }
    }
}

@Composable
private fun MarkRow(
    passage: String?,
    chapter: String?,
    note: String?,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    here: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            if (!chapter.isNullOrBlank()) {
                Text(
                    chapter,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (here) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                passage?.takeIf { it.isNotBlank() } ?: "—",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
            // The reader's own words, when they wrote some. Never the same line
            // as the passage: one is quoted, the other is commentary.
            if (!note.isNullOrBlank()) {
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        IconButton(onClick = onDelete) {
            Icon(
                Icons.Outlined.Delete,
                stringResource(R.string.annotation_note_remove),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EmptyMessage(textRes: Int) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            stringResource(textRes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
