# 94. A settings backup carries Markdown books

Status: accepted

The settings backup described the reader's library completely except for the
books the fork renders itself: a Markdown book is rows in `mdbooks.db` plus a
source tree, and none of that was in the archive. This puts the book, its
place, its marks and its sessions in the same file an EPUB travels in, so one
backup restores one library.

## Context

Format 8 of the archive holds settings, fonts, `annotations.json`,
`positions.json`, `companion.json`, `translations.json`, `sessions.json` and
`books.json` with one entry per book file (`books/<sha256>.epub`). Two
decisions shaped the library first: Markdown books live in their own database
(ADR 83's neighbour decision) and their marks already travel in the shared
annotation file (ADR 84).

What was missing was the book itself. On a new phone a restore brought the
reader their Markdown highlights and their reading position and then had no
book to put them on: `md_note` and `md_progress` have a foreign key to
`md_book`, and the bundle that would satisfy it was never written.

## Decision

**One archive, two kinds of book.** The type is carried per record in
`books.json`, as `kind`, absent meaning EPUB — an archive written before this
change reads exactly as it did. The entry name follows from it:
`books/<sha256>.epub` for an EPUB, `books/<sha256>.mdz` for the bundle
`MdBundleExporter` writes. The digest and the kind together name an entry,
because the same bytes can, in principle, be both.

The other four files split by what they can describe:

| File | EPUB | Markdown |
|---|---|---|
| `positions.json` | Readium locators | — (no locator, ADR 83) |
| `md_positions.json` | — | `chapter_id` + `anchor` + selector and its quotes |
| `annotations.json` | `annotations` rows | `md_note` / `md_bookmark`, routed by the `md:` prefix (ADR 84) |
| `sessions.json` | `book_url` | the same, under its `md:` url |

**The restore routes by kind, then merges the aliases.** `books.restore()`
takes the EPUB records, `markdown.restore()` the ones marked `MARKDOWN`, and
`aliases = bookOutcome.aliases + markdownOutcome.aliases` is what annotations,
positions and sessions are keyed through. One map, because from the restore's
point of view a book that changed its url is a book that changed its url,
whichever reader opens it.

## Design

**One budget for both kinds.** A restore prices every `books.json` entry
against a single `MAX_BOOKS_TOTAL_BYTES` and a single `MAX_BOOK_FILES`; the
export has to spend the same one. The prepares therefore run in order — EPUB,
then Markdown with `maxBooksTotalBytes - epubBytes` and `MAX_BOOK_FILES -
epubEntries` — so the two cannot between them exceed what the restore will
accept. Preparing each kind against the whole allowance is the failure worth
naming: the export reports success, and the restore answers `TOO_LARGE` for an
archive this device wrote itself. `SettingsBackupMixedRoundTripTest` pins it
with a budget of exactly the EPUB's size.

**The preview counts both.** `bookCount` is EPUB, `mdBookCount` is Markdown,
`booksToImport` and `mdBooksToImport` likewise, and `positionCount` adds the two
position files: a reader choosing what to restore is told "1 本书 — 1 本
Markdown 书", not one number that hides half the archive.

**What is deliberately not carried.** `md_explain_answer` is derived from a
book plus a question and can be asked again; the `md_sync_*` cursors and
`md_sync_pushed` belong to one account and one device. The bundle carries
`md_chapter`, `md_asset` paths and the source tree, so a restored book re-renders
without the original zip.

## Consequences

A Markdown book may have a source-derived or legacy book id that is different
from the bundle fingerprint. Restore preserves the id from `books.json` for a
new copy. When retaining a unique local copy with a different id, restore maps
both the book and its chapters by source path. The backup's optional chapter ids
are not written into the ordinary sync bundle; older backups resolve the
chapter ids from the archived book id and path. A missing chapter makes a mark
unavailable rather than a duplicate. The shelf uses the final exact position
even when it is newer than the one in the archive.

An EPUB does not preserve its original local URL — the
archive holds bytes, not a path, so the restore writes the file under
`files/books/<sha256>.epub` and records the alias from the archived url to that
one. That is not a defect in the restore: it is why anything comparing archived
urls with restored ones has to compare through the alias (a check that compares
`file:///…/files/en.epub` with `file:///…/files/books/<sha>.epub` will report a
mismatch on a successful restore).

The annotation backup's Markdown half is the seam that moves if this changes:
`AnnotationBackupRepository.markdown` is null when there is no Markdown reader,
and the export then writes EPUB marks only, as before.

## Tests

`SettingsBackupMarkdownTest` — one Markdown book: the candidate list, the
archive (`.mdz`, `kind`, `md_positions.json`), and the round trip onto a wiped
reader, marks included.

`SettingsBackupMixedRoundTripTest` — one EPUB and one Markdown book in one
archive: two `books.json` records and two entries, one of each extension, the
preview counting each kind, both books back after the wipe with their places,
marks and sessions keyed to the urls they now have, and the export failing
`TOO_LARGE` rather than writing an archive the restore would refuse.

`MdBackupRoundTripTest`, `MdAnnotationBackupTest` — the mark-level round trip
(ADR 84) still the same, now reached through the shared file.
