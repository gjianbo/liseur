# 83. Markdown anchors survive a re-render

Status: accepted

A Markdown mark is stored as a character offset into the chapter's rendered
text. That offset is correct until the chapter is rendered again, and a
chapter is rendered again whenever the renderer changes, a repair re-imports
the book, or another device produces slightly different HTML. This ADR
replaces "the offset is the anchor" with "the offset is a hint, the words are
the anchor", reusing the model the EPUB reader already runs in production.

## Context

**Three anchors, all offsets.** `MdWebView` reports and consumes three forms:

| Purpose | Form | Made at |
|---|---|---|
| A selection or a highlight | `r:<start>:<end>` | `MdWebView.kt:868` |
| A reading position | `b:<block>:<offset>` | `MdWebView.kt:954` |
| A heading | `h:<element-id>` | `MdWebView.kt:817` |

`r:` is a code-unit offset into the concatenation of every text node under
`#md-content` (`textNodes()`), `b:` is an index into `blocks()` plus a
fraction down that block. Both are cheap, and both are stable for exactly as
long as the rendered document is byte-identical.

**They do not survive a re-render.** `MdImporter.repairLocked` re-imports a
book and re-renders every chapter (`MdImporter.kt:126`). A renderer change
does the same. The offsets move with the text, so a mark drifts onto the
neighbouring sentence — silently, and only for books that were re-rendered,
which is the worst kind of bug to find.

**The fallback already exists and is the wrong shape.** `MD_APPLY_RANGES`
tries `rangeAt(anchor) || nearby(mark.text)` (`MdWebView.kt:845`), and
`nearby` is `indexOf(text)` over the whole chapter (`:801-807`). When the
offset drifts, it takes the **first** occurrence of the passage. A book that
says "the same thing" twice gets its second highlight drawn on its first
sentence.

**The EPUB reader solved this already.** `ExactLocatorAnchor`
(`reader/progress/ExactLocatorAnchor.kt`) stores a `ViewportTextAnchor` —
`cssSelector` (the block), `before` (32 code points), `highlight` (64),
`after` (32) — and re-finds it by `indexOf(before + highlight + after)`
inside that block, then maps the offset back onto text nodes with a
`TreeWalker` (`verificationScript`, `:218-268`). It is used by position sync,
BookOrbit and annotation sync today.

Its shape fits Markdown exactly: both are one scrolling HTML document, both
have the same block elements, and the script's `PAINTED_SCRIPT` guard already
handles the hidden and non-text nodes a rendered Markdown chapter contains.

**What does not carry over.** `ExactLocatorAnchor`'s public surface speaks
`Locator`. `mark`, `anchorIn` and `isExact` all take or return one, and the
only entry point that accepts a plain `WebView` — `verify(web, locator)`
(`:209`) — answers `Boolean`. A highlight needs a `Range` to paint and a
`Rect` to scroll to, so `verify` can restore a position but cannot draw a
mark.

## Decision

**Reuse the model and the algorithm; do not reuse the storage type.**

1. A Markdown anchor is the EPUB reader's `ViewportTextAnchor` four-tuple,
   stored as plain columns on `md_note`, `md_bookmark` and `md_progress`.
   No `Locator` reaches `data/markdown`: that package depends on Room and
   nothing else, and a `Locator` whose `href` names a chapter that Readium
   will never open is a lie worth keeping out of the database.
2. Locating is done by `ExactLocatorAnchor.verify(web, locator)`, called from
   the UI layer with a throwaway `Locator` built on the spot. No upstream
   file changes, and the tolerance logic stays in one place.

   Two things about that `Locator` were settled by a spike before any column
   was added (`MdAnchorSpikeTest`). Its `href` is a `Url` backed by
   `android.net.Uri`, so it refuses a bare `md/...` and needs a leading slash
   — `Url("/md/<book>/<chapter>")`. And the anchor is written with
   `ExactLocatorAnchor.mark`, not by hand: that call is what adds the
   `liseurAnchor` and `cssSelector` entries `anchorIn` looks for, so a
   hand-built `otherLocations` map that misses one of them reads back as an
   ordinary locator and silently degrades to the offset.
3. Painting a mark needs a `Range`, which `verify` does not return, so
   `MdWebView` gains one script function of its own. It follows the same
   three steps as `verificationScript` — query the block, `indexOf` the
   quote, walk the text nodes — and returns the range instead of `true`.

The offset stays as the fast path. A document that has not been re-rendered
resolves on `rangeAt` alone and never pays for a text search.

### Why not a second locator type

`docs/UPSTREAM_EDITS.md` records that syncing Markdown marks "needs a second
locator type on the server". Storing the four-tuple locally does not settle
that question, and this ADR does not claim to: the client half has to be
stable before the wire format is worth designing. When it is, the UI layer
already converts a stored anchor into a `Locator` in one function, so the
mapping is a decision about the server, not a rewrite of the client.

## Design

### Storage

`MdDatabase` goes to version 3. Every column is nullable, so a mark made
before this change keeps working: it resolves on its offset, and when that
fails, on the old whole-chapter `nearby`.

| Table | New columns |
|---|---|
| `md_note` | `selector`, `quote_before`, `quote_after` |
| `md_bookmark` | `selector`, `quote_before`, `quote_after` |
| `md_progress` | `selector`, `quote_before`, `quote_highlight`, `quote_after` |

`md_note.selected_text` and `md_bookmark.text` already hold the highlight, so
neither table repeats it. `md_progress` has no text column and carries all
four.

`MIGRATION_2_3` is ten `ALTER TABLE ... ADD COLUMN` statements. Nothing is
backfilled: an old row has no quote, and inventing one from the offset would
pin the mark to whatever the document happened to look like at migration
time.

### Capturing

`MdWebView`'s `selectionchange` handler (`:850-871`) already walks every text
node to turn the selection into `r:<start>:<end>`. The same walk yields the
block and the context:

- the block is the nearest ancestor in `blocks()`' tag set — the same list
  `blocks()` already uses (`:778-781`);
- `before` is the block's text from its start to the selection, last 32 code
  points;
- `after` is from the selection's end to the block's end, first 32.

The selection message gains `selector`, `before`, `after` beside the existing
`anchor`, `text` and coordinates. The `position` message (`:954`) gains the
same three for the first visible block.

Block selectors are built the way `ExactLocatorAnchor.CAPTURE_SCRIPT` builds
them (`:316-336`): an `id` when it is unique, otherwise a
`body > tag:nth-of-type(n)` chain. That script is private and is not
reachable from `ui/markdown`, so the function is written once in
`MdWebView`'s script and used by both messages.

### Locating

Two callers, two mechanisms, on purpose:

| Caller | Needs | Uses |
|---|---|---|
| Restore a position, verify a mark exists | yes / no | `ExactLocatorAnchor.verify(web, locator)` |
| Paint a highlight, scroll a mark into view | a `Range` | `MD_QUOTE(ref)`, the new script function |

`MD_QUOTE` returns the range or `null`. It is tried in this order, which is
the order of decreasing certainty:

1. `rangeAt(anchor)` — the offset, if the document has not changed;
2. `quoteAt(selector, before, highlight, after)` — the words, inside their
   block;
3. `nearby(text)` — the old whole-chapter search, kept for rows made before
   this change and for the case where the block selector no longer matches.

`MD_APPLY_RANGES` (`:840-849`) becomes that chain. `MD_GO` (`:817`) gains the
same chain for `r:` anchors, so opening a mark from the notebook lands on the
passage rather than on the top of the chapter.

### Position

`MdReadingState.record` (`MdReadingState.kt:31`) takes the anchor tuple and
writes it beside the chapter and the offset. Restoring (`MdReaderActivity.kt:264-266`)
passes the tuple down with the anchor; `MdWebView.jump` (`:222`) tries the
quote before falling back to `MD_GO`'s `b:` handling.

`MdReaderUiState`'s "is there a bookmark here" test (`:93`) reads the `b:`
prefix only and is unaffected.

### What stays as it is

`MdChapter.anchor` is written at import and read by nothing. It is not the
anchor this ADR is about, and it is left alone rather than repurposed.

`MdAnnotationRepository.anchorFor` (`:18-21`) hashes the passage to mint a
`noteId`. It is an identity, not a position, and stays.

## Scope

| Phase | Files | Work |
|---|---|---|
| 1 — storage and capture | `data/markdown/MdEntities.kt`, `MdDatabase.kt`, `MdAnnotationRepository.kt`, new `data/markdown/MdAnchorRef.kt`, `ui/markdown/MdWebView.kt`, `MdReaderScreen.kt`, `MdReaderUiState.kt` | Six nullable columns, `MIGRATION_2_3`, the three capture fields, `MdVisualMark` carrying them |
| 2 — locating | `ui/markdown/MdWebView.kt`, new `domain/MdAnchors.kt` | `quoteAt` and `rangeFor` in the page script, and `Locator` construction for the callers that speak Readium |
| 3 — position | `data/markdown/MdReadingState.kt`, `ui/markdown/MdReaderActivity.kt`, `MdWebView.kt` | The tuple on save and on restore |

No strings, so no locale work. No upstream file is touched, so
`docs/UPSTREAM_EDITS.md` gains no row.

## Consequences

A mark now costs three more columns and a `TreeWalker` pass on the page it
lands on, paid only when the offset misses. A mark made before this change
keeps its old behaviour exactly.

The locating script is the fork's own. If upstream later changes how it finds
a quote, the two will diverge and only the EPUB reader will benefit. That is
the price of `verificationScript` being private; the alternative is widening
an upstream file, which the isolation rule does not allow for this.

The offset is still the first thing tried, so a book that is never re-rendered
never exercises the new path. That is deliberate: this change is insurance,
and insurance that charges nothing until the day it pays is the only kind
worth buying.

## Tests

`MdAnchorSpikeTest` (new) pins the assumption the storage design rests on: a
`Locator` naming a Markdown chapter reads back as exact after a JSON round
trip, and two chapters never agree. It runs under Robolectric for `Url`
alone — `Url` is backed by `android.net.Uri` and returns null on a bare JVM,
which is the first thing the spike found.

`MdAnchorRefTest` (new, in `data/markdown`) pins the four columns and which
row reads its passage from where: a note from `selected_text`, a ribbon from
`text`, a position from `quote_highlight`; a row written before the columns
exists reads as an empty ref and still carries its passage.

`MdDatabaseMigrationTest` (new) follows `TranslationCacheMigrationTest`: a v2
row survives to v3 with its new columns null, and a row written with them
reads back.

The device check is the one this is for: highlight a sentence, change the
font size, confirm the highlight is still on that sentence; import the same
book again so every chapter is re-rendered, and confirm the highlight and the
reading position are still where they were put.
