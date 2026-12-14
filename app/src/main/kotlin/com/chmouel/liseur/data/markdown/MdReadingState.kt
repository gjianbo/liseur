package com.chmouel.liseur.data.markdown

import androidx.room.withTransaction
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.ReadingProgress
import com.chmouel.liseur.data.library.ReadingSessionRecorder
import com.chmouel.liseur.domain.FinishedOverride
import com.chmouel.liseur.domain.ReadingStatus
import com.chmouel.liseur.domain.readingStatusFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Records precise Markdown positions locally and mirrors only numeric progress to the library. */
internal class MdReadingState(
    private val bookId: String,
    private val md: MdDatabase,
    private val library: LiseurDatabase,
    private val session: ReadingSessionRecorder,
    scope: CoroutineScope,
) {
    private data class Checkpoint(
        val chapter: String,
        val anchor: String?,
        val progress: Double,
        val at: Long,
        /** The words at that place, so a re-rendered chapter still opens here. */
        val ref: MdAnchorRef,
    )
    private val checkpoints = Channel<Checkpoint>(Channel.CONFLATED)

    init {
        scope.launch {
            for (event in checkpoints) save(event)
        }
    }

    fun record(
        chapter: String,
        anchor: String?,
        progression: Double,
        ref: MdAnchorRef = MdAnchorRef(),
    ) {
        checkpoints.trySend(Checkpoint(chapter, anchor, progression, System.currentTimeMillis(), ref))
        session.onPageTurned(progression)
    }

    fun close() {
        checkpoints.close()
        session.close()
    }

    private suspend fun save(event: Checkpoint) {
        md.progress().upsert(
            MdProgress(
                bookId, event.chapter, event.anchor, event.at,
                selector = event.ref.selector,
                quoteBefore = event.ref.before,
                quoteHighlight = event.ref.highlight,
                quoteAfter = event.ref.after,
            ),
        )
        library.withTransaction {
            val url = MdShelfBridge.urlFor(bookId)
            val bookDao = library.bookDao()
            val book = bookDao.getByUrl(url) ?: return@withTransaction
            val progressDao = library.readingProgressDao()
            val current = progressDao.get(url)
            val override = FinishedOverride.fromStored(current?.finishedOverride)
            val status = readingStatusFor(event.progress, override)
            progressDao.upsert(
                (current ?: ReadingProgress(url, "{}", null, updatedAt = event.at)).copy(
                    totalProgression = event.progress,
                    updatedAt = event.at,
                    readAt = event.at,
                    peakProgression = maxOf(current?.peakProgression ?: 0.0, event.progress),
                ),
            )
            if (override == FinishedOverride.NONE && !book.finished && status == ReadingStatus.FINISHED) {
                bookDao.setFinishedAt(url, event.at)
            }
        }
    }
}
