# 96. Read PDFs natively instead of converting them

**Status:** Accepted (fork)

## Context

The fork's owner has a handful of PDF books with no EPUB edition. Converting
them in-app was evaluated and rejected: the layout reconstruction is lossy
(mixed single/two-column pages, images floated beside wrapped text, fake-bold
lines drawn several times), and every converted book would still need its PDF
originals and a converter to maintain.

## Decision

PDF files are read directly, in their own reader:

- Rendering and text come from the platform `android.graphics.pdf.PdfRenderer`
  and its Android 15+ text APIs (`getTextContents`, `selectContent`,
  `searchText`, `gotoLinks`, `linkContents`). No third-party PDF engine is
  bundled, so the APK does not grow.
- The outline (bookmarks) and `/Info` metadata are read from the file by
  `data/pdf/PdfOutlineReader.kt`, a small pure-Kotlin parser (xref tables and
  streams, object streams, named and direct destinations, UTF-16/PDFDocEncoding
  titles). The platform exposes no outline API; reading the file's own data was
  preferred over adding an engine for two methods. Everything the parser does
  not understand degrades to "no outline", never to a failed open.
- Nothing is generated: no OCR, no heuristic table of contents. A PDF without
  an outline shows an empty Contents tab (bookmarks, highlights and notes
  still work). A PDF without a text layer (pure scan) has no selection,
  search, dictionary, translation or AI explanation; rendering, zoom,
  brightness/colour filter, page progress and bookmarks still work.
- The reader chrome is the EPUB reader's, not its own: a `TopAppBar` that
  starts hidden and comes up on a tap (back, title, search, contents,
  bookmark, more), the shared `ReadingScrubber` as the bottom panel (page
  number as position, outline entries as chapters), the shared
  `SelectionPopup`/`NoteEditor`, and a four-tab contents screen (Contents,
  Bookmarks, Highlights, Notes) laid out like the Markdown one. The page tone
  (Original/Night/Sepia) selects the same `ReaderTheme` presets EPUB and
  Markdown use, so bars, sheets and dialogs follow the page. What a PDF
  cannot do is hidden rather than shown dead: no "Aa" typography action, no
  read-aloud or auto-scroll rows in the more sheet, no chapter step buttons
  when there is no outline. Brightness and tone live under the more sheet's
  settings button.
- PDF books live in their own Room database (`pdfbooks.db`: `pdf_book`,
  `pdf_progress`, `pdf_bookmark`, `pdf_annotation`) and their own directories
  (`filesDir/pdf/`), registered on the normal shelf as stub rows with
  `url = "pdf:<sha256>"` and `source = "pdf"`, the same bridge pattern as
  Markdown. They are excluded from EPUB upload, backup and sync paths.
- Progress is projected onto `reading_progress` the same way Markdown does
  (`locatorJson = "{}"`, whole-book fraction). The scrubber and the shelf use
  the same page scale. The first page is 0% and the last 100%. A single page
  reaches 100% when rendered. Pan offsets only affect viewport restoration.
  The first successful render starts foreground timing through the existing
  `ReadingSessionManager`. A failed page can be retried or skipped without
  overwriting the last readable position.

## Consequences

- PDF notes, highlights and progress stay local; syncing them would need a new
  sync record type.
- Selection is single-page. Text accuracy on OCR-layer PDFs equals the OCR
  quality. Pure scans have no text interaction.
- If an unsupported outline structure appears, either extend the parser or
  swap it for Legere PDFium (Apache-2.0, ~5.2 MB of arm64 native libraries)
  behind the same reader; the reader does not depend on the parser's internals.
