// FORK(gjianbo/liseur): adopts a PDF downloaded from a remote catalog into the PDF shelf.
package com.chmouel.liseur.data.pdf

import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.BookDao
import com.chmouel.liseur.data.db.DownloadState
import com.chmouel.liseur.data.library.BookRemoval

/**
 * Replaces the catalog row a PDF download started from with the `pdf:<sha256>`
 * shelf row the PDF reader opens.
 *
 * The catalog row's identity and catalog fields move onto the PDF row, so the
 * catalog still recognises the book, the browse screen lists it as held, and
 * position and annotation sync resolve it the same way as a PDF imported by
 * hand. Returns the PDF shelf URL, or null when the catalog row vanished or was
 * relinked while the download was finishing; then nothing is changed.
 */
internal suspend fun adoptDownloadedPdf(
    bookDao: BookDao,
    bookRemoval: BookRemoval,
    catalogUrl: String,
    expectedRemoteUuid: String,
    entity: PdfBookEntity,
): String? {
    val pdfUrl = PdfShelfBridge.urlFor(entity.bookId)
    var adopted: String? = null
    bookRemoval.together {
        val catalog = bookDao.getByUrl(catalogUrl) ?: return@together
        if (catalog.remoteUuid != expectedRemoteUuid) return@together
        val existing = bookDao.getByUrl(pdfUrl)
        bookDao.upsert(pdfShelfRow(catalog, existing, entity))
        bookRemoval.deleteByUrls(listOf(catalogUrl))
        adopted = pdfUrl
    }
    return adopted
}

/** The shelf row for a PDF that arrived through a catalog download. */
internal fun pdfShelfRow(catalog: Book, existing: Book?, entity: PdfBookEntity): Book {
    val pdfUrl = PdfShelfBridge.urlFor(entity.bookId)
    if (existing != null) {
        return catalog.copy(
            id = existing.id,
            url = pdfUrl,
            coverPath = existing.coverPath ?: entity.coverPath,
            source = existing.source,
            addedAt = existing.addedAt,
            lastOpenedAt = existing.lastOpenedAt,
            localUri = null,
            downloadState = DownloadState.DOWNLOADED,
            downloadedAt = null,
            fileModifiedAt = null,
            workId = existing.workId,
            identityAuthor = existing.identityAuthor,
            finishedAt = existing.finishedAt,
            archivedAt = existing.archivedAt,
            hiddenAt = existing.hiddenAt,
            fileTitle = existing.fileTitle,
            fileAuthor = existing.fileAuthor,
            fileSeriesName = existing.fileSeriesName,
            fileSeriesIndex = existing.fileSeriesIndex,
            seriesChecked = existing.seriesChecked,
            fileMetadataChecked = existing.fileMetadataChecked,
            linkGeneration = existing.linkGeneration,
            userTitle = existing.userTitle,
            titleOverridden = existing.titleOverridden,
            userAuthor = existing.userAuthor,
            authorOverridden = existing.authorOverridden,
            userDescription = existing.userDescription,
            descriptionOverridden = existing.descriptionOverridden,
            userCoverPath = existing.userCoverPath,
            userCoverSha256 = existing.userCoverSha256,
            coverOverridden = existing.coverOverridden,
        )
    }
    return catalog.copy(
        id = 0,
        url = pdfUrl,
        coverPath = entity.coverPath,
        source = PdfShelfBridge.SOURCE,
        localUri = null,
        downloadState = DownloadState.DOWNLOADED,
        downloadedAt = null,
        fileModifiedAt = null,
        workId = null,
        identityAuthor = null,
        fileTitle = null,
        fileAuthor = null,
        fileSeriesName = null,
        fileSeriesIndex = null,
        seriesChecked = false,
        fileMetadataChecked = false,
    )
}
