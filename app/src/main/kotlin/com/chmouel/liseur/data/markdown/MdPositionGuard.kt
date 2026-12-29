package com.chmouel.liseur.data.markdown

/**
 * Decides which page reports of one open Markdown reader are the reader's own
 * reading position, and which stored position should move the open page.
 *
 * A freshly opened page reports where it landed: the first chapter for a book
 * with no stored place, or the stored place itself. That report is the page
 * settling, not the reader moving. Storing it would stamp a newer `updated_at`
 * on the default place and hide a position arriving from another device.
 */
class MdPositionGuard {

    /** What one page report means for the stored position. */
    enum class Report {
        /** The page reports the place it already settled on; nothing to store. */
        SAME_PLACE,

        /** First settle on the default place of a book with no stored position; nothing to store. */
        SETTLED_DEFAULT,

        /** First settle on a stored place; refresh the reading session without storing. */
        SETTLED_RESTORED,

        /** The reader moved to a new place; store it as a local page turn. */
        RECORD,
    }

    private var awaitingSettle = true
    private var restoredOnSettle = false
    private var followedRemoteAt: Long? = null
    private var lastPlace: String? = null

    /** The reader opened at [stored], or at the default place when it is null. */
    fun opened(stored: MdProgress?) {
        awaitingSettle = true
        restoredOnSettle = stored != null
        followedRemoteAt = stored?.takeIf { it.origin == MdProgress.ORIGIN_REMOTE }?.updatedAt
        lastPlace = null
    }

    /** The reader chose a chapter or a jump themselves. */
    fun readerMoved() {
        awaitingSettle = false
        restoredOnSettle = false
        lastPlace = null
    }

    /**
     * A stored position was written by another device.
     *
     * Returns true when [stored] is a new remote place the open page has not
     * been placed at yet; the caller moves the page there and treats its next
     * report as the page settling. [alreadyHere] says the page already shows
     * the chapter and anchor [stored] names.
     */
    fun onStored(stored: MdProgress, alreadyHere: Boolean): Boolean {
        if (stored.origin != MdProgress.ORIGIN_REMOTE) return false
        if (stored.updatedAt == followedRemoteAt) return false
        followedRemoteAt = stored.updatedAt
        if (alreadyHere) return false
        awaitingSettle = true
        restoredOnSettle = true
        lastPlace = null
        return true
    }

    /** Classifies a page report at [chapterId] and [anchor]. */
    fun onReport(chapterId: String, anchor: String): Report {
        val place = if (anchor.isBlank()) null else "$chapterId\n$anchor"
        if (awaitingSettle) {
            awaitingSettle = false
            lastPlace = place
            return if (restoredOnSettle) Report.SETTLED_RESTORED else Report.SETTLED_DEFAULT
        }
        if (place != null && place == lastPlace) return Report.SAME_PLACE
        lastPlace = place
        return Report.RECORD
    }
}
