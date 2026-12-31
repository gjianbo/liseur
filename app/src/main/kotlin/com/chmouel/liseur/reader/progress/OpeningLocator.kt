package com.chmouel.liseur.reader.progress

import org.readium.r2.shared.publication.Locator

/**
 * Where to reopen a book at before its whole-book positions have been
 * computed.
 *
 * Everything [ResourceAnchor.resumeTarget] can say without the position
 * index: an exact anchor, a resource-relative place, or a saved locator
 * that is in this spine. Only the last rung — a bare whole-book
 * percentage — needs the index, and it answers null here so the caller
 * knows to build it first.
 *
 * Building the index reads every chapter's size, which is slow on a large
 * book. A book that was read before has a locator at the rungs above, so
 * its first page does not have to wait for the count.
 */
internal fun openingLocatorWithoutPositions(
    saved: Locator?,
    totalProgression: Double?,
    readingOrder: Collection<String>,
): Locator? = ResourceAnchor.resumeTarget(saved, totalProgression, readingOrder) { null }
