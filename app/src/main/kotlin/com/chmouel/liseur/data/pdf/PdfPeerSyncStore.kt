package com.chmouel.liseur.data.pdf

import androidx.room.withTransaction

/**
 * The per-account rows in `pdfbooks.db` that describe what a server had
 * confirmed: the annotation sync states and their cursor. They are keyed by
 * the account key, so a disconnect, account switch or account rekey must
 * carry them the same way the main database's peer tables are carried
 * (RemoteAccountRepository's carryPeerState / forgetSyncPeer).
 *
 * The marks themselves stay: they are the reader's, not the server's.
 */
class PdfPeerSyncStore(private val db: PdfBooksDatabase) {
    private val dao get() = db.pdfDao()

    suspend fun forgetAccount(peerId: String) {
        db.withTransaction {
            dao.forgetAnnotationSyncPeer(peerId)
            dao.forgetAnnotationCursorPeer(peerId)
        }
    }

    suspend fun accountOccupied(peerId: String): Boolean = db.withTransaction {
        dao.countAnnotationSyncForPeer(peerId) > 0 || dao.countAnnotationCursorForPeer(peerId) > 0
    }

    suspend fun rekeyAccount(from: String, to: String): Boolean {
        if (from == to) return true
        return db.withTransaction {
            if (dao.countAnnotationSyncForPeer(to) > 0 || dao.countAnnotationCursorForPeer(to) > 0) {
                return@withTransaction false
            }
            dao.rekeyAnnotationSyncPeer(from, to)
            dao.rekeyAnnotationCursorPeer(from, to)
            true
        }
    }
}
