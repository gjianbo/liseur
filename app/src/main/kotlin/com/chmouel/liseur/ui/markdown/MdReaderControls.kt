package com.chmouel.liseur.ui.markdown

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.chmouel.liseur.R
import com.chmouel.liseur.data.settings.MdFooterField

/**
 * Where the reader is, in the shape the EPUB reader's scrubber draws it.
 *
 * Three bands, measured against `ReadingProgressUi`'s panel rather than invented
 * here: a chapter title in the reading face with the book's percentage beside
 * it, the slider, then the chapter's number. A reader moves between the two
 * readers all the time, and a footer that changes height and type size under
 * the same thumb reads as a different app.
 *
 * The one thing the EPUB footer has that this cannot is a page count: a single
 * scrolling column has no pages, and the contents already have a button in the
 * bar above, so the last band is the chapter's number and nothing beside it.
 */
@Composable
internal fun MdReaderControls(
    chapterTitle: String?,
    /** Zero-based, or -1 before the contents are known. */
    chapterIndex: Int,
    chapterCount: Int,
    bookPercent: Int,
    /** How far through the chapter, 0..1. */
    chapterProgress: Float,
    /** Which of the footer's figures the reader wants; empty draws no footer. */
    fields: Set<MdFooterField>,
    onSeek: (Float) -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
) {
    // The slider follows the finger while it is dragged, and the page only moves
    // when it is let go: scrolling on every event would fight the reader's own.
    var dragging by remember { mutableStateOf<Float?>(null) }
    val shown = (dragging ?: chapterProgress).coerceIn(0f, 1f)

    if (fields.isEmpty()) return

    val showTitle = MdFooterField.TITLE in fields
    val showBook = MdFooterField.BOOK_PERCENT in fields
    val showCount = MdFooterField.COUNT in fields && chapterIndex >= 0 && chapterCount > 0
    val showSlider = MdFooterField.SLIDER in fields

    Surface(
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // The panel sits above the navigation bar rather than under
                // it, as the EPUB panel does: without this the last band's
                // button ends up on the gesture line.
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 20.dp)
                .padding(top = 16.dp, bottom = 4.dp),
        ) {
            if (showTitle || showBook) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (showTitle) {
                            Text(
                                text = chapterTitle.orEmpty(),
                                // The reading face, as the EPUB footer names its
                                // chapter: a chapter heading belongs to the book,
                                // not to the app.
                                style = MaterialTheme.typography.titleLarge,
                                fontFamily = FontFamily.Serif,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (showBook) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(R.string.reader_sync_percent, bookPercent),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (showSlider) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onPreviousChapter, enabled = chapterIndex > 0) {
                        Icon(
                            imageVector = Icons.Default.SkipPrevious,
                            contentDescription = stringResource(R.string.md_previous_chapter),
                        )
                    }
                    Slider(
                        value = shown,
                        onValueChange = { dragging = it },
                        onValueChangeFinished = {
                            dragging?.let(onSeek)
                            dragging = null
                        },
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onNextChapter,
                        enabled = chapterIndex >= 0 && chapterIndex < chapterCount - 1,
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = stringResource(R.string.md_next_chapter),
                        )
                    }
                }
            }
            // The EPUB panel's last band is a page count and a button to its
            // jump dialog. A single scrolling column has no pages, and the
            // contents already have a button in the bar above, so this band is
            // the chapter's number and nothing beside it.
            if (showCount) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.md_chapter_of, chapterIndex + 1, chapterCount),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
