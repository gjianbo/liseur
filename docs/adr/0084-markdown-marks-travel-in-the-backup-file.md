# 84. Markdown marks travel in the backup file

Status: accepted

The annotation backup has one format for the whole library, and a Markdown
book's marks were not in it: they live in `mdbooks.db`, which the backup never
opened. This puts them in the same file, in the same shape, and — the part that
is easy to get wrong — brings them back out into the table they came from.

## Context

`AnnotationBackupRepository.exportContents` walked `annotationDao.all()`.
`md_note` and `md_bookmark` are in a different database (ADR 83's neighbour
decision), so a reader who had highlighted a Markdown book and restored on a
new phone got the EPUB marks back and silently lost the rest.

The notebook export had the same hole from the other side: `NotebookExport`
takes `BookAnnotation`, so a Markdown book had nothing to hand it.

## Decision

**One file, one shape, two tables.**

A Markdown mark is written as a `BookAnnotation` for exactly as long as the
file is being written or read, and stored as `MdNote`/`MdBookmark` again the
moment it lands. `md:` on the book id is what tells the two apart on the way
back in — the same prefix `MdShelfBridge` already puts on the shelf row.

The locator is where the round trip is won. Readium's `otherLocations` carries
three Markdown-only keys beside the anchor the EPUB reader understands:

| Key | Why |
|---|---|
| `liseurAnchor` + `cssSelector` | written by `ExactLocatorAnchor.mark`, so the words come back as a `ViewportTextAnchor` |
| `mdAnchor` | the offset, the fast path the reader tries first |
| `mdChapter` | which chapter of `md_chapter` the mark belongs to |

No `mdChapter` means no place to put it, so such an entry is dropped rather
than filed under a guess.

The notebook export is written separately rather than by converting first: it
orders a Markdown book by `md_chapter.order_sort` instead of a progression,
which is the better order of the two, and it has no `BOOK_NOTE` to place.

## Design

**The seam is a property, not a constructor argument.** `AnnotationBackupRepository`
gains `var markdown: MdDatabase?`, set by the container. A constructor parameter
would have broken `AnnotationBackupRepositoryTest`, which builds the repository
with four arguments and a trailing lambda — and widening an upstream test file
for a fork concern costs more than one mutable field. Null means "no Markdown
reader here", which is a real case, not a test fiction.

**Units.** `md_note.updated_at` is milliseconds, the backup speaks microseconds
because that is what liseur-sync compares at. Converted on both sides, pinned by
a test.

**A ribbon has no id.** `md_bookmark` is keyed by `(book, chapter, anchor)` and
the file needs an id, so one is derived from the same three things — the same
ribbon exports to the same id on every device, and a second import is a
duplicate rather than a copy.

**A mark for a missing book is skipped.** `md_note` has a foreign key to
`md_book`, so a mark whose book nobody imported has nowhere to live. It is
counted as already here rather than inserted and lost to a constraint; importing
the book and restoring again brings it back, and the restore is idempotent.

## Consequences

A backup now restores a Markdown book's marks into `md_note`, never into
`annotations`. Anything else would put them where the reader that made them
cannot see them, and where an EPUB of the same name could claim them.

The two export layouts are maintained in two places (`domain/NotebookExport.kt`
and `data/markdown/MdNotebook.kt`). They agree today; a change to one has to be
made to the other, which is the price of not widening a private upstream
function for five lines.

## Tests

`MdAnnotationBackupTest` — one mark's round trip: every field, the locator's
three keys, the unit conversion, and a mark with no chapter or an EPUB book id
being refused.

`MdBackupRoundTripTest` — the file: a Markdown book's marks reach
`exportContents`, a restore lands in `md_note` with `annotations` left empty, a
second restore adds nothing, and a mark whose book is gone is skipped.

`MdNotebookTest` — the exported Markdown: chapters in reading order, passages
quoted, a note's own headings demoted, bookmarks as a line.
