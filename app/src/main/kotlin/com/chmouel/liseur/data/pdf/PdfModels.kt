// FORK(gjianbo/liseur): shared models for the native PDF reader.
package com.chmouel.liseur.data.pdf

/** Document information from the PDF `/Info` dictionary. Both fields are best-effort. */
data class PdfDocumentInfo(val title: String? = null, val author: String? = null)

/**
 * One entry of the PDF outline (bookmarks).
 *
 * [pageIndex] is zero-based and resolved against the page tree; -1 means the
 * entry exists but its destination could not be resolved (shown, not jumpable).
 */
data class PdfOutlineEntry(val title: String, val pageIndex: Int, val depth: Int)

/** What [PdfOutlineReader.read] managed to learn about a file. */
data class PdfReadResult(
    val info: PdfDocumentInfo = PdfDocumentInfo(),
    val outline: List<PdfOutlineEntry> = emptyList(),
    val encrypted: Boolean = false,
    val pageCount: Int = 0,
)

/** Why an imported file was refused before it reached the shelf. */
enum class PdfRejectReason { ENCRYPTED, CORRUPT }

internal class PdfRejectedException(val reason: PdfRejectReason) : Exception(reason.name)
