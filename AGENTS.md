# Liseur: agent instructions

Liseur is an open-source Android EPUB reader (Kotlin, Jetpack Compose,
Readium Kotlin Toolkit) with local shelves and optional calibre-web, Komga,
BookOrbit and liseur-sync connections. It ships on F-Droid, so every change
must stay FOSS-compatible.

This file holds only what you need before changing code.
[DEVELOPER.md](DEVELOPER.md) has the detailed rules (architecture,
protocols, sync invariants, reader behavior, testing, releases, F-Droid);
`docs/adr/` has the reasoning behind decisions. Read the relevant
DEVELOPER.md section before touching that area.

## Build and validation

Use the Gradle wrapper (JDK 17), never a system Gradle:

```bash
./gradlew testPlayDebugUnitTest
./gradlew lintPlayDebug
./gradlew assemblePlayDebug
make check   # tests, lint and builds, when a change spans them
```

- Two flavors: `foss` (F-Droid, GitHub) and `play` (Google Play). Read
  aloud, translation and the companion on-device or on a user-listed
  server are in both. Code that calls Gemini or ML Kit goes only in
  `app/src/play/`, because F-Droid builds `foss` and must find none of it
  ([details](DEVELOPER.md#building)).
- Build, test and lint only `play` day to day. Run the `foss` tasks too
  (`make test`, `make lint`, `make build-all` or `make check`) before a
  release, or when a change touches `app/src/foss/`, flavor wiring or
  anything else that could break that build.
- Dependencies live in `gradle/libs.versions.toml`. AGP 9 supplies Kotlin;
  adding `org.jetbrains.kotlin.android` breaks the build.
- Pull request CI runs only policy checks; the full build runs on `main`
  and in the pre-push hook. When a PR needs it in CI (something local
  checks could not cover, or an R8/release-build risk), add the label
  with `gh pr edit <number> --add-label full-ci`; every later push builds
  in full until `gh pr edit <number> --remove-label full-ci`. Leave it off
  by default.
- Install the pre-push hook once with
  `pre-commit install --hook-type pre-push`. It runs tests, lint and the
  release build; skip it with `git push --no-verify` only deliberately.
- Emulator and end-to-end checks: [DEVELOPER.md](DEVELOPER.md#testing).

## Emulators and real phones

- `make emulator` starts the emulator in the background; `make run-bg`
  builds, installs and launches without scrcpy.
- Emulators are disposable: install, wipe, seed, rotate, drive with `adb`
  and write test data with `run-as` freely. Pass `SERIAL=` or `adb -s`
  when several devices are attached.
- IMPORTANT: any serial that is not `emulator-*` is a real phone holding
  someone's library. Ask before installing over, uninstalling, clearing or
  editing its database. `make dev-install` uses the separate
  `com.chmouel.liseur.dev` package, so it is safe for the real app's data,
  but announce it.
- To check AI translation or OpenAI-compatible read aloud, run
  `make ai-stub`, point the app at `http://10.0.2.2:8765/v1`, and read
  what it sent from `tmp/ai-stub/requests.jsonl` or `/_stub/requests`.
  When the stub lacks something, extend `hack/ai-stub` and
  `hack/test-ai-stub` in the same change instead of writing a throwaway
  one ([details](DEVELOPER.md#ai-services-on-the-emulator)).

## Repository workflow

- Preserve unrelated worktree changes; touch only files the task needs.
- Ask before committing, amending, rebasing, resetting, force-pushing, or
  creating releases or tags. Add no `Co-authored-by` or AI trailers.
- Keep PostHog and Play Console links, project ids and crash report ids
  out of issues, PRs, commits and review replies. Quote the retraced stack
  and counts instead.
- Keep non-trivial logic pure and JVM-testable. Use the manual
  composition root, `ViewModel` + `StateFlow`, Room, DataStore and the
  existing package boundaries. Blocking network calls run on
  `Dispatchers.IO` inside the blocking client.
- UI changes follow the screenshot and PR guidance in
  [store assets](DEVELOPER.md#store-assets) and
  [releasing](DEVELOPER.md#releasing).
- Put standalone manual reproducers and browser/fixture verification
  scripts that do not belong in Gradle unit tests under
  `hack/reproducer/` (not top-level `hack/`). They are throwaway/manual
  helpers and do not need to be linted.
- Build segmented rows with `SegmentedChoiceRow`/`Segment` so labels that
  wrap do not make buttons uneven. Check other side-by-side button rows
  in Czech at a large font scale ([details](DEVELOPER.md#covers-ui-and-dependencies)).
- Keep DEVELOPER.md tight: rules, commands and invariants. When an ADR
  already explains a decision, link it instead of restating its
  rationale, history or examples.

## Finishing work

- Before reporting a code change done, run a real check that exercises
  it: the focused unit test, lint or build for the touched flavor, or the
  emulator for reader and UI behavior. A check that failed to start does
  not count. If none can run here, say which one you skipped and why.
  Docs-only changes need no Gradle run.
- Carry multi-part work through to the end. Stop to ask only when you
  are blocked or before a risky step (a real phone, git history, a
  release).
- When the request is done and checked, stop and report. Add tests only
  where they protect the changed behavior; suggest other tests, docs or
  refactors at the end instead of making them. Run extra review rounds or
  reviewer sub-agents only when asked.
- When asked for a plan, ideas or options, give them and wait before
  changing files.

## Constraints

- Dependencies must be FOSS and come from Maven Central or Google's Maven.
  No `readium-lcp`, proprietary blobs, automatic tracking, Google Play
  services or unapproved network endpoints. The PostHog Android SDK is an
  explicit exception in both builds: reporting defaults off in `foss` and
  requires opt-in, while `play` defaults on; keep its event allowlist and
  privacy docs in sync (`docs/POSTHOG.md`). ML Kit (`com.google.mlkit:translate`)
  remains Play-only via `playImplementation` under `app/src/play/`, with whatever it brings
  (Play services client libraries, Firebase, datatransport, model
  downloads, diagnostics, attribution assets). It must never reach
  `foss`, and anything that widens what it sends must update
  `docs/PRIVACY.md` ([details](DEVELOPER.md#f-droid-readiness)).
- Keep `dependenciesInfo` off and `packaging.jniLibs.keepDebugSymbols` in
  `app/build.gradle.kts`: F-Droid only publishes builds it can reproduce
  byte for byte ([details](DEVELOPER.md#f-droid-readiness)).
- User-facing text goes in the English strings and, in the same change,
  French, Czech, Spanish, Russian, Italian, German, Brazilian Portuguese and
  Simplified Chinese
  (`values-b+zh+Hans`). Use `stringResource`/`pluralStringResource`, mark
  brand names `translatable="false"`, and keep Russian plural categories
  ([details](DEVELOPER.md#translations)).

## High-risk rules

These are the invariants most likely to break a change; the full list is
in [implementation invariants](DEVELOPER.md#implementation-invariants).

- Provider-specific behavior stays behind the `data/remote/` contracts
  and `RemoteRouter`; callers do not branch on `ServerKind`.
- Local reading positions are Readium locators. Merge rules live only in
  `domain/ReadingStateMerge.kt`. `updated_at` (this device wrote it) and
  `read_at` (when the reading happened) stay separate.
- liseur-sync is an append-only log. Advancing the cursor and applying
  the page it covers happen in one transaction, and ids and payloads
  derive from stored state so retries are byte-identical. No random ids,
  no `pending_ops` queue.
- Account rekeying and per-account cleanup belong in
  `RemoteAccountRepository`; a new peer-keyed table must be handled by
  both paths.
- Annotation requests persist their exact bytes before sending and replay
  those bytes. Reconcile before pushing, settle conflicts against the
  sent version, and keep annotation state when a book is removed.
- A local upload adopts the server identity without rewriting
  `books.url`; positions, annotations and sessions stay keyed by the
  local URL.
- Reader position actions refresh the current scrolled place first,
  because the Readium locator is debounced and lags. Bookmark page
  identity comes from comparing locators, never rounded page numbers.
- Reader chrome follows the page theme. Page-turn overrides, insets and
  layout-generation guards stay in the existing reader helpers.

## This fork (gjianbo/liseur)

The rules above are upstream (chmouel/liseur) and still apply. Everything
in this section is fork-specific. Remote is `git@github.com:gjianbo/liseur.git`;
upstream is `https://github.com/chmouel/liseur.git`. Do not push to upstream.

### Purpose

This fork adds a **native Markdown reader for technical ebooks** — books like
yeasy's `harness_engineering_guide` (code blocks, tables, precise section
references), not novels. Keep upstream's EPUB/Readium reader intact; the Markdown
reader is an additional path, not a replacement.

### Markdown must stay isolated from upstream code

The Markdown feature is **self-contained and additive**. This fork tracks
upstream; every upstream merge must stay conflict-light.

- Put Markdown-only code in its own package(s), e.g. `reader/markdown/`,
  `ui/markdown/`, `data/markdown/`. Do not scatter `.md` branches through
  shared EPUB/Readium files.
- Keep the Markdown book type separate from the EPUB entity all the way
  through import, library model and reader routing. Extend with a sealed type
  or a new screen; avoid `if (isMarkdown)` checks inside upstream logic.
- Registrations are the only expected edits to upstream files (a nav entry,
  a `when` branch for a new route, a repository registration in
  `AppContainer`). Keep each such edit small, marked with a short comment, and
  list them so an upstream merge can reapply them quickly. That list is
  [docs/UPSTREAM_EDITS.md](docs/UPSTREAM_EDITS.md): add a row before merging an
  edit, and re-check every row after an upstream merge.
- Never change upstream behavior to make Markdown fit. If a shared helper
  cannot serve both readers, add a Markdown-specific helper alongside it
  instead of altering the shared one.
- Do not vendor or modify Readium classes. The Markdown path uses WebView +
  HTML/CSS + a highlighter and depends on no Readium internals.

### Match the EPUB reading experience

Markdown renders differently from EPUB (see next section), but **interaction
must feel the same as the EPUB reader**:

- Same long-press behavior: selection handles, the floating action bar, and
  the same actions (highlight, note, copy, dictionary, translate/AI) in the
  same order and with the same icons/labels.
- Same reader chrome: theme (light/dark/sepia), font size, line spacing,
  margins, brightness, auto-scroll and the stats/footer where they apply.
- Same TOC drawer, search, bookmark and reading-progress affordances. Reuse
  the existing Compose components and string resources; do not build a
  parallel look-and-feel.
- When a shared action has an EPUB implementation and a Markdown one, both
  must produce the same visible result for the user. Differences belong in
  the data layer, never in the UI contract.

### Markdown book data: independent DB, mindoc-style schema

Markdown books use their **own Room database** (`mdbooks.db`), never tables in
the upstream `liseur.db` (version 91, long migration chain). Adding tables to
the main DB forces migrations and conflicts with every upstream merge. The
project already uses this pattern: `QuoteDatabase` (`quotes.db`) is kept apart
from `liseur.db` for exactly this reason — independent lifecycle, stays out of
backups/sync, needs no migration when its logic changes. Do the same here.

Follow **mindoc/BookStack document storage** (`models/DocumentModel.go`,
BookStack `models/document.go`), not a file-only index:

- `md_book`: book_id, title, author, source (`github` / `zip`), source_url,
  cover_path, chapter_count, imported_at.
- `md_chapter`: chapter_id, book_id, parent_id, order_sort, ident (original
  relative md path), title, level, `markdown` (TEXT, raw source), `html`
  (TEXT, rendered), anchor (stable DOM anchor). Store **both** markdown and
  rendered html, as mindoc stores `markdown` + `release`: reading loads html
  directly, and raw source allows re-rendering after the renderer changes.
- `md_asset`: asset_id, book_id, rel_path, file_path (filesystem), type.
  Images/attachments live on the filesystem (as mindoc/BookStack use
  `uploads/` + OSS); the DB stores only their paths.
- `md_progress` / `md_bookmark` / `md_note`: keyed by book_id + chapter_id +
  stable anchor, **never CFI** (Markdown has no Readium locator).
- DB version starts at 1 with `exportSchema = true`; DAO and registration live
  in `data/markdown/`, added to `AppContainer` with one line. Never edit
  `LiseurDatabase.kt`'s entity list or migrations.

**Markdown books must appear on the normal shelf**, with reading status
(READING / WANT_TO_READ / FINISHED …) and in reading stats. Upstream's shelf,
status and stats are hard-wired to the main DB's `books` / `reading_progress` /
`reading_session` tables and have no plug-in source. Therefore:

- Register each Markdown book as a **stub row in the main `books` table** via
  the existing `bookDao.upsert()` — no schema change, just a row. Identity is
  `url = "md:<bookId>"`; set title, author, cover_path, added_at, and
  `download_state = DOWNLOADED`. The real content stays in `mdbooks.db`.
- Do **not** hand-maintain status or stats for Markdown books: let upstream
  compute them from that stub row plus whatever progress/session rows we feed.
  The stub is the only bridge; keep it small and derived from `md_book`.
- Reader routing: opening a book whose `url` starts with `md:` goes to the
  Markdown reader instead of `ReaderActivity`. Keep this check in one place
  (the shelf's open handler) with a short comment for upstream merges.

### Notes: present upstream, but Markdown needs its own data layer

Upstream **already has notes** (`data/db/BookAnnotation.kt`, `AnnotationKind`
= HIGHLIGHT / NOTE / BOOK_NOTE / BOOKMARK, with `NoteEditor`, `NoteSheet`,
`LibraryNotesScreen`, `NotebookExport`). They cannot be reused as-is for
Markdown: their anchor is `locator_json` (Readium CFI) and they live in the
main `liseur.db`, both of which the Markdown path deliberately avoids.

- First version of the Markdown reader supports **three mark kinds**:
  paragraph note, bookmark, highlight (upstream's `NOTE` / `BOOKMARK` /
  `HIGHLIGHT`). Full-book note and export come later.
- Store them in `mdbooks.db` — `md_note` with `book_id + chapter_id + anchor`
  (stable DOM anchor, **never `locator_json`**), plus note text, highlight
  tint, selected text, chapter title and timestamps.
- **Reuse the UI** (`NoteEditor`, `NoteSheet`, the notebook screen) and the
  same long-press floating bar as EPUB — see the experience-parity rule above.
  Only the data layer (anchor + storage) is Markdown-specific; keep the
  visible result identical.
- Do not add `Markdown` branches to `BookAnnotation` or `annotations` table,
  and do not write Markdown notes into the main DB. The markdown DAO adapts
  the existing note UI to the `md_note` table.

### Translation and AI explanation are required, not optional

The reader's long-press floating bar must offer **translation** and **AI
explanation** for Markdown books too — same actions, same order, same UI as
EPUB (see the experience-parity rule). These are first-class features, not
extras to defer.

- **Translation**: upstream `ReaderTranslateMenu` / `TranslateFeature` drives
  it from the selection; `OpenAiChatClient.kt` speaks OpenAI-compatible
  `/chat/completions` with configurable base URL, key and model. Reuse this
  client and UI. The selection text comes from the WebView's
  `window.getSelection()` (browser-generic), so it works for Markdown; only
  the Readium-specific `stillShows(nav)` guard needs a Markdown equivalent.
- **AI explanation / companion**: upstream companion answers from the text of
  chapters already read, but **13 companion files reference `locator`** — it
  is tied to the EPUB position model. For Markdown, feed it the chapter's
  markdown/html text and the stable `chapter_id + anchor` instead of a
  locator. Keep the same Ask/Explain sheet and the same streaming behavior.
- Do not hardcode a provider or model (see the AI services rule below). The
  API key stays in user-entered settings or server-side, never logged or
  committed.
- Verify on real yeasy books: select a code block or a Mermaid diagram's
  source, translate it, and ask for an explanation — the answer must reflect
  the technical content, not a stripped/garbled passage.

### Rich content must render, not show as source

yeasy's books are technical: `harness_engineering_guide` has **101 Mermaid
blocks** and `ai_beginner_guide` has **59**, plus LaTeX math, tables and code
fences. These are core content, not decoration — losing them is a defect.

- **Mermaid (flowcharts, mind maps, diagrams)**: pandoc outputs these as
  `<pre class="mermaid">…</pre>`. The WebView must load Mermaid.js and render
  every such block into an SVG. Never leave raw `graph TD` / `flowchart` source
  visible. Bundle the renderer locally for F-Droid (no CDN, no network).
- **Math**: pandoc keeps TeX as source (`$$…$$`, `\frac`, `\begin{}`). Bundle
  KaTeX locally and render inline + block math. Do not show `\frac` literals.
- **Tables, code fences, images**: render as real tables, syntax-highlighted
  code (code fences are pervasive), and images from `md_asset.file_path`.
  Test with `harness_engineering_guide` and `ai_beginner_guide` specifically.
- The mindoc `html` column must contain the fully renderable HTML for all of
  the above; either pre-render Mermaid/math during import, or store the source
  markers intact and render in the WebView — pick one and document it, but
  never strip the markers. Do not save an `html` that has lost the diagram.
- Renderers are FOSS, bundled from Maven/local assets, and must not break the
  F-Droid build (see upstream constraints above).

### The Markdown reader is intentionally not EPUB

Technical ebooks are read by lookup, not by turning pages. What matters is
syntax-highlighted code, readable tables and exact anchor jumps — the "book
layout" (pagination, page turns, publisher fonts) that Readium provides is a
liability here.

- Render Markdown natively in a WebView (HTML + CSS + a highlighter). Do not
  convert `.md` to EPUB just to make it open in the Readium reader: that
  changes the rendering into a "book" and loses code fences/table styling.
- The Readium locator/CFI invariants above (positions, bookmarks, annotations)
  describe the EPUB path. The Markdown path has no CFI; if it needs positions
  or highlights, key them to stable DOM ids or section anchors, never to
  rounded scroll percentages alone.
- Reuse the reader chrome (theme, font size, spacing) and the AI/dictionary
  selection bridge where practical. The JS selection code in
  `reader/DictionarySelection.kt` is browser-generic; only its
  `stillShows(nav: EpubNavigatorFragment)` guard is Readium-specific.

### Converting a GitBook markdown tree to EPUB

`tools/gitbook2epub.py` (pandoc 3.8+, no third-party Python libs) converts a
GitBook-style book to a single EPUB when a real EPUB is wanted — for sharing,
for other readers, or as a fallback. Rules:

- Follow `SUMMARY.md` order and heading levels; use `--split-level=2` so each
  chapter is its own xhtml (a single multi-megabyte xhtml breaks readers).
- Rewrite `.md` cross-links to EPUB anchors (`#...`), including `../` paths.
- Copy images/assets into a temp dir and run pandoc with that dir as cwd;
  catch both markdown `![](...)` and HTML `<img src="...">` (GitBook READMEs
  use the latter for covers).
- Verify the output before handing it over: spine count, TOC entries, internal
  anchors, code blocks, embedded images, and zero empty bodies.

### AI and dictionary services

Keep the AI config the user already relies on instead of rewriting it:

- `translate/OpenAiChatClient.kt` speaks OpenAI-compatible `/chat/completions`
  with configurable base URL, API key and model. Point it at the user's own
  provider (e.g. SiliconFlow / DeepSeek); do not hardcode a vendor.
- The user's provider/model names are not interchangeable across vendors —
  changing provider means changing the model name in the same change.
- API keys stay server-side or in user-entered settings only; never log or
  commit them. Keep the existing opt-in analytics and F-Droid rules above.

### Local build notes (this machine)

- Android SDK: `/Volumes/mac/android/sdk` (in `local.properties`, untracked).
  compileSdk 37 / build-tools 37.0.0 are installed.
- Use `./gradlew :app:assembleFossDebug` for a quick local build; `play`
  variants need Play-only deps. First cold build is slow (~8 min).
- The fork's working tree may carry untracked artifacts under `dist/`
  (e.g. `dist/harness_engineering.epub`); keep them untracked.
