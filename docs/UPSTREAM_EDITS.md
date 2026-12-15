# Upstream edits

Every edit this fork makes to a file that comes from
[chmouel/liseur](https://github.com/chmouel/liseur), so an upstream merge can
find them, understand them, and reapply them quickly.

[AGENTS.md](../AGENTS.md#markdown-must-stay-isolated-from-upstream-code) allows
registrations and nothing more: a nav entry, a `when` branch for a new route, a
container registration. Each one is marked in the source with a `FORK(gjianbo/liseur)`
comment that points back here. Add a row before merging an edit, and re-check
every row after an upstream merge.

## Rules

- One small edit, one row. If a row grows a paragraph, the edit is too big.
- The logic behind the edit lives in `com.chmouel.liseur.data.markdown` (or
  `ui/markdown`), never here. The upstream line should read as a question
  ("is this a book we can sync?") rather than as Markdown knowledge.
- After an upstream merge, re-run the check in the row. A silently dropped edit
  usually shows up as a wrong list, not as a crash.

## Edits

### 1. Sync skips Markdown books

| | |
|---|---|
| File | `app/src/main/kotlin/com/chmouel/liseur/data/liseursync/LiseurSyncPositionSync.kt` |
| Where | `sync()`/`run()`, where the book list is built from `bookDao` |
| Import | `com.chmouel.liseur.data.markdown.isMarkdownBook` |
| Marker | `FORK(gjianbo/liseur)` above the line |

The list of books to sync gains `.filterNot { it.isMarkdownBook() }`.

**Why.** `MdShelfBridge` registers a Markdown book on the upstream shelf as a
`md:<bookId>` stub with `downloadState = DOWNLOADED`, so the library lists and
sorts it. That same flag makes `Book.openableUrl` non-null, and the sync peer
reads exactly that to decide a book is worth naming. A stub has no file to
hash and no remote identity, so `WorkResolver` would fall back to the `ta:`
identifier — title and author alone — and:

- `POST /v1/works/resolve` would match or create a work for it. The server
  matches `ta:` by `fold(title)|fold(author)`, so a real EPUB of the same title
  and author can be folded into that work, and the EPUB's position then lands
  on the stub's `md:` url.
- Naming spends one of `MAX_FILE_RESOLVES_PER_RUN` (25) slots. Books are ordered
  by last-read time, so a batch of freshly imported Markdown books takes the
  whole budget and no EPUB gets named at all — which reads as "sync is broken".

**What it does not fix.** Markdown reading positions, highlights, notes and
bookmarks live in `mdbooks.db` (`md_progress`, `md_note`, `md_bookmark`) and
never reach the server: liseur-sync's op carries a Readium locator, and a
Markdown book has a DOM anchor instead. Syncing those needs a second locator
type on the server, which is a separate piece of work.

**Deferred on purpose.** The Markdown reader is finished first; extending the
sync protocol comes after. Until then this filter is what keeps a half-built
Markdown book out of a server that has no way to describe it — so do not remove
it while the reader is still changing, and do not build the locator work on top
of a reader whose anchors are not settled yet.

**Check.** With a Markdown book imported and a liseur-sync account connected,
a full sync must not create a work named after it on the server, and the log
must not show `Could not read the file to fingerprint it` for a `md:` url.

### 2. The fork ships under its own application id

| | |
|---|---|
| File | `app/build.gradle.kts` |
| Where | `defaultConfig` |
| Marker | `FORK(gjianbo/liseur)` above the line |

`applicationId` is `com.hnwd.liseur`, not `com.chmouel.liseur`.

**Why.** The fork is signed with a different key from the app already on the
tablet, so `adb install -r` refuses it: Android only updates a package in place
when the signature matches. A separate id lets both live side by side, each
with its own database, DataStore and SAF grant.

**What must not change with it.** `namespace` and every Kotlin package stay
`com.chmouel.liseur` — only the id Android installs under moves. That keeps the
R8 keep rules, `BuildConfig` imports and `adb` class names valid, and the
`${applicationId}` placeholders in the manifests keep working on their own.

**Check after a merge.** `app/src/main/res/xml/shortcuts.xml` and
`app/src/dev/res/xml/shortcuts.xml` spell the target package out by hand
(`android:targetPackage`); a merge that reverts either one silently points the
launcher shortcuts at the other app. Build, then run
`aapt2 dump badging` and confirm `package: name='com.hnwd.liseur'`.

### Additional registrations

| Upstream file | Registration | Check after a merge |
| --- | --- | --- |
| `app/build.gradle.kts`, `gradle/libs.versions.toml` | Flexmark and AndroidX WebKit dependencies | Build both flavors and open a Markdown book offline. |
| `AndroidManifest.xml` | Internal Markdown importer and reader activities | Import from Add book and reopen from the shelf. |
| `AppContainer.kt` | Markdown database, importer, shelf bridge, notes, publication packager, startup shelf reconciliation, and the annotation backup's Markdown database | Reopen a restored shelf without stale entries, export a backup containing a Markdown highlight, and read one aloud. |
| `AnnotationBackupRepository.kt` | Markdown marks written into and restored out of the shared backup file | Export a backup with a Markdown highlight, then restore it; the mark returns to its chapter rather than to `annotations`. |
| `MainActivity.kt`, `LibraryScreen.kt` | ZIP and link import entries and Markdown shelf capabilities | Import an EPUB and Markdown ZIP through the same picker. |
| `BookActionLayout.kt` | File actions require a shareable file | EPUB file actions remain available and Markdown stubs hide them. |
| `ReaderActivity.kt` | A Markdown URL dispatches to the Markdown activity | Shelf and recent reading open in the correct reader. |
| `CompanionService.kt`, `CompanionServer.kt`, `ServerCompanionService.kt`, `OpenAiChatClient.kt`, `TranslationHttp.kt` | Optional streaming chat for Markdown explanations | Markdown streams and EPUB requests retain existing behavior. |
| `app/src/play/.../GeminiCompanionService.kt`, `GeminiTranslationClient.kt` | Play-only companion streaming | Play streams from Gemini when chosen and FOSS contains no Gemini code. |
| `reader/annotations/NoteSheet.kt` | Format-independent note sheet data | Open an EPUB note and a Markdown note and compare the shared controls. |
| `LicencesScreen.kt`, `res/values*/strings.xml` | Offline renderer notices and localized Markdown controls | Open the licences and exercise localized import prompts. |
| `hack/ai-stub`, `hack/test-ai-stub`, `docs/PRIVACY.md` | Markdown explanation fixtures and disclosure | Run the existing stub tests and check the documented context against the request. |
