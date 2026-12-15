package com.chmouel.liseur.ui.markdown

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.chmouel.liseur.data.settings.MdFooterField
import com.chmouel.liseur.reader.chrome.GoToOpening
import com.chmouel.liseur.reader.chrome.ReadingScrubber
import com.chmouel.liseur.reader.progress.BookChapter
import com.chmouel.liseur.reader.progress.ReaderProgress
import kotlin.math.roundToInt

/**
 * The EPUB reader's own bottom panel, fed from a Markdown book's chapter
 * positions instead of Readium's page list.
 *
 * A Markdown chapter has no Readium positions: it is one scrolling column, and
 * its place is the chapter's index plus a fraction of it. The panel needs an
 * integer position and a total, so those two are synthesised from the chapter
 * list: [POSITIONS_PER_CHAPTER] places to a chapter, the reader's place the
 * chapter index times that plus its fraction. That is enough for every band of
 * [ReadingScrubber] to work as it does in the EPUB reader — the chapter ticks,
 * the snap, the chapter step buttons and the paper-themed panel come with the
 * shared composable.
 *
 * [MdFooterField] keeps its four switches: each one is handed to the shared
 * panel's optional band flags. The page number is the one band a Markdown
 * book has no answer for — a scrolling chapter has no pages — so it is off.
 */
private const val POSITIONS_PER_CHAPTER = 100

@Composable
internal fun MdReaderScrubber(
    state: MdReaderUiState,
    /** How far through the chapter on screen, 0..1. */
    chapterProgress: Float,
    /** Which of the footer's figures the reader kept; empty draws no footer. */
    footerFields: Set<MdFooterField>,
    onSeekFraction: (Float) -> Unit,
    onSelectChapter: (String) -> Unit,
    /** A chapter step: the reader asked for the chapter beside this one, so it may turn. */
    onChapterTurn: (Boolean) -> Unit,
    onGoTo: (GoToOpening) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (footerFields.isEmpty()) return
    val chapters = state.chapters
    val chapterIndex = chapters.indexOfFirst { it.chapterId == state.currentChapterId }
    val totalPositions = (chapters.size * POSITIONS_PER_CHAPTER).coerceAtLeast(1)
    val position = if (chapterIndex >= 0) {
        chapterIndex * POSITIONS_PER_CHAPTER +
            (chapterProgress * POSITIONS_PER_CHAPTER).toInt().coerceIn(0, POSITIONS_PER_CHAPTER - 1) + 1
    } else {
        1
    }
    val progress = ReaderProgress(
        position = position,
        totalPositions = totalPositions,
        totalProgression = state.position.toFloat().coerceIn(0f, 1f),
        chapterTitle = state.currentTitle ?: state.title,
        minutesLeftInChapter = 0,
        minutesLeftInBook = 0,
        positionsLeftInChapter = null,
        isSpeedMeasured = false,
    )
    val namedChapters = remember(chapters) {
        chapters.mapIndexed { index, chapter ->
            BookChapter(
                title = chapter.title,
                firstPosition = index * POSITIONS_PER_CHAPTER + 1,
                lastPosition = (index + 1) * POSITIONS_PER_CHAPTER,
            )
        }
    }
    val ticks = remember(chapters.size, totalPositions) {
        chapters.indices.drop(1).map { index ->
            (index * POSITIONS_PER_CHAPTER).toFloat() / (totalPositions - 1)
        }
    }
    ReadingScrubber(
        progress = progress,
        theme = state.theme,
        chapterTicks = ticks,
        namedChapters = { namedChapters },
        titleAtPosition = { at -> chapters.getOrNull((at - 1) / POSITIONS_PER_CHAPTER)?.title?.takeIf { it.isNotBlank() } },
        positionAtProgression = { value ->
            1 + (value.coerceIn(0f, 1f) * (totalPositions - 1)).roundToInt()
        },
        onSeek = seek@{ target ->
            val index = ((target - 1) / POSITIONS_PER_CHAPTER)
                .coerceIn(0, chapters.lastIndex.coerceAtLeast(0))
            val chapter = chapters.getOrNull(index) ?: return@seek false
            when {
                chapter.chapterId == state.currentChapterId -> {
                    onSeekFraction(((target - 1) % POSITIONS_PER_CHAPTER) / POSITIONS_PER_CHAPTER.toFloat())
                    true
                }
                // A step button lands on the first place of the chapter beside
                // this one. Give that the reader's page-turn motion, as the old
                // footer's chapter arrows did; a slider drop anywhere else is a
                // plain jump.
                chapterIndex >= 0 && target == index * POSITIONS_PER_CHAPTER + 1 &&
                    (index == chapterIndex + 1 || index == chapterIndex - 1) -> {
                    onChapterTurn(index > chapterIndex)
                    true
                }
                else -> {
                    onSelectChapter(chapter.chapterId)
                    true
                }
            }
        },
        settlePlace = {},
        positionNow = { position },
        onGoTo = onGoTo,
        showTitle = MdFooterField.TITLE in footerFields,
        showChapterCount = MdFooterField.COUNT in footerFields,
        showPercent = MdFooterField.BOOK_PERCENT in footerFields,
        showSlider = MdFooterField.SLIDER in footerFields,
        showPageLabel = false,
        modifier = modifier,
    )
}
