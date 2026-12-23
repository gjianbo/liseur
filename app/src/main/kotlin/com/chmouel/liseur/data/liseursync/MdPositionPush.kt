package com.chmouel.liseur.data.liseursync

import com.chmouel.liseur.data.markdown.MdDatabase
import com.chmouel.liseur.data.markdown.MdLocatorCodec
import com.chmouel.liseur.data.markdown.MdProgress

/**
 * Builds the op that sends this device's place to the account.
 *
 * Everything is read from stored state, never from the clock or from a fresh
 * render, which is what makes a retry free: the same stored position produces
 * the same `op_id` and the same payload, so the server answers `duplicate` for
 * the second copy instead of storing a second place (see [SyncOps.opIdFor]).
 *
 * The locator is the one place in this path that can be too big to send. It is
 * shrunk rather than dropped — see `MdLocatorCodec.encode` — and only a
 * position whose *path* cannot fit at all goes out as a bare fraction. That
 * still tells the other device how far through the book the reader is; it just
 * cannot say which paragraph.
 */
object MdPositionPush {

    /**
     * The op for [bookId], or null when there is nothing truthful to send.
     *
     * Null means: this book has no stored position, or its chapter is gone.
     * Sending a percentage with no chapter behind it would be a guess about
     * a book whose local shape we cannot describe, and the server would keep
     * the guess.
     */
    suspend fun op(
        md: MdDatabase,
        bookId: String,
        workId: String,
        editionSha: String?,
        deviceKey: String,
        /**
         * The snapshot the caller is about to upload. The request and the
         * confirmation must name the same bytes, so a page turn landing while
         * the request is on the wire must not leak into the op being built.
         */
        snapshot: MdProgress? = null,
    ): SyncOp? {
        if (workId.isBlank()) return null
        val progress = snapshot ?: md.progress().get(bookId) ?: return null
        val chapters = md.chapters().list(bookId)
        val index = chapters.indexOfFirst { it.chapterId == progress.chapterId }
        if (index < 0) return null

        val locator = MdLocatorCodec.of(progress, chapters[index].ident)
        return SyncOp(
            // The revision is the stored update time: the same place always
            // names itself the same way, and a newer place names itself a new
            // one.
            opId = SyncOps.opIdFor(deviceKey, workId, progress.updatedAt),
            workId = workId,
            editionSha = editionSha,
            clientTs = progress.updatedAt,
            progression = MdLocatorCodec.progression(locator, index, chapters.size),
            // Null when even the path will not fit; `SyncOps.toJson` then sends
            // the fraction on its own.
            locatorJson = MdLocatorCodec.encode(locator),
        )
    }
}
