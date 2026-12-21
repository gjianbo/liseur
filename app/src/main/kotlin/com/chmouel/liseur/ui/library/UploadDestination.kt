package com.chmouel.liseur.ui.library

import com.chmouel.liseur.data.db.Book
import com.chmouel.liseur.data.db.RemoteServer
import com.chmouel.liseur.data.markdown.isMarkdownBook
import com.chmouel.liseur.data.remote.RemoteRouter
import com.chmouel.liseur.sync.LibraryUploadTarget

/**
 * Where a book on this device could be sent.
 *
 * Only one of these can be active at a time (ADR-0078), and the server wins
 * when both are present, so a book is never routed to two places by one tap.
 */
internal sealed interface UploadDestination {
    data class Server(val accountKey: String) : UploadDestination

    data class LibrarySync(val target: LibraryUploadTarget) : UploadDestination
}

/** The active upload destination, or null when neither can take a book. */
internal fun uploadDestination(
    server: RemoteServer?,
    router: RemoteRouter,
    library: LibraryUploadTarget?,
): UploadDestination? =
    when {
        server != null -> if (canUploadTo(server, router)) UploadDestination.Server(server.accountKey) else null
        library != null -> UploadDestination.LibrarySync(library)
        else -> null
    }

/**
 * Whether the per-book action offers to send [book] to the active
 * destination.
 *
 * Two answers go in because a Markdown shelf record leaves here as a
 * gitbook bundle and everything else as an EPUB file, and a destination
 * that takes one may not read the other: only liseur-sync has a bundle
 * validator, while calibre-web, Komga and the library-sync backends take
 * an EPUB and nothing else. Sending a bundle to one of those is refused,
 * and the refusal is written down against the book for good — so the
 * action is not offered.
 *
 * The rest is the rule the sheet has always used: the book has to be
 * ours alone, and not already on its way or held by the backend.
 */
internal fun canUploadBook(
    book: Book,
    canUploadEpub: Boolean,
    canUploadBundle: Boolean,
    uploading: Boolean,
    uploadHeld: Boolean,
): Boolean {
    val destinationTakesIt = if (book.isMarkdownBook()) canUploadBundle else canUploadEpub
    return destinationTakesIt && book.livesOnlyOnThisDevice() && !uploading && !uploadHeld
}

/**
 * The upload-related fields of a book's action-sheet state.
 *
 * [canUploadBook] is the rule; `hasShareableFile` stays false for a
 * Markdown shelf record because there is no EPUB file to share. Kept
 * pure so the Markdown answers can be checked without Compose.
 */
internal fun bookActionUploadState(
    book: Book,
    canUploadEpub: Boolean,
    canUploadBundle: Boolean,
    uploading: Boolean,
    uploadHeld: Boolean,
): BookActionState = BookActionState(
    canUpload = canUploadBook(book, canUploadEpub, canUploadBundle, uploading, uploadHeld),
    hasShareableFile = !book.isMarkdownBook(),
)

/**
 * Books the offer and the ALWAYS policy leave alone: already queued, held or
 * withheld by the backend, owned by it, or added before the reader's last
 * answer. Before the reader has answered for this account nothing qualifies.
 *
 * The cutoff is what keeps a book the reader deselected in the picker from
 * being offered again on the next launch.
 */
internal fun LibraryUploadTarget.notOffered(books: List<Book>, owns: (Book) -> Boolean): Set<String> {
    if (!selectionSettled) return books.mapTo(mutableSetOf()) { it.url }
    return books
        .filter { book ->
            book.url in queued || book.url in held || book.url in withheld || owns(book) || book.addedAt < offerSince
        }
        .mapTo(mutableSetOf()) { it.url }
}

/**
 * Books the per-book action hides because the backend already has or is
 * getting them. The cutoff and withholding do not apply: tapping the action is
 * consent.
 */
internal fun LibraryUploadTarget.alreadyTaken(books: List<Book>, owns: (Book) -> Boolean): Set<String> =
    books
        .filter { it.url in queued || it.url in held || owns(it) }
        .mapTo(mutableSetOf()) { it.url }
