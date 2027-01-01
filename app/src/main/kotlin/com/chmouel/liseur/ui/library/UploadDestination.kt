package com.chmouel.liseur.ui.library
import com.chmouel.liseur.data.pdf.isPdfBook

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
    val destinationTakesIt = when {
        book.isMarkdownBook() -> canUploadBundle
        book.isPdfBook() -> false
        else -> canUploadEpub
    }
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
    hasShareableFile = !book.isMarkdownBook() && !book.isPdfBook(),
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

/**
 * The size from which sending a book stops being something the app may do
 * without asking, whatever the upload policy says.
 *
 * "Send automatically" is a standing yes to the ordinary book, not to a
 * two-hundred-megabyte file going over whatever connection happens to be
 * there. At or above this size the automatic paths ask, the same way
 * `ASK` does; a book whose file is unknown or empty is treated as large
 * rather than guessed small.
 */
internal const val UPLOAD_CONFIRM_BYTES = 20L * 1024 * 1024

/**
 * Whether [this] measured size is one the confirmation gate covers.
 *
 * A size nobody could measure is treated as large: guessing small is the
 * one answer that could send a file the reader never agreed to.
 */
internal fun Long?.isLargeUpload(): Boolean =
    this == null || this <= 0L || this >= UPLOAD_CONFIRM_BYTES

/** Whether sending [this] book must go through the confirmation dialog. */
internal fun Book.requiresUploadConfirmation(fileSizeBytes: Long? = sizeBytes): Boolean =
    fileSizeBytes.isLargeUpload()
