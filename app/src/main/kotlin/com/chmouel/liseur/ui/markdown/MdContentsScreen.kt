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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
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
import com.chmouel.liseur.data.liseursync.MdMarkNotice
import com.chmouel.liseur.data.liseursync.MdSyncReason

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
    noteNotices: Map<String, MdMarkNotice> = emptyMap(),
    bookmarkNotices: Map<String, MdMarkNotice> = emptyMap(),
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var shownNotice by remember { mutableStateOf<MdMarkNotice?>(null) }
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
                1 -> BookmarkList(
                    bookmarks = bookmarks,
                    notices = bookmarkNotices,
                    onSelected = onBookmarkSelected,
                    onDeleted = onBookmarkDeleted,
                    onNoticeClick = { shownNotice = it },
                )
                2 ->                 NoteList(
                    marks = highlights,
                    currentChapterId = currentChapterId,
                    onSelected = onNoteSelected,
                    onDeleted = onNoteDeleted,
                    emptyRes = R.string.reader_no_highlights,
                    notices = noteNotices,
                    onNoticeClick = { shownNotice = it },
                )
                else -> NoteList(
                    marks = notes,
                    currentChapterId = currentChapterId,
                    onSelected = onNoteSelected,
                    onDeleted = onNoteDeleted,
                    emptyRes = R.string.reader_no_notes,
                    notices = noteNotices,
                    onNoticeClick = { shownNotice = it },
                )
            }
        }
    }
    shownNotice?.let { notice ->
        AlertDialog(
            onDismissRequest = { shownNotice = null },
            confirmButton = {
                TextButton(onClick = { shownNotice = null }) {
                    Text(stringResource(R.string.close))
                }
            },
            title = { Text(stringResource(noticeTitleRes(notice))) },
            text = { Text(stringResource(noticeBodyRes(notice))) },
        )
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
    notices: Map<String, MdMarkNotice>,
    onSelected: (MdBookmark) -> Unit,
    onDeleted: (MdBookmark) -> Unit,
    onNoticeClick: (MdMarkNotice) -> Unit,
) {
    if (bookmarks.isEmpty()) {
        EmptyMessage(R.string.md_no_bookmarks)
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        // Two ribbons may mark the same passage (one local, one synced in);
        // the local row id is the unique key, the place is not.
        items(bookmarks, key = { it.bookmarkId }) { bookmark ->
            MarkRow(
                // A ribbon placed before the column existed has no passage to
                // show; its chapter is still worth opening.
                passage = bookmark.text,
                chapter = bookmark.chapter ?: bookmark.chapterPath?.takeIf { it.isNotBlank() },
                note = null,
                onClick = { onSelected(bookmark) },
                onDelete = { onDeleted(bookmark) },
                notice = notices[bookmark.bookmarkId],
                onNoticeClick = onNoticeClick,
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
    notices: Map<String, MdMarkNotice>,
    onNoticeClick: (MdMarkNotice) -> Unit,
) {
    if (marks.isEmpty()) {
        EmptyMessage(emptyRes)
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(marks, key = { it.noteId }) { mark ->
            MarkRow(
                passage = mark.selectedText,
                chapter = mark.chapter ?: mark.chapterPath?.takeIf { it.isNotBlank() },
                note = mark.note,
                here = mark.chapterId == currentChapterId,
                onClick = { onSelected(mark) },
                onDelete = { onDeleted(mark) },
                notice = notices[mark.noteId],
                onNoticeClick = onNoticeClick,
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
    notice: MdMarkNotice? = null,
    onNoticeClick: (MdMarkNotice) -> Unit = {},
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
            if (notice != null) {
                Text(
                    stringResource(noticeBadgeRes(notice)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .clickable { onNoticeClick(notice) },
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

/** The small word beside a row: the unsynced marker or the reconfirm marker. */
private fun noticeBadgeRes(notice: MdMarkNotice): Int = when (notice) {
    is MdMarkNotice.Unsynced -> R.string.md_sync_unsynced
    MdMarkNotice.NeedsReconfirm -> R.string.md_sync_reconfirm
}

private fun noticeTitleRes(notice: MdMarkNotice): Int = when (notice) {
    is MdMarkNotice.Unsynced -> R.string.md_sync_unsynced
    MdMarkNotice.NeedsReconfirm -> R.string.md_sync_reconfirm
}

private fun noticeBodyRes(notice: MdMarkNotice): Int = when (notice) {
    is MdMarkNotice.Unsynced -> when (notice.reason) {
        MdSyncReason.BODY_TOO_LONG -> R.string.md_sync_reason_body_too_long
        MdSyncReason.SERVER_FULL -> R.string.md_sync_reason_server_full
        MdSyncReason.WAIT_RETRY -> R.string.md_sync_reason_waiting
        MdSyncReason.RELOCATE -> R.string.md_sync_reason_relocate
    }
    MdMarkNotice.NeedsReconfirm -> R.string.md_sync_relocate_hint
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
