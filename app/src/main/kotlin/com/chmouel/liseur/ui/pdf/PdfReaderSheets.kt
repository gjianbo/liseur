// FORK(gjianbo/liseur): PDF reader chrome built from the same pieces as the EPUB and Markdown readers.
package com.chmouel.liseur.ui.pdf

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.chmouel.liseur.R
import com.chmouel.liseur.data.pdf.PdfAnnotationEntity
import com.chmouel.liseur.data.pdf.PdfBookmarkEntity
import com.chmouel.liseur.data.pdf.PdfOutlineEntry
import com.chmouel.liseur.data.settings.PdfTone
import com.chmouel.liseur.ui.LiseurModalBottomSheet
import com.chmouel.liseur.ui.Segment
import com.chmouel.liseur.ui.SegmentedChoiceRow
import com.chmouel.liseur.ui.reading.ReadingBrightnessSlider

/**
 * Everything the reader can use to move around a PDF: the table of contents,
 * bookmarks, highlights and notes — the four tabs the EPUB and Markdown
 * readers offer, in the same order and with the same labels.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PdfContentsScreen(
    title: String,
    outline: List<PdfOutlineEntry>,
    currentPage: Int,
    bookmarks: List<PdfBookmarkEntity>,
    highlights: List<PdfAnnotationEntity>,
    notes: List<PdfAnnotationEntity>,
    initialTab: Int,
    onOutlineSelected: (PdfOutlineEntry) -> Unit,
    onBookmarkSelected: (PdfBookmarkEntity) -> Unit,
    onAnnotationSelected: (PdfAnnotationEntity) -> Unit,
    onBookmarkDeleted: (PdfBookmarkEntity) -> Unit,
    onAnnotationDeleted: (PdfAnnotationEntity) -> Unit,
    onClose: () -> Unit,
) {
    var tab by rememberSaveable(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 3)) }
    val tabs = listOf(
        stringResource(R.string.reader_contents),
        stringResource(R.string.reader_bookmarks),
        stringResource(R.string.reader_highlights),
        stringResource(R.string.reader_notes),
    )
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.reader_back))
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
                0 -> PdfOutlineList(outline, currentPage, onOutlineSelected)
                1 -> PdfBookmarkList(bookmarks, onBookmarkSelected, onBookmarkDeleted)
                2 -> PdfAnnotationList(
                    marks = highlights,
                    currentPage = currentPage,
                    showNote = false,
                    emptyRes = R.string.reader_no_highlights,
                    onSelected = onAnnotationSelected,
                    onDeleted = onAnnotationDeleted,
                )
                else -> PdfAnnotationList(
                    marks = notes,
                    currentPage = currentPage,
                    showNote = true,
                    emptyRes = R.string.reader_no_notes,
                    onSelected = onAnnotationSelected,
                    onDeleted = onAnnotationDeleted,
                )
            }
        }
    }
}

@Composable
private fun PdfOutlineList(
    outline: List<PdfOutlineEntry>,
    currentPage: Int,
    onSelected: (PdfOutlineEntry) -> Unit,
) {
    if (outline.isEmpty()) {
        EmptyMessage(R.string.reader_no_contents)
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(outline) { entry ->
            val here = entry.pageIndex == currentPage
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = entry.pageIndex >= 0) { onSelected(entry) }
                    .padding(
                        // Depth is shown by indentation, as in the EPUB and
                        // Markdown lists: the tree is the thing being navigated.
                        start = 16.dp + ((entry.depth - 1).coerceIn(0, 4) * 12).dp,
                        end = 16.dp,
                        top = 12.dp,
                        bottom = 12.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    entry.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (here) FontWeight.SemiBold else FontWeight.Normal,
                    color = when {
                        entry.pageIndex < 0 -> MaterialTheme.colorScheme.onSurfaceVariant
                        here -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PdfBookmarkList(
    bookmarks: List<PdfBookmarkEntity>,
    onSelected: (PdfBookmarkEntity) -> Unit,
    onDeleted: (PdfBookmarkEntity) -> Unit,
) {
    if (bookmarks.isEmpty()) {
        EmptyMessage(R.string.reader_no_bookmarks)
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(bookmarks, key = { it.id }) { bookmark ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.pdf_page_only, bookmark.page + 1),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelected(bookmark) }
                        .padding(start = 16.dp, end = 4.dp, top = 14.dp, bottom = 14.dp),
                )
                IconButton(onClick = { onDeleted(bookmark) }) {
                    Icon(
                        Icons.Outlined.Delete,
                        stringResource(R.string.pdf_delete),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun PdfAnnotationList(
    marks: List<PdfAnnotationEntity>,
    currentPage: Int,
    showNote: Boolean,
    emptyRes: Int,
    onSelected: (PdfAnnotationEntity) -> Unit,
    onDeleted: (PdfAnnotationEntity) -> Unit,
) {
    if (marks.isEmpty()) {
        EmptyMessage(emptyRes)
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(marks, key = { it.id }) { mark ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelected(mark) }
                    .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.pdf_page_only, mark.page + 1),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (mark.page == currentPage) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val quote = mark.selectedText.replace(Regex("\\s+"), " ").trim()
                    Text(
                        quote.ifEmpty { "—" },
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    // The reader's own words, never on the same line as the passage.
                    if (showNote && mark.note.isNotBlank()) {
                        Text(
                            mark.note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                IconButton(onClick = { onDeleted(mark) }) {
                    Icon(
                        Icons.Outlined.Delete,
                        stringResource(R.string.pdf_delete),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider()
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
            modifier = Modifier.padding(24.dp),
        )
    }
}

/** What the reader can do with this book, in the EPUB reader's "more" shape. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PdfMoreSheet(
    onSearch: (() -> Unit)?,
    onDisplay: () -> Unit,
    onBookInfo: () -> Unit,
    /** Takes the book and its marks off this device; there is no undo. */
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LiseurModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (onSearch != null) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    PdfMoreRow(
                        icon = Icons.Default.Search,
                        title = stringResource(R.string.reader_search),
                        subtitle = stringResource(R.string.md_more_search_detail),
                        onClick = onSearch,
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                PdfMoreRow(
                    icon = Icons.Outlined.DeleteForever,
                    title = stringResource(R.string.md_more_delete),
                    subtitle = stringResource(R.string.md_more_delete_detail),
                    onClick = onDelete,
                    danger = true,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = onBookInfo,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                    shape = RoundedCornerShape(26.dp),
                ) {
                    Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.reader_menu_book_info))
                }
                OutlinedButton(
                    onClick = onDisplay,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                    shape = RoundedCornerShape(26.dp),
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.reader_menu_reading_settings))
                }
            }
        }
    }
}

/** One panel entry: an icon in its own box, what it does, and where it leads. */
@Composable
private fun PdfMoreRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    danger: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Brightness and the three page tones a PDF can be read in. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PdfDisplaySheet(
    filterMode: Int,
    onFilter: (Int) -> Unit,
    brightness: Float,
    onBrightness: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LiseurModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.pdf_display), style = MaterialTheme.typography.titleMedium)
            ReadingBrightnessSlider(
                value = if (brightness < 0f) null else brightness,
                onChanged = { onBrightness(it ?: -1f) },
            )
            val rows = listOf(
                listOf(PdfTone.FOLLOW_APP to R.string.reader_theme_follow_system, PdfTone.SMART to R.string.pdf_smart_dark),
                listOf(PdfTone.ORIGINAL to R.string.pdf_filter_original, PdfTone.NIGHT to R.string.pdf_filter_night,
                    PdfTone.SEPIA to R.string.pdf_filter_sepia),
            )
            for (row in rows) {
                SegmentedChoiceRow(Modifier.fillMaxWidth()) {
                    row.forEachIndexed { index, (mode, label) ->
                        Segment(index = index, count = row.size, selected = filterMode == mode, onClick = { onFilter(mode) }) {
                            Text(stringResource(label))
                        }
                    }
                }
            }
        }
    }
}

/** Whole-book search, the same sheet shape the Markdown reader's search uses. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PdfSearchSheet(
    query: String,
    onQuery: (String) -> Unit,
    searching: Boolean,
    searched: Boolean,
    progress: Pair<Int, Int>,
    results: List<PdfSearchResult>,
    onSearch: () -> Unit,
    onClose: () -> Unit,
    onOpen: (PdfSearchResult) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LiseurModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.reader_search), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                label = { Text(stringResource(R.string.search_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onSearch) { Text(stringResource(R.string.pdf_search)) }
                TextButton(onClick = onClose) { Text(stringResource(R.string.pdf_close)) }
                if (searching) {
                    Text(
                        stringResource(R.string.pdf_searching, progress.first, progress.second),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            if (searched && !searching && query.isNotBlank() && results.isEmpty()) {
                Text(
                    stringResource(R.string.pdf_search_no_results),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp),
                )
            }
            val resultLabel = stringResource(R.string.pdf_search_result_page)
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                itemsIndexed(results) { _, result ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpen(result) }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                    ) {
                        Text(resultLabel.format(result.page + 1), style = MaterialTheme.typography.labelMedium)
                        Text(result.snippet, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** The few facts a PDF carries about itself: title, author, page count. */
@Composable
internal fun PdfBookInfoDialog(
    title: String,
    author: String?,
    pages: Int,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.book_details)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (!author.isNullOrBlank()) {
                    Text(
                        author,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "${stringResource(R.string.book_details_pages)}: $pages",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        },
    )
}
