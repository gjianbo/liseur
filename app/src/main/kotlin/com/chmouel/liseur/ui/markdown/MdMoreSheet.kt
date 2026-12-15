package com.chmouel.liseur.ui.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Subject
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.chmouel.liseur.R

/**
 * What the reader can do with the chapter in front of them.
 *
 * The shape is the EPUB reader's advanced sheet — a pill for the one switch, a
 * card of rows that open a panel, and two buttons along the bottom — because a
 * reader should not have to learn two app bars for two formats.
 *
 * Only what this reader can do is offered. Whole-book translation and the
 * companion's character index are not built for Markdown, and a row that does
 * nothing is worse than a shorter sheet. Reading aloud is: it shares the EPUB
 * reader's narration through a packaged publication (ADR 86).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MdMoreSheet(
    autoScrolling: Boolean,
    onAutoScroll: (Boolean) -> Unit,
    /** The scroll step in milliseconds: smaller is faster. */
    onSlower: () -> Unit,
    onFaster: () -> Unit,
    onRecap: () -> Unit,
    onSearch: () -> Unit,
    onBookInfo: () -> Unit,
    onSettings: () -> Unit,
    /** Reads the chapter aloud, and on through the book. */
    onReadAloud: () -> Unit,
    /** Takes the book and its marks off this device; there is no undo. */
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onAutoScroll(!autoScrolling) },
                    modifier = Modifier
                        .weight(1f)
                        .height(56.dp),
                    shape = RoundedCornerShape(28.dp),
                ) {
                    Icon(Icons.Default.SwapVert, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.reader_menu_auto_scroll),
                        fontWeight = if (autoScrolling) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
                // Speed lives beside the switch it belongs to: the footer is where
                // "slower" was, and it is full now that it says where the reader is.
                if (autoScrolling) {
                    IconButton(onClick = onSlower) {
                        Icon(Icons.Default.Remove, stringResource(R.string.reader_auto_scroll_slower))
                    }
                    IconButton(onClick = onFaster) {
                        Icon(Icons.Default.Add, stringResource(R.string.reader_auto_scroll_faster))
                    }
                }
            }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column {
                    MdMoreRow(
                        icon = Icons.Outlined.Subject,
                        title = stringResource(R.string.md_recap_action),
                        subtitle = stringResource(R.string.md_more_recap_detail),
                        onClick = onRecap,
                    )
                    MdMoreRow(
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
                MdMoreRow(
                    icon = Icons.AutoMirrored.Outlined.MenuBook,
                    title = stringResource(R.string.reader_menu_read_aloud),
                    subtitle = stringResource(R.string.md_more_read_aloud_detail),
                    onClick = onReadAloud,
                )
            }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                MdMoreRow(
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
                    onClick = onSettings,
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
private fun MdMoreRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    /** Drawn in the error colour: the one row that takes something away. */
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
