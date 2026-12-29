package com.chmouel.liseur.data.markdown

import android.database.sqlite.SQLiteConstraintException
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.library.ReadingSessionRecorder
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
        val chapterFraction: Double,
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
        chapterFraction: Double,
        ref: MdAnchorRef = MdAnchorRef(),
    ) {
        checkpoints.trySend(Checkpoint(chapter, anchor, progression, chapterFraction, System.currentTimeMillis(), ref))
        session.onPageTurned(progression)
    }

    fun close() {
        checkpoints.close()
        session.close()
    }

    private suspend fun save(event: Checkpoint) {
        // The book can be deleted while a checkpoint is still in flight: the
        // shelf row goes, `forgetBooks` takes the rows with it, and md_progress
        // holds a foreign key back to md_book. Writing anyway throws, and the
        // loop below has no handler, so that exception would take the process
        // down with it. A position for a book that is gone has nowhere to go.
        if (md.books().get(bookId) == null) return
        try {
            val current = md.progress().get(bookId)
            // A report at the remote place already stored is not a page turn.
            if (current != null && current.origin == MdProgress.ORIGIN_REMOTE &&
                current.chapterId == event.chapter && event.anchor != null && current.anchor == event.anchor
            ) {
                return
            }
            md.progress().upsert(
                MdProgress(
                    bookId, event.chapter, event.anchor, event.at,
                    selector = event.ref.selector,
                    quoteBefore = event.ref.before,
                    quoteHighlight = event.ref.highlight,
                    quoteAfter = event.ref.after,
                    chapterFraction = event.chapterFraction,
                ),
            )
        } catch (_: SQLiteConstraintException) {
            // The book went between the check above and this write. Same
            // outcome as the check, and still not worth a crash: the rows of a
            // deleted book are gone and its position has nowhere to live.
            return
        }
        // One implementation, shared with the position arriving from another
        // device: two copies of this arithmetic would eventually disagree
        // about the same chapter.
        MdShelfProjection.project(library, bookId, event.progress, event.at)
    }
}
