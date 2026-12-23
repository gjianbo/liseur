package com.chmouel.liseur.data.markdown

import androidx.room.withTransaction
import com.chmouel.liseur.data.db.LiseurDatabase
import com.chmouel.liseur.data.db.ReadingProgress
import com.chmouel.liseur.domain.FinishedOverride
import com.chmouel.liseur.domain.ReadingStatus
import com.chmouel.liseur.domain.ReadingStatusChoice
import com.chmouel.liseur.domain.readingStatusFor

/**
 * Writes a Markdown position onto the shelf row that represents the book.
 *
 * One implementation, because there are two callers who must agree: the reader
 * saving a checkpoint, and a position arriving from another device. If those
 * two projected differently, opening the book would disagree with the shelf
 * about the same chapter — and the likeliest cause of that is a copy of this
 * arithmetic that drifted.
 *
 * The projection is deliberately small: the shelf shows a fraction, a status
 * and a "last read" time. The exact place lives in `md_progress` and is read by
 * the Markdown reader; nothing here knows about chapters.
 */
internal object MdShelfProjection {

    /**
     * Upgraded checkpoints may recover their fraction from the matching shelf
     * revision. Freeze that value before the first upload so changes to the
     * shelf cannot alter the payload of a retry.
     */
    suspend fun freezeLegacyFraction(md: MdDatabase, library: LiseurDatabase, snapshot: MdProgress): MdProgress? {
        val shelf = library.readingProgressDao().get(MdShelfBridge.urlFor(snapshot.bookId))
        return md.withTransaction {
            val current = md.progress().get(snapshot.bookId)?.takeIf { it.updatedAt == snapshot.updatedAt }
                ?: return@withTransaction null
            if (current.chapterFraction != null) return@withTransaction current
            val chapters = md.chapters().list(current.bookId)
            val index = chapters.indexOfFirst { it.chapterId == current.chapterId }
            if (index < 0) return@withTransaction null
            val fraction = shelf?.totalProgression
                ?.takeIf { shelf.readAt == current.updatedAt && it in 0.0..1.0 }
                ?.let { (it * chapters.size - index).coerceIn(0.0, 1.0) }
                ?: MdLocatorCodec.legacyChapterFraction(current)
            current.copy(chapterFraction = fraction).also { md.progress().upsert(it) }
        }
    }

    /**
     * Projects [progression] for [bookId] as of [at].
     *
     * [progression] is the whole-book fraction, not the chapter's: the shelf
     * has one number per book, and the reader's own formula is what produced
     * it (see `MdLocatorCodec.progression`).
     */
    suspend fun project(
        library: LiseurDatabase,
        bookId: String,
        progression: Double,
        at: Long,
        onlyIfNewer: Boolean = false,
    ) {
        library.withTransaction {
            val url = MdShelfBridge.urlFor(bookId)
            val bookDao = library.bookDao()
            val book = bookDao.getByUrl(url) ?: return@withTransaction
            val progressDao = library.readingProgressDao()
            val current = progressDao.get(url)
            if (onlyIfNewer && current?.readAt?.let { it >= at } == true) return@withTransaction
            val override = FinishedOverride.fromStored(current?.finishedOverride)
            val status = readingStatusFor(progression, override)
            progressDao.upsert(
                (current ?: ReadingProgress(url, "{}", null, updatedAt = at)).copy(
                    totalProgression = progression,
                    updatedAt = maxOf(current?.updatedAt ?: at, at),
                    readAt = at,
                    // A remote position can be behind the local one — the reader
                    // turned back — and the furthest a book was ever read is not
                    // something a later position may lower.
                    peakProgression = maxOf(current?.peakProgression ?: 0.0, progression),
                ),
            )
            if (override == FinishedOverride.NONE && !book.finished &&
                status == ReadingStatus.FINISHED
            ) {
                bookDao.setFinishedAt(url, at)
            }
        }
    }

    /**
     * Writes a reading-status act onto the shelf row.
     *
     * A status act is not a move: it carries the sender's progression only so
     * the payload is complete, and landing that as the reader's place would
     * undo the reason they marked the book paused. So the progress column is
     * left exactly as it is and only the choice is written — which is the same
     * thing a hand-made choice on this device writes.
     *
     * `automatic` is the withdrawal: it clears the choice and lets the stored
     * position speak again, which is what the server documents it to mean.
     */
    suspend fun applyStatus(
        library: LiseurDatabase,
        bookId: String,
        choice: ReadingStatusChoice,
        at: Long,
    ) {
        library.withTransaction {
            val url = MdShelfBridge.urlFor(bookId)
            val bookDao = library.bookDao()
            val book = bookDao.getByUrl(url) ?: return@withTransaction
            val progressDao = library.readingProgressDao()
            // A book that has never been opened has no progress row, and a
            // choice about it is still a choice: "want to read" is made before
            // anything is read. The row is created with no position, exactly as
            // the library would have made it.
            val current = progressDao.get(url)
                ?: ReadingProgress(url, "{}", null, updatedAt = at)
            val override = choice.override
            val status = readingStatusFor(current.totalProgression, override)
            progressDao.upsert(
                current.copy(
                    // The column is the enum's ordinal — see
                    // `FinishedOverride.fromStored`, which reads it back the
                    // same way.
                    finishedOverride = override.ordinal,
                    status = status.wireName,
                    updatedAt = maxOf(current.updatedAt, at),
                ),
            )
            // No "only when nothing overrides it" clause here, unlike the
            // projection: this *is* the override, and an explicit "read" is
            // exactly the case the stamp exists for.
            when {
                !book.finished && status == ReadingStatus.FINISHED -> bookDao.setFinishedAt(url, at)
                book.finished && status != ReadingStatus.FINISHED -> bookDao.setFinishedAt(url, null)
            }
        }
    }

    /**
     * Projects whatever is stored, for a book whose position just changed
     * somewhere else.
     *
     * Used after a received event is applied: the event is gone by then, but
     * `md_progress` holds the same answer, so the projection can be repeated
     * as often as a retry needs. A book with no stored position is left alone —
     * there is nothing to say about it.
     */
    suspend fun fromStored(md: MdDatabase, library: LiseurDatabase, bookId: String, remoteOnly: Boolean = false) {
        val progress = md.progress().get(bookId) ?: return
        if (remoteOnly && progress.origin != MdProgress.ORIGIN_REMOTE) return
        if (remoteOnly || progress.chapterFraction == null) {
            val projected = library.readingProgressDao().get(MdShelfBridge.urlFor(bookId))
            if (remoteOnly && projected?.readAt?.let { it >= progress.updatedAt } == true) return
            if (progress.chapterFraction == null &&
                projected?.readAt == progress.updatedAt && projected?.totalProgression != null
            ) return
        }
        val chapters = md.chapters().list(bookId)
        if (chapters.isEmpty()) return
        val index = chapters.indexOfFirst { it.chapterId == progress.chapterId }
        if (index < 0) return
        val locator = MdLocatorCodec.of(progress, chapters[index].ident)
        project(
            library = library,
            bookId = bookId,
            progression = MdLocatorCodec.progression(locator, index, chapters.size),
            at = progress.updatedAt,
            onlyIfNewer = remoteOnly,
        )
    }
}
