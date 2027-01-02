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

### 3. Uploading a Markdown book exports it first

| | |
|---|---|
| File | `app/src/main/kotlin/com/chmouel/liseur/data/remote/BookUploadWorker.kt` |
| Where | `snapshot()`, before the book's file is opened; and the filename it sends |
| Import | `com.chmouel.liseur.data.markdown.isMarkdownBook`, `MdShelfBridge`, `MdBundleExporter` |
| Marker | `FORK(gjianbo/liseur)` above both lines |

`snapshot()` asks `isMarkdownBook()` first and, for one, returns the bundle
`MdBundleExporter` built for it; the filename becomes `.zip` through
`filenameFor(..., bundle = true)`.

**Why.** A Markdown book in the library is a `md:<bookId>` stub with no file
behind it, so the worker's normal path — open the URI, hash the bytes, send
them — has nothing to open and records `FILE_UNREADABLE`. The book it does
have is rows in `mdbooks.db` plus a source tree, and the export turns those
into the one archive a liseur-sync folder accepts.

**What it does not do.** The server's answer still has to be joined to the
book: the upload records the catalog id and the digest it sent, and the
`work` binding arrives with the resolve step. Until that lands, an uploaded
Markdown book is catalogued and downloadable, and its reading position is not
synced.

**Check.** Upload a Markdown book to a folder that accepts uploads: the
folder gets one `.zip`, the catalog's `media_type` is
`application/vnd.liseur.gitbook+zip`, and uploading the same book again
answers `200` with `duplicate: true` rather than writing `Title (2).zip`.

### 4. A catalog book says what its bytes are

| | |
|---|---|
| File | `app/src/main/kotlin/com/chmouel/liseur/data/remote/RemoteBook.kt` |
| Where | the data class, one field at the end; and `isMarkdownBundle` beside it |
| Import | `com.chmouel.liseur.data.markdown.MdBundle` for the type string |

`RemoteBook` gains `mediaType` (null everywhere but liseur-sync) and
`isMarkdownBundle`, which compares it to the reader's own bundle contract.
`LiseurSyncCatalogClient.book()` fills it from the catalog JSON.

**Why.** Two readers open two formats. Without the type, a bundle is fetched
by the EPUB path, lands in the shelf as an unreadable book, and the reader is
told their download failed — which is true from where they stand and
completely unactionable.

**Check.** Browse a liseur-sync folder holding both: the Markdown book appears,
and its download produces an `md:` shelf row rather than an EPUB one.

### 5. A bundle downloads through its own worker

| | |
|---|---|
| File | `app/src/main/kotlin/com/chmouel/liseur/data/remote/BrowseCatalogRepository.kt` |
| Where | `add()`: the candidate split, and the enqueue after the transaction |
| Import | none — the test is `RemoteBook.isMarkdownBundle` |
| Marker | `FORK(gjianbo/liseur)` at both sites |

Bundles are partitioned out of the candidates, so no catalog row is created for
them, and are handed to a callback after the transaction. `AppContainer` wires
that callback to `MdBundleDownloadWorker`.

**Why.** A bundle registers itself: the import writes an `md:` shelf row. Adding
a catalog row first would leave two cards for one book, one of them pointing at
a file the EPUB reader cannot open.

**What it does not do.** Removing the account does not cancel a queued bundle
download beyond the account check the worker performs when it starts, and a
bundle that arrives while a different account is signed in is discarded rather
than retried.

**Check.** Download a Markdown book from a browsed folder: one shelf row
appears, it opens in the Markdown reader, and tapping download twice does not
produce two.

### 6. The Markdown position pass, and the shelf row it shares

`LiseurSyncPositionSync` gains one constructor parameter (`markdown`) and one
call, in the same shape as the annotation pass. Three things around it changed,
and they have to change together:

| Where | Change | Why it cannot be undone alone |
|---|---|---|
| `run()`, the book list | drops `filterNot { it.isMarkdownBook() }` | a Markdown book needs a work name for its sessions to be sent, and the resolve is exact because a bundle is identified by its digest |
| `land()` | returns early for a `md:` url | without this the same op would be landed twice, and the shelf's Readium-shaped `locator_json` would hold an md locator |
| `run()`, the Markdown stage | reads `markdown?.sync(...)?.more == true` from the small pass report instead of `markdown?.sync(...) == true` | the runner now returns `MdSyncPass` so a pass can say how many staged positions it skipped; the stage still only asks whether more pages remain |
| `AppContainer` | registers `MdSyncRunner` | the pass is folded into the run, so it needs the databases it commits through |

The order of the first two matters less than doing both: the filter alone lets
the EPUB path write Markdown positions, and the guard alone never gives a
Markdown book a name to sync under.

### 7. A bundle is not a catalog row

| Where | Change | Why |
|---|---|---|
| `RemoteCatalogRepository`, the per-book loop | `if (remote.isMarkdownBundle) return@forEach` | a bundle has no file Readium can open; mirrored into the library it arrives as a row that looks right and fails on open |
| `LiseurSyncPositionSync.run()`, the three early returns | one `Log` line each | a run that does nothing was indistinguishable from a broken engine: the worker said success, wrote no line and made no request |

The first one is a skip, not a wait: bundles are reached through the browse
screen, which hands them to `MdBundleDownloadWorker` and never creates a
catalog row (`BrowseCatalogRepository.add`). Mirroring them would put a second,
unopenable card in the library for a book that is already there.

The second is deliberately not a retry or a queue: it only makes the existing
silence audible. Whatever made a run do nothing says so on the next one.

### 8. A Markdown book has a digest but no file

Three places assumed "a book has bytes on disk to hash". A Markdown bundle
never does: its bytes are a zip the catalog published a digest for, and that
digest is the only name the server matches a bundle by.

| Where | Change | Why |
|---|---|---|
| `BookFingerprintStore.of` | a Markdown book answers from the cached digest (`book_fingerprint`) without trying to read a file | without it the resolve fell back to title and author, got a low-confidence match to a *different* work with the same title, and the wrong name stuck |
| `WorkResolver.strengthenable` | a Markdown book counts as "the digest can settle this guess" | for everything else the file arriving is the trigger; a bundle's trigger is its recorded digest |
| `WorkIdentifiers.of` | an empty `partialMd5` / `sha256` is not sent | an empty value made the server answer **400 `invalid identifier`** to the whole resolve |

`MdBundleDownloadWorker.rememberDigest` writes `fileModifiedAt = null`, matching
the shelf row, so the cached-digest check stays valid.

All three had to change together: the first alone never got a digest into the
resolve, the second alone never retried the guess, and the third made the retry
fail outright.

### 9. Bundles in "download all"

A bundle never becomes a shelf row before it is downloaded, so the bulk run —
which reads its candidates off `books` — could not see one at all. It is listed
from the catalog instead and queued through its own worker beside the books.

| Where | Change | Why |
|---|---|---|
| `BulkDownload.kt` | `BulkBundle`; `BulkDownloadEstimate.bundles`; `limitedTo` cuts both lists | the estimate has to price and name them; bundles sit after the books so a shortened run keeps whole books first |
| `RemoteCatalogRepository.unownedBundles` | lists catalog bundles not on this device | "here already" is the digest the catalog published, read off the Markdown rows' fingerprints, or the catalog id an uploaded one is linked to |
| `BookDownloadRepository` | `remoteBundles` parameter; `bulkEstimate` adds bundle sizes; `enqueueAll` takes `bundles` and queues them | bundles count in the total and the batch; they carry the same `batch:<id>` tag so progress and cancel reach them |
| `MdBundleDownloadWorker.enqueue` | optional `batchId`, adds the batch tag, returns the `Operation` | so the batch can count it and the caller can wait for it to land, as it does for books |
| `ServerAccountViewModel.downloadAll` | splits the chosen count between urls and bundles | the same split `limitedTo` makes |
| `AppContainer` | wires `remoteBundles = { remoteCatalog.unownedBundles() }` | the catalog client and the account are there |

A catalog that will not answer costs the estimate its bundles, not the dialog:
the books are still priced and fetched.

### 10. ImmersiveMode lives in reader/chrome

| | |
|---|---|
| File | `app/src/main/kotlin/com/chmouel/liseur/reader/ReaderScreen.kt` |
| Where | the private `ImmersiveMode` composable, moved to `reader/chrome/ImmersiveMode.kt` |
| Import | `com.chmouel.liseur.reader.chrome.ImmersiveMode` |
| Marker | `FORK(gjianbo/liseur)` comment above the import |

The body is unchanged; both readers now call the same helper to hide the
system bars while their chrome is hidden. The Markdown reader gained the same
`enableEdgeToEdge()` call in its own activity.

**Check.** Open an EPUB book, toggle the chrome: the status and navigation
bars hide and come back exactly as before.

### 11. ReadingScrubber can leave a band out

| | |
|---|---|
| File | `app/src/main/kotlin/com/chmouel/liseur/reader/chrome/ReadingProgressUi.kt` |
| Where | `ReadingScrubber`: five optional parameters after `onGoTo` |
| Import | none |
| Marker | none — all new parameters default to `true` |

`showTitle`, `showChapterCount`, `showPercent`, `showSlider` and `showPageLabel`
let a reader with a narrower footer (the Markdown reader's four `MdFooterField`
switches) use the shared panel instead of a hand-built copy. Every default is
`true`, so the EPUB reader is unchanged.

**Check.** Open an EPUB book, show the chrome: the scrubber looks and behaves
exactly as before.

### 12. The upstream Release workflow stays upstream

| | |
|---|---|
| File | `.github/workflows/release.yml` |
| Where | `jobs.release.if` |
| Marker | `FORK(gjianbo/liseur)` comment above the line |

The release job is `if: github.repository == 'chmouel/liseur'`, like
`cut-release.yml` and `nightly.yml` already are. A `v*` tag in the fork now
triggers only `build-release-apk.yml`; the upstream path would fail anyway on
the missing `LISEUR_*` secrets and the absent `release` environment.

**Check.** Push a `v*` tag in the fork: Build release APK runs; Release is
skipped.

### 13. The EPUB selection bar carries the AI explain action

| | |
|---|---|
| File | `app/src/main/kotlin/com/chmouel/liseur/reader/annotations/SelectionActionLayout.kt` |
| Where | `SelectionAction`, the entry between `COMPANION` and `SEARCH` |
| Marker | `FORK(gjianbo/liseur)` comment above the line |

`EXPLAIN("explain", SelectionActionIcon.PERSON_AI)` — an icon-only entry in the
default bar.

| | |
|---|---|
| File | `app/src/main/kotlin/com/chmouel/liseur/reader/annotations/SelectionPopup.kt` |
| Where | `SelectionActions.onExplain`; the `ActionButtons` callback and `SelectionAction.label` `when`s |
| Marker | `FORK(gjianbo/liseur)` above the field |

| | |
|---|---|
| File | `app/src/main/kotlin/com/chmouel/liseur/reader/ReaderScreen.kt` |
| Where | the `explainer`/`explainPanel` state after `effectScope`; `onExplain` in `selectionActionsFor`; the `MdExplainSheet` block after `CompanionPanelHost` |
| Import | `com.chmouel.liseur.companion.MdExplainer`, `com.chmouel.liseur.companion.epubChapterText`, `com.chmouel.liseur.ui.markdown.MdExplainSheet` |
| Marker | `FORK(gjianbo/liseur)` above the state |

**Why.** The EPUB reader should explain a passage the way the Markdown reader
does — same prompt, sheet, follow-ups and ask field — and the selection bar is
where both readers offer it. `epubChapterText` reads the chapter from the
content service; a Markdown chapter comes from `md_chapter.markdown`.

**Check.** Select a passage in an EPUB, tap the person-AI icon: the same
explain sheet opens with the chapter as context. The Markdown reader still
shows one explain action (its COMPANION slot) and hides EXPLAIN.

### 14. An EPUB passage gives translation a source when the book does not

| | |
|---|---|
| File | `app/src/main/kotlin/com/chmouel/liseur/reader/ReaderScreen.kt` |
| Where | `translatePassage?.let`, the `declared = ...` argument of `translate.Sheet` |
| Import | `com.chmouel.liseur.data.markdown.MdLanguage`, `com.chmouel.liseur.translate.TranslationLanguages` |
| Marker | `FORK(gjianbo/liseur)` above the argument |

The chapter is read once for the open sheet, and the argument starts from the
passage's own script (`MdLanguage.translationSource`) with that chapter
language behind it. It falls back to the declared list when the script cannot
tell (Latin, or too short a selection).

**Why.** A book with no `dc:language`, or with several, leaves the sheet no
source. A server that detects language can cope, but a translation engine that
expects a direction (the Tencent engine behind SiliconFlow, for one) is sent a
source-less prompt and answers with the passage unchanged. The Markdown reader
already derives its source from the selection; this gives EPUB the same
starting point.

**Check.** Select Chinese text in an EPUB whose `dc:language` is absent or
lists several languages, translate it: the sheet shows a Chinese source and
the translation follows. A Latin passage still asks for a source when the book
declares none.

### 15. The free catalog is Gutenberg in Chinese, and only Gutenberg

| | |
|---|---|
| Files | `data/opds/FreeCatalog.kt`, `data/opds/StarterCatalog.kt`, `data/opds/GutenbergBrowse.kt`, `ui/library/BrowseLibrariesScreen.kt`, `res/values*/strings.xml` |
| Where | The `FreeCatalog` entries, `StarterCatalog.CHINESE_URL`/`PREFERRED_LANGUAGE`, `GutenbergBrowse.isRoot`/`CATEGORIES`, the three `freeCatalog*` helpers |
| Marker | `FORK(gjianbo/liseur)` in `FreeCatalog` and `StarterCatalog` |

Three presets (textos.info, ManyBooks, Gallica) are gone and the sixth string
of each went with them; Gutenberg is the only one left and its address is the
`zh` shelf (`query=l.zh`) rather than the root feed. `GutenbergBrowse.isRoot`
also accepts a saved root feed, so a connection made before this change keeps
its language and topic folders, and the topic folder lists Chinese shelves
instead of English ones.

**Why.** The west-European presets answer in languages this fork's readers do
not read, and Gutenberg's own root leads with English classics for the same
reason.

**Check.** Open Browse free books: one row, opening on a list of Chinese
titles; Languages still reaches the other fifteen, and Categories there shows
subject shelves in Chinese. A saved connection pointing at
`/ebooks.opds/` still shows both folders.

### 16. A fifth server kind: WebDAV

| | |
|---|---|
| Files | `data/remote/ServerKind.kt`, `data/db/RemoteServer.kt`, `data/remote/AccountBackup.kt`, `data/remote/RemoteSources.kt`, `data/remote/BrowseCatalogRepository.kt`, `data/remote/RemoteAccountRepository.kt`, `insights/ReportedServerType.kt`, `AppContainer.kt`, `MainActivity.kt`, `ui/settings/ServerKindPicker.kt`, `ui/settings/ServerAccountScreen.kt`, `ui/settings/ServerAccountViewModel.kt`, `ui/library/BrowseLibrariesScreen.kt`, `ui/library/BrowseLibrariesViewModel.kt`, `res/values*/strings.xml` |
| Where | One `when` branch each; the three `AppContainer` maps (`setups`, `catalogs`, `files`); `ServerSetup`'s neighbour `StartDirectory`; one `onStartPathChange` callback down the account screen; `openForm(kind)` and the `listing()` branch that reads a folder |
| New package | `data/webdav/` — the client, the folder browser, the file source, the setup client and the start-path helper |

Every `when` over `ServerKind` gained a `WEBDAV` branch; the compiler listed
all twenty-two of them, and each one is a decision (credentials are Basic and
optional, there is no position to sync, a folder is a series, the picker shows
the generic share icon).

**Why.** A WebDAV share is the one interface a Synology, a Nextcloud, a 坚果云
and an OpenList all answer, so it is the widest door into the libraries a
Chinese reader actually owns. See ADR-0092.

**Check.** Connect a share with a start folder, browse into a subfolder, download
one EPUB and open it; then connect with a wrong password (credentials message)
and with a folder that does not exist (`FolderMissing`).

### 17. The Chinese–Chinese dictionary answers definitions first

| | |
|---|---|
| File | `app/src/main/kotlin/com/chmouel/liseur/reader/dictionary/DefinitionSheet.kt` |
| Where | after the StarDict `localResult`/`suggestions` state, before `choosingOffline` |
| Import | `com.chmouel.liseur.data.zidian.ZidianSource` |
| Marker | `FORK(gjianbo/liseur)` above the block |

A `produceState` asks the downloaded Chinese–Chinese pack for the term and
folds its answer in ahead of the StarDict one; `offlineEntries`,
`definitionPack`, `useOnline` and the suggestion row read the combined result.

**Why.** A StarDict index matches a headword byte for byte, which is right for
English and wrong for Chinese: a selection is a phrase, the headword is two
characters, and a reader who cannot type the word needs pinyin. The pack is
built for that lookup order, and the card needs no second rendering path.

**Check.** With the pack installed, select 信息检索系统 inside an EPUB chapter:
the card answers 信息检索 offline, and airplane mode changes nothing. Uninstall
the pack and confirm the same selection reaches Wiktionary as before.

### 18. A saved library can be named, and its start folder picked

| | |
|---|---|
| Files | `data/db/RemoteServer.kt`, `data/db/LiseurDatabase.kt`, `data/remote/RemoteSources.kt`, `data/remote/BrowseCatalogRepository.kt`, `ui/library/BrowseLibrariesScreen.kt`, `ui/library/BrowseLibrariesViewModel.kt`, `res/values*/strings.xml` |
| Where | one nullable column `display_name` + `AutoMigration(91, 92)`, one DAO `setDisplayName`, one `FolderPicker` interface beside `StartDirectory`, and the saved-catalog card's rename dialog |
| New package | `data/webdav/WebdavFolderPicker.kt` (one PROPFIND per level) and `ui/library/WebdavFolderPickerDialog.kt` |

A `remote_server` row can carry the reader's own name for the
connection, and a WebDAV start folder can be chosen from the share
instead of typed. Every existing row keeps a null name and reads as its
address, as before.

**Why.** A share is not an account: one address can hold two logins with
different books, and an address read twice in a list is unreadable. See
ADR-0092.

**Check.** Add two libraries at one address under two names, rename one
from the ⋮ menu, then open the start-folder picker and walk into a
subfolder: the form holds the relative path and the connection lands
there. Do the same from Settings → Book server for a WebDAV account.

The saved-library form is two-phase: `probe()` (nothing saved) then
`save()` (probed again at the chosen folder), so a refused sign-in
never writes a row and the name is only asked for a server that
answered. `BrowseConnectionScreen`, `SignedInCard` and the
`state.saved.filterNot { FreeCatalog.of(it) != null }` list filter are
part of the same row.

### 19. A settings backup carries Markdown books

A backup was EPUB-only: `books.json` listed EPUB files, `positions.json` held
Readium locators, and `annotations.json` held `annotations` rows. A Markdown
book's content, place and marks live in `mdbooks.db` and were not in any of
them. ADR-0094 has the reasoning; this row is what a merge has to keep.

| File | Where | Change |
|---|---|---|
| `SettingsBackupRepository.kt` | `prepareExportLocked()`, after the books are chosen | `bookUrls` splits into `epubUrls` / `mdUrls` on `MdShelfBridge.isMarkdownUrl`, each kind prepared by its own repository, and both record sets concatenated into the one `books.json` |
| | `prepareExportLocked()`, before the Markdown prepare | the second prepare spends what the first left of `maxBooksTotalBytes` / `MAX_BOOK_FILES`, because a restore prices every entry against one limit |
| | `bookCandidates()` | the EPUB candidates drop `md:` urls and the Markdown ones are appended |
| | `planRestoreBooks()` | the restore plan counts both kinds, so the preview reports `bookCount` and `mdBookCount` separately |
| | `writeExport()` / `readArchive()`, the restore branches | `books.restore()` takes the EPUB records, `markdown.restore()` the `kind == MARKDOWN` ones, and both `aliases` maps travel together to annotations, positions and sessions |
| `AnnotationBackupRepository.kt` | `writeContents()` / `importContents()` | Markdown marks are appended to `annotations.json` and routed back to `md_note` / `md_bookmark` by the `md:` prefix |
| `SettingsZipBackupUi.kt` | the saved-state keys | `PREPARED_MD_BOOKS` rides beside `PREPARED_BOOKS` so the confirm dialog can say how many of each kind the archive holds |

**Why it cannot be undone piecewise.** A `books.json` that lists a Markdown
book means the restore has to route it somewhere, so the split in `writeExport`
and the `kind` branch in the restore are one change; and the two budgets are one
change because two prepares each taking the whole allowance write an archive the
restore then refuses (`TOO_LARGE`) after promising a successful export.

**Check.** Select one EPUB and one Markdown book, create a backup: the file
holds two `books/` entries, one `.epub` and one `.mdz`, and the restore on a
wiped install brings back both, with each book's marks, place and sessions on
the url it now has. Then a budget of exactly the EPUB's size must fail the
export rather than write it.

### 20. A settings backup carries every catalog

An archive held one connection — the library's automatic source — and only when
it had a password. Every catalog added beside it was left out. ADR-0095 has the
reasoning; this row is what a merge has to keep.

| File | Where | Change |
|---|---|---|
| `AccountBackup.kt` | `encode()` / `decode()` | `displayName` and `preferredFormat` travel; a liseur-sync device token travels in the encrypted payload **with its `accountId`**, and `keepingPairing()` refuses to replace a pairing this device already holds with an archive that carries none (ADR-0095) |
| | `decode()`, every field but `kind` and `baseUrl` | **a key that is not there reads as null** — false, or zero, for a capability flag. The payload's keys grew over time, so a strict read turns every archive an earlier version wrote into `INVALID_ARCHIVE`. Keep this and keep the two cases in `CatalogBackupTest` that hand-write the old shape; drop it and old backups stop opening |
| | `encodeCatalog()` / `decodeCatalog()` / `encodeListedCatalog()` / `decodeListedCatalog()` | the catalog shapes: one with the row id and credentials, one with the row id and nothing that signs in |
| `ConnectionBackupRepository.kt` | `export()` | `catalogs` and `catalogsSkipped` ride in the payload, read through `serverDao` |
| | `listedCatalogs()` / `restoreListedCatalogs()` | the secret-free list, and putting it back |
| | `prepareRestore()` / `validate()` | the catalogs are decoded before anything is written, and restored after the account |
| `CatalogBackup.kt` (new) | whole file | export, the plain list, and both restores, over `RemoteServerDao` only, so a test needs no network |
| `CatalogBackup.kt` | `restore()` / `isUnsignedRowOf()` / `isPasswordlessShapeOf()` | an occupied id is kept unless the same catalog scope and login can be upgraded from a secret-free row, or would be *downgraded* by an archive that carries no secret; malformed or credential-less protected entries fall back to the plain list |
| | `keepingSecret()` | a restored catalog wears the credential this device already holds when the archive's copy has none |
| `SettingsBackupRepository.kt` | `prepareExportLocked()`, after `canonicalizeBackupSettings` | `settings.json` gains a top-level `catalogs` key |
| | `restore()`, right after the settings block | the list is applied after the payload, so it fills in what the payload could not carry and never replaces a catalog that came back with its password; `catalogsRestored` reports it |
| | both constructors | `exportListedCatalogs` / `restoreListedCatalogs` hooks; `accountNeedsPairing` lets the restore summary report the pairing the device is actually left holding |
| | `liseurSyncNeedsPairing` (export and restore) | an account only needs a new pairing when its payload carries no `liseurToken`; a token-carrying archive restores working, and a tokenless one restored over this device's live pairing keeps it |
| `AppContainer.kt` | the settings backup, and `connectionBackup` | the hooks, `serverDao`, and `accountNeedsPairing = { remoteAccount.current()?.needsLiseurSyncPairing }` |

**Why it cannot be undone piecewise.** The catalog array and the restore that
reads it are one change; the plain list is one change with the ordering that
applies it after the payload; and the tolerant read in `decode()` is one change
with the payload's growth — undoing that half alone makes every archive written
before the growth unreadable.

**Check.** Add a WebDAV share beside the library, export with a password: the
archive's `connections.enc.json` holds it, and a restore on a wiped install
brings it back under the same id with its password. Export again without a
password: `settings.json` holds its address and no password, and the restore
brings the catalog back as a share that asks for a sign-in.

### 21. Backup restore preserves book identities and reconnectable libraries

| Upstream file | Registration or behavior | Check after a merge |
| --- | --- | --- |
| `SettingsBackupRepository.kt`, `AppContainer.kt` | Forward Markdown chapter aliases to marks and place restores; project the final exact Markdown position onto the shelf after restoring status. | Restore a GitHub book on a clean device and again over a newer local position. |
| `BookBackupRepository.kt`, `LocalLibraryRepository.kt`, `domain/BookBackup.kt`, `domain/ReadingPositionBackup.kt`, `domain/AnnotationBackup.kt` | An EPUB counts as present only with a readable copy. Non-exact matching requires both title and author and never crosses reader formats. | Restore a fileless EPUB row and try a same-title book by a different author. |
| `SettingsBackupRepository.kt`, `ConnectionBackupRepository.kt`, `AccountBackup.kt`, `AppSettings.kt`, `ServerAccountViewModel.kt`, `ServerAccountScreen.kt`, `RemoteAccountRepository.kt` | Write a secret-free `mainLibrary` profile as an optional key and prefill the connection form without creating an active account. | Restore a plain backup with and without a live destination connection. |
| `BrowseCatalogRepository.kt`, `BrowseLibrariesViewModel.kt`, `BrowseLibrariesScreen.kt` | Reconnect a catalog by validating its original shelf and account, then update the existing id. | Restore a plain WebDAV profile and reconnect; its books must keep their catalog id. |
| `SettingsBackupRepository.kt`, `SettingsZipBackupUi.kt`, `SettingsBackupScreen.kt`, `res/values*/strings.xml` | Enforce the same entry budget on read and write, including metadata covers; report skipped marks and catalogs. | A large set of custom covers round trips; a conflict is reported without replacing an existing catalog. |

### 22. Statistics says why, and can fall back on request

| | |
|---|---|
| Files | `data/liseursync/LiseurSyncSnapshots.kt`, `ui/stats/ReadingStatsViewModel.kt`, `ui/stats/ReadingStatsScreen.kt` |
| Where | `refusal` flow, `Unavailable.reason`, `showOwnFigures()`, `StatsUnavailable(...)` |
| Marker | `FORK(gjianbo/liseur)` above `_refusal` and `_ownFigures` |

`LiseurSyncSnapshots` publishes the reason it refused with; `Unavailable` carries
it and `StatsUnavailable` prints it under the one sentence it used to show. The
same screen gains a second action, `reading_stats_scope_this_device`, which sets
`_ownFigures` and lets the existing local pipeline draw this device's figures
under its own label. A `candidate_payload_mismatch` refusal is answered by
asking again with `withEvidence = false`: no candidates, no active days, and the
server's own figures are shown.

**Why.** ADR-0060 keeps a server account's screen from showing this device's
smaller numbers in place of an answer it could not get. It did not cover a
refusal the reader can neither read nor act on, and the screen was a dead end:
one sentence for a network failure, a refused token and an unplaceable reply
alike. The fallback is offered, never taken on its own.

**After an upstream merge.** Unset the statistics capability on a test server, or
point it at a wrong port, and open Stats: the reason must show and "this device
only" must draw local figures labelled as such.

### 23. One transition for every screen

| | |
|---|---|
| File | `app/src/main/kotlin/com/chmouel/liseur/MainActivity.kt` |
| Where | the `NavDisplay` call, `transitionSpec` / `popTransitionSpec` / `predictivePopTransitionSpec` |
| Marker | `FORK(gjianbo/liseur)` above `transitionSpec` |

The three `default*TransitionSpec()` calls become `screenEnter()` / `screenLeave()`,
defined above `LiseurApp()`: a 220ms fade with a slight shrink (`SCREEN_LEAVE_SCALE`)
that the entering, the pop and the predictive pop all share.

**Why.** navigation3 ships two answers. A plain pop fades for 700ms with no
movement, while its predictive pop scales the page away to 0.7, so the same
screen left differently depending on whether the reader tapped the arrow or
swiped, and the plain fade read as the page vanishing in one step. Nothing
outside `MainActivity` depends on the values.

**After an upstream merge.** Open Settings, then a page in it: Back by the arrow
and Back by the gesture must look the same. E-paper still changes in one step.

### 24. A folder cannot be entered from inside itself

| | |
|---|---|
| File | `app/src/main/kotlin/com/chmouel/liseur/ui/library/BrowseLibrariesViewModel.kt` |
| Where | `openCategory()` |
| Marker | `FORK(gjianbo/liseur)` is not needed: the whole WebDAV branch is ours (ADR-0092) |

`openCategory()` returns early when the category's id is already in `path`.

**Why.** A share that answers a PROPFIND with the collection it was asked
about — spelled decoded, or without the trailing slash — used to come back as
a folder inside itself. Entering it reopened the same folder, one level at a
time, and a folder holding no EPUBs had nothing else to show. The client now
compares decoded paths (`WebdavCatalogClient.folderKey`) and no longer produces
the entry; this is the second lock, for any other source that gets the shape
wrong.

**After an upstream merge.** Browse a WebDAV share into a folder that holds only
subfolders and open the deepest one: it must say the folder is empty.

### 25. A pull on the saved libraries checks them

| | |
|---|---|
| Files | `ui/library/BrowseLibrariesScreen.kt`, `ui/library/BrowseLibrariesViewModel.kt`, `data/remote/BrowseCatalogRepository.kt` |
| Where | `SavedCatalogsScreen` (the list wrapped in `PullToRefreshBox`), `SavedCatalogCard` (one extra supporting line), `refreshSaved()`, `health()` |
| Marker | none needed: the WebDAV browser is already ours (ADR-0092), and `BrowseHealth` sits beside `BrowseProbeResult` |

The saved-catalog list is a live query, so it cannot go stale, and a pull that
only re-read it did visibly nothing — which is exactly how it was reported. The
gesture now asks each saved library one question through the setup client the
add form already uses (`PROPFIND` at depth 0, a token introspection, an account
read), and the cards say what came back: *needs a sign-in* or *not answering*,
nothing when they are fine. Pulling also drops that catalog's cached walk, so
opening it afterwards reads the server rather than a listing from before.

**Why one request apiece, in sequence.** Ten libraries is ten requests, and a
NAS that is asleep should be one slow answer rather than ten at once. Nothing
is written: this is an answer about a connection, not a change to it.

**After an upstream merge.** With one reachable and one dead catalog saved,
pull the list down: a spinner, then the dead card says *not answering* and the
snackbar counts both.

### 26. Sending a Markdown book up is asked as its own question

A Markdown shelf record leaves the device as a gitbook bundle. Only
liseur-sync validates one; calibre-web, Komga and the library-sync backends
are sent an EPUB file and validate it as one. So "this destination takes
uploads" is two answers, and the sheet, the offer on the way in and the ALWAYS
policy all read the second one.

| File | Where | Change |
|---|---|---|
| `data/remote/RemoteSources.kt` | `BookUploader` | `acceptsBundles`, false by default |
| `data/liseursync/LiseurSyncUploadClient.kt` | the class body | `override val acceptsBundles = true` |
| `ui/library/LibraryViewModel.kt` | beside `canUploadTo`; `LibraryUiState`; the pending-offer and ALWAYS blocks | `canUploadBundlesTo(server, router)`; `canUploadBundlesToServer`; `bundlesAccepted` passed to `awaitingUpload` / `booksToSendUp` |
| | `uploadOnOpen` / `booksToSendUp` / `awaitingUpload` / `mayGoUp` | the `bundlesAccepted` parameter and `uploadableHere`, which narrows `mayGoUp` to what the destination would read |
| `ui/library/UploadDestination.kt` | after `uploadDestination` | `canUploadBook(book, canUploadEpub, canUploadBundle, uploading, uploadHeld)` |
| `ui/library/LibraryScreen.kt` | `BookActionsSheet` | `canUploadBundleToServer` parameter, and `canUpload` through `canUploadBook` |
| `MainActivity.kt`, `ui/library/LibraryScreen.kt` | the two `BookActionsSheet` call sites | the new argument |
| `reader/ReaderActivity.kt` | the open-on-add decision | `bundlesAccepted = canUploadBundlesTo(server, container.remoteRouter)` |

**Why it cannot be undone piecewise.** The capability and the three callers
are one change: the sheet alone offers an upload the server refuses, which
writes a refusal against the book, and a refused book stops being volunteered
anywhere — the reader loses the feature by accepting it once. `NotAllowed` is
worse still: it is not a per-book refusal but the connection's `canUpload`
turned off.

**Check.** With a Markdown book on the shelf and calibre-web connected, the
sheet offers no *Send to server*; connect liseur-sync instead and the same book
offers it, sending one `.zip`.

### 27. A catalog refresh fetches the Markdown bundles this device does not hold

A bundle has no shelf row until it is downloaded — `store()` skips it — so the
ordinary walk never asks for one. A successful refresh now collects the bundle
entries it has already read (the short-circuit's `changes.books`, the walk's
page callback — no second traversal), filters them through the same two-part
criterion `unownedBundles()` uses, and queues at most 3 books / 200 MB a round
through `MdBundleDownloadWorker` with no batch.

| File | Where | Change |
|---|---|---|
| `data/remote/RemoteCatalogRepository.kt` | constructor | `bundleAutoFetch: BundleAutoFetch? = null` |
| | `refreshLocked()` short-circuit + walk page callback | collects `isMarkdownBundle` candidates; queues only after a completed, account-guarded success |
| | beside `unownedBundles()` | `stageBundles()` durably saves candidates before the catalog cursor moves; `unheldBundles()` and `bundleAutoFetchSelection()` select what to queue, and `autoFetchBundles()` removes acknowledged candidates |
| `data/settings/AppSettings.kt` | `AppSettings`, `Keys`, `settings`, setters, `APP_BACKUP_TYPES` | `bundle_auto_fetch` (default true), `bundle_auto_fetch_last`, `bundle_auto_fetch_account` |
| `ui/settings/SettingsScreen.kt` | Library group after the server row | the switch and the "last automatic fetch" line |
| `ui/settings/search/SettingsIndex.kt` | `SettingsEntries` | the `bundle_auto_fetch` entry |
| `MainActivity.kt` | `SettingsScreen(...)` | `onSetBundleAutoFetch` |
| `AppContainer.kt` | `remoteCatalog` construction | the `BundleAutoFetch` wiring, including WorkManager enqueue acknowledgement and candidates in `mdbooks.db` |
| `res/values*/strings.xml` | nine locales | `settings_bundle_auto_fetch`, `_detail`, `_last` |
| `ui/library/UploadDestination.kt`, `ui/library/LibraryScreen.kt` | `bookActionUploadState` / `BookActionsSheet` | B's upload fields split out so B-2 is testable without Compose |

**Check.** With a liseur-sync account and a Markdown bundle in the catalog but
not on this device, pull to refresh: it queues, and no second catalog walk
happens. With the setting off nothing is queued; a `walk.complete=false` walk
queues nothing; `unownedBundles()` and the refresh's collection name the same
ids.

| Upstream file | Registration | Check after a merge |
| --- | --- | --- |
| `app/build.gradle.kts`, `gradle/libs.versions.toml` | Flexmark and AndroidX WebKit dependencies | Build both flavors and open a Markdown book offline. |
| `AndroidManifest.xml` | Internal Markdown importer and reader activities | Import from Add book and reopen from the shelf. |
| `AppContainer.kt` | Markdown database, importer, shelf bridge, notes, explanation cache, bundle exporter, publication packager, startup shelf reconciliation, and the annotation backup's Markdown database | Reopen a restored shelf without stale entries, export a backup containing a Markdown highlight, upload a Markdown book, read one aloud, and reopen an explained passage without a second request. |
| `AnnotationBackupRepository.kt` | Markdown marks written into and restored out of the shared backup file | Export a backup with a Markdown highlight, then restore it; the mark returns to its chapter rather than to `annotations`. |
| `MainActivity.kt`, `LibraryScreen.kt` | ZIP and link import entries and Markdown shelf capabilities | Import an EPUB and Markdown ZIP through the same picker. |
| `BookActionLayout.kt` | File actions require a shareable file | EPUB file actions remain available and Markdown stubs hide them. |
| `ReaderActivity.kt` | A Markdown URL dispatches to the Markdown activity | Shelf and recent reading open in the correct reader. |
| `CompanionService.kt`, `CompanionServer.kt`, `ServerCompanionService.kt`, `OpenAiChatClient.kt`, `TranslationHttp.kt` | Optional streaming chat for Markdown explanations | Markdown streams and EPUB requests retain existing behavior. |
| `app/src/play/.../GeminiCompanionService.kt`, `GeminiTranslationClient.kt` | Play-only companion streaming | Play streams from Gemini when chosen and FOSS contains no Gemini code. |
| `reader/annotations/NoteSheet.kt` | Format-independent note sheet data | Open an EPUB note and a Markdown note and compare the shared controls. |
| `LicencesScreen.kt`, `res/values*/strings.xml` | Offline renderer notices and localized Markdown controls | Open the licences and exercise localized import prompts. |
| `hack/ai-stub`, `hack/test-ai-stub`, `docs/PRIVACY.md` | Markdown explanation fixtures and disclosure | Run the existing stub tests and check the documented context against the request. |
| `ui/settings/ReadingNavigationScreen.kt` | The Chinese–Chinese dictionary card under Define with | Download, verify and remove it; the row disappears when the pack is gone. |
| `res/values*/strings.xml` | `zidian_*` keys in all nine locales | Switch the app language and open the card. |

### 28. The account card says how many Markdown positions were skipped

A Markdown position this copy of a book cannot place is kept as `unplaceable`
in `mdbooks.db` and no longer blocks the work. The account card shows the
count for the connected account, using the same `SyncReport` fields for EPUB
as before; nothing is added to `SyncReport`, `SettingsIndex` or
`SyncReporting`.

| File | Where | Change |
|---|---|---|
| `data/liseursync/LiseurSyncPositionSync.kt` | `run()`, the Markdown stage | the stage consumes `MdSyncPass.more` (see §6); the counts are logged by the fork-owned Markdown pass, and `SyncReport` is unchanged |
| `ui/settings/ServerAccountViewModel.kt` | `ServerAccountUiState` | `mdPositionsSkipped: Int = 0` |
| | constructor | `mdUnplaceableCount: suspend (accountKey: String) -> Int = { 0 }` (defaulted so upstream constructions stay valid) |
| | `init` + helper | re-reads the count when the server, sync status or sync report changes; clears it when no account is connected |
| | `Factory` / file end | wires the count to `mdDatabase.sync().eventCountWithReason(accountKey, "unplaceable")`; adds `mdSkippedLineVisible(count)` (`count > 0`) |
| `ui/settings/ServerAccountScreen.kt` | `ConnectedCard` signature and call site | `mdPositionsSkipped: Int` passed from the state |
| | inside `if (server.canSync)`, after `describeMovement`'s `DetailLine` | one read-only `DetailLine` with `pluralStringResource(R.plurals.server_md_positions_skipped, n, n)` only when `mdSkippedLineVisible(n)`; no `ServerKind` branch, no line for zero |
| `res/values*/strings.xml` | nine locales | `<plurals name="server_md_positions_skipped">` |

**Check.** With a liseur-sync account holding at least one `unplaceable` row in
`md_sync_event`, the account card shows the skipped-positions line with that
count (and the count follows the account after switching); with zero rows the
line is absent. The card's EPUB pulled/pushed lines are unchanged.

### 29. Markdown annotations get their device key and signal a book sync

The Markdown annotation repository and the backup repository both need this
device's key (the same one `MdSyncRunner` receives) to mint wire ids that no
other device will mint, and the repository needs one callback to ask for a
book sync after a local mark changes. The logic stays in `data/markdown` and
`data/liseursync`; the container only passes the two values.

| File | Where | Change |
|---|---|---|
| `AppContainer.kt` | `mdAnnotations` lazy registration | constructor arguments `deviceKey = { deviceIdentity.current().id }`, `onLocalChanged = { bookId -> requestBookSync(MdShelfBridge.urlFor(bookId)) }` and `currentAccount = { markdownAnnotationAccount() }` (F2 ownership, §7.4) |
| `AppContainer.kt` | `markdownAnnotationAccount()` helper | reads the connected `remote_server` row and returns its `accountKey` only when `kind == LISEUR_SYNC`; null otherwise |
| `AppContainer.kt` | `annotationBackup` `.apply { … }` | `deviceKey = { deviceIdentity.current().id }` and `currentAccount = { markdownAnnotationAccount() }` beside `markdown = mdDatabase`; both are suspend providers because `DeviceIdentityRepository.current()` and the server DAO are suspend |

**Why.** `wire_id` is `md1-` plus a hash over the device key and the local
record key; without the key a new Markdown mark was stored with `wire_id = NULL`
and an old backup's local key stayed unassigned. The callback is the only thing
`MdAnnotationRepository` knows about sync: every local save, recolour, toggle or
delete that commits calls it with the book id, and the container turns that into
`requestBookSync("md:<bookId>")` — the same book-scoped signal EPUB position
edits use.

**Check.** On a device with a liseur-sync account, create a Markdown highlight,
recolour it, write a paragraph note, clear its body, add and remove a bookmark,
and delete a highlight: each row carries a `md1-…` `wire_id` (the local key never
changes when a migrated row gets one), and each action schedules one
book-scoped sync for `md:<bookId>`. Export an annotation backup with a legacy
`n_`/`h_`/`b_` mark present: the exported id is the wire id minted from this
device's key. `MdAnnotationWireTest` and `MdAnnotationRepositoryTest` cover the
pure rules and the callback order.

### 30. Markdown annotations ride the Markdown stage and follow their account

The Markdown annotation pass (`data/liseursync/MdAnnotationSync.kt`) is its own
fork-owned engine over `mdbooks.db`. Two upstream files only register it:
`AppContainer` builds it into the existing `MdSyncRunner` and hands the account
repository three small hooks into `mdbooks.db`, and `RemoteAccountRepository`
calls those hooks where it already drops or carries a liseur-sync peer's state.

| File | Where | Change |
|---|---|---|
| `AppContainer.kt` | `mdDatabase` block | `markdownPeerStore` lambda: reaches `MdSyncStore(mdDatabase)` only when `context.getDatabasePath(MdDatabase.NAME).exists()`, so a disconnect never opens the Markdown database on a phone that has none |
| `AppContainer.kt` | `RemoteAccountRepository(...)` beside `forgetTranslationPeer` / `rekeyTranslationPeer` | `forgetMarkdownPeer = { key -> markdownPeerStore()?.forgetAccount(key) }`, `rekeyMarkdownPeer = { from, to -> markdownPeerStore()?.rekeyAccount(from, to) }`, `markdownPeerOccupied = { key -> markdownPeerStore()?.accountOccupied(key) == true }` |
| `AppContainer.kt` | `LiseurSyncPositionSync(markdown = MdSyncRunner(...))` | new `annotations = MdAnnotationSync(md = mdDatabase, library = database, bookDao = …, identityDao = …, deviceKey = { deviceIdentity.current().id }, http = liseurSyncHttp)` argument beside `deviceKey` |
| `RemoteAccountRepository.kt` | constructor, after `rekeyTranslationPeer` | three defaulted null parameters: `forgetMarkdownPeer: (suspend (String) -> Unit)?`, `rekeyMarkdownPeer: (suspend (String, String) -> Unit)?`, `markdownPeerOccupied: (suspend (String) -> Boolean)?` |
| `RemoteAccountRepository.kt` | `carryPeerState`, the `occupied` sum | `+ (if (markdownPeerOccupied?.invoke(to) == true) 1 else 0)` — the main-database counts cannot see `mdbooks.db`, so the target key is asked about where both databases are visible |
| `RemoteAccountRepository.kt` | `carryPeerState`, after `rekeyTranslationPeer` | `rekeyMarkdownPeer?.invoke(from, to)` |
| `RemoteAccountRepository.kt` | `forgetSyncPeer`, after `forgetTranslationPeer` | `forgetMarkdownPeer?.invoke(server.accountKey)` |
| `AppContainer.kt`, `RemoteAccountRepository.kt`, `LiseurSyncPositionSync.kt` | account construction and `run()` | the shared `AccountWriteGate`; capture the epoch before reading credentials and pass it through to Markdown positions and annotations |
| `AppContainer.kt`, `LiseurSyncPositionSync.kt` | importer registration and Markdown sync outcome | give the importer the existing shelf digest for older publications and feed Markdown annotation I/O failures into the shared sync result |
| `LiseurSyncPositionSync.kt` | `push()` accepted status branch | pass `markdownEpoch` into `push`, and after a locally accepted status op write its server `seq` into `md_sync_status` through `markdown?.recordLocalStatusAccepted(...)` so older remote status acts cannot overwrite it |
| `data/db/SyncPeerState.kt` | beside `forgetPeer` | new `resetStatusAcknowledgements(peerId, bookUrls)` query used only by the Markdown pass when a lower server snapshot replaces the sequence space |

**Why.** Highlights, paragraph notes and bookmarks for Markdown books sync to
liseur-sync's annotation API (ADR-0028) over state kept in `mdbooks.db`
(`md_annotation_sync`, `md_annotation_cursor`, `md_annotation_work` plus the M2
position tables). The engine runs after the position pass inside the same
`markdown` stage, and `MdSyncRunner`'s `annotations` parameter defaults to null
so existing position-only constructions and tests are unchanged. Every door out
of an account already converges on `forgetSyncPeer`, and a rekey on
`carryPeerState`; the hooks keep the Markdown tables there too. The third
parameter exists because `carryPeerState`'s `occupied` count only reads
`liseur.db`: a target key that already holds Markdown sync rows in `mdbooks.db`
must refuse the whole move (the old key stays, nothing moves) rather than let
two accounts collide on `md_annotation_*` / `md_sync_*` primary keys.

**Check.** Disconnect or switch a liseur-sync account: `md_sync_cursor`,
`md_sync_event`, `md_sync_seed`, `md_sync_pushed`, `md_annotation_sync`,
`md_annotation_cursor` and `md_annotation_work` hold no rows for the old
account, while `md_note` and `md_bookmark` (and their `wire_id`s) are
untouched. Reconnecting an account whose stable id was learned later moves all
seven tables to the new key with the same row counts; if the target key already
holds a Markdown sync row the account keeps its old key. A phone with no
`mdbooks.db` never opens one on disconnect. `MdAnnotationLifecycleTest`,
`MdAnnotationSyncTest`, `MdAnnotationInboundTest` and the existing
`MdSyncRunnerTest` cover the hooks, the pass and the default-null runner.

### 31. The EPUB annotation pass ignores Markdown books and Markdown rows

Markdown books share `work_alias` with EPUB books (their server bundle is a
work), and earlier builds let the upstream EPUB annotation pass read Markdown
rows that had been copied into the main `annotations` table (`book_id` `md:…`)
and push/pull them under whichever account was connected. Since F2
(`owner_account`, U-7/M3-31) that leaks the old account's marks to a new
account's server; this guard keeps the EPUB pass on EPUB books only.

| File | Where | Change |
|---|---|---|
| `data/liseursync/LiseurSyncAnnotations.kt` | imports | `MdShelfBridge` (fork-owned `data/markdown`) |
| `LiseurSyncAnnotations.kt` | `sync`, `aliases` | filter out `MdShelfBridge.isMarkdownUrl(it.bookUrl)` so `md:` work aliases never enter pull, reconcile, push or deletes |
| `LiseurSyncAnnotations.kt` | `sync`, `annotated` | `annotatedBooks()` minus `md:` URLs; a `book` argument that is a Markdown URL yields `emptySet()` |
| `LiseurSyncAnnotations.kt` | `settle`, `pending` | ignore pending `annotation_sync` rows whose `bookId` is `md:` (stale rows from the earlier bug are not replayed) |
| `LiseurSyncAnnotations.kt` | `land`, after `knownBook` | return false when the known book URL is `md:` (a tombstone or live record must not touch the Markdown copy in the main table) |

**Why.** `MdAnnotationSync` owns Markdown annotations in `mdbooks.db`; EPUB
annotations belong to `liseur.db` `annotations` for non-Markdown books. Both
use `work_alias` and the same server annotation API, so without this guard the
EPUB pass pushed stale `md:` rows from the main table to every new account's
token, polluting the server and returning as duplicates. This changes nothing
for EPUB books (every filter only excludes `md:` URLs/rows).

**Check.** `MdAnnotationSwitchIsolationTest` (F2-2) seeds Markdown rows in the
main `annotations` table and a pending `annotation_sync` row, switches to a
clean account in-process, runs the Markdown runner plus this EPUB pass: zero
`POST /v1/annotations`, zero `DELETE`, no request body contains the old wire
ids, the main annotations table is untouched and the persisted run after a
rebuilt instance still sends nothing. `LiseurSyncAnnotationsTest`,
`LiseurSyncPositionSyncTest` and the existing EPUB annotation suite remain
green.

### 32. Offline engine voices are deduplicated across locale aliases

Android's speech engine can list the same offline voice under several locale
aliases (for example `zh`, `zh-Hans` and `zh-Hant`). The settings sheet
showed those as separate rows with colliding numbers.

| File | Where | Change |
|---|---|---|
| `tts/DeviceVoices.kt` | `DeviceVoice` | carries the raw `languageTags` set and exposes normalized `languages` |
| `tts/DeviceVoices.kt` | `offline` | group engine voices by engine name, keep all alias tags, number once within the first sorted tag |
| `tts/DeviceVoices.kt` | `pick`, `grouped` | match locale language against any alias tag; group by the display language |
| `tts/DeviceSpeechService.kt` | `setVoice`, `catalogue`, `voiceLabel`, `voiceName`, `deviceVoiceLabel` | use `DeviceVoice.languages`, and append the locale display name when two voices share a number and language |

**Why.** The engine selects by voice name, so alias locale rows address one
voice; listing them separately lets a reader pick a duplicate that resolves to
the same underlying voice. Playback and settings rows should agree on one
choice while locale matching still accepts every alias tag.

**Check.** `DeviceVoicesTest.oneEngineNameProducesOneChoiceAcrossLocaleAliases`
feeds three aliases plus a network-only alias and a second voice: one row per
engine name, the chosen voice carries all normalized tags, and the second voice
stays selectable.

### 33. Room schema numbering after the audiobook merge

| File | Where | Change |
|---|---|---|
| `data/db/LiseurDatabase.kt` | `@Database(version = 94)` / `autoMigrations` | the fork's 91→92 (`remote_server.display_name`) stays; the audiobook merge's 91→92 and 92→93 shift to 92→93 (`books.has_audiobook`, spec = `LiseurDatabase.RefreshAudiobooks::class`) and 93→94 (`reading_progress.remote_pull_from`); `app/schemas/.../93.json` + `94.json` follow |

**Why.** Both sides bumped to 92: the fork had `display_name` at 91→92, upstream's audiobook had `has_audiobook` at 91→92 and `remote_pull_from` at 92→93. Renumbering keeps the shipped fork 92 and shifts both upstream steps one.

**Check.** After a merge `LiseurDatabase.kt` says `version = 94`; `92.json` is the fork's (identity 38db…), `93.json` 2ea177…, `94.json` a2a99…; `MigrationTest` migrates 91→94.

### 34. Native PDF reader (platform PdfRenderer + own outline parser)

| File | Where | Change |
|---|---|---|
| `AppContainer.kt` | after the Markdown registrations | lazy `pdfBooksDatabase`, `pdfShelfBridge`, `pdfAnnotationRepository`, `pdfLibrary` |
| `AppContainer.kt` | book-removal hooks | Forget PDF shelf progress in the library transaction. After commit, finish private cleanup before allowing re-import. |
| `MainActivity.kt` | add-book picker callback | `if (importPickedPdf(context, uri)) return@launch` after the Markdown check |
| `reader/ReaderActivity.kt` | `intent()` routing | `PdfShelfBridge.isPdfUrl(url)` branch to `PdfReaderActivity` |
| `AndroidManifest.xml` | after `MdReaderActivity` | `PdfReaderActivity` (not exported) |
| `ui/library/UploadDestination.kt` | `canUploadBook`, `bookActionUploadState` | PDF stubs take no upload destination and have no shareable file |
| `data/library/BookBackupRepository.kt` | `planRestore` | shelf filter excludes `isPdfBook()` |
| `data/library/SettingsBackupRepository.kt` | `bookCandidates`, `exportTo` | PDF URLs excluded from EPUB candidates and from `epubUrls` |
| `data/library/BookFingerprintStore.kt` | `fingerprint` | A PDF's fingerprint is its content digest, taken from the `pdf:<sha256>` shelf id (cached row if present). |
| `data/library/LocalLibraryRepository.kt` | `shelfAndBinding` candidate filter | PDF stub not matched as existing EPUB copy |
| `data/library/AnnotationBackupRepository.kt` | preview/restore/known lists | PDF URLs treated as non-EPUB, never restored into `annotations` |
| `data/liseursync/LiseurSyncAnnotations.kt` | selection/annotation guards | PDF URLs treated like Markdown stubs |
| `data/liseursync/LiseurSyncPositionSync.kt` | `canSync`, `run`, `restorableLocator`, `refresh` | PDF positions sync through `reading_progress` and the `liseur-pdf` locator; it is kept verbatim on receive, mirrored into `pdf_progress`, and the PDF annotation pass runs on both book runs and live annotation invalidations. |
| `data/liseursync/WorkResolver.kt` | resolution entry points | Resolve a PDF by its digest (the `pdf:<sha256>` shelf id); never by a bare filename. |
| `data/db/WorkIdentity.kt` | alias queries | No longer exclude `pdf:*` aliases: PDF works resolve, sync, and are suggested like any other book. |
| `data/db/ReadingSession.kt` | `awaitingUploadTo` | No longer excludes PDF sessions; they upload under the resolved work. |
| `ui/library/LibraryViewModel.kt` | `uploadableHere` | Exclude PDF stubs from the upload offer, matching `canUploadBook`. |
| `res/values*/strings.xml` | `pdf_*` keys | nine locale files |
| `data/pdf/PdfRemoteDownload.kt` | new file | `adoptDownloadedPdf` replaces a catalog's remote row with the `pdf:<sha256>` shelf row and carries over its server identity and catalog fields. |
| `data/pdf/PdfLibraryImporter.kt` | `importDownloaded`, `importStream` | Import the file a catalog download landed in; the caller attaches the catalog row. |
| `data/calibre/BookDownloadWorker.kt` | `DownloadOutcome.Done` branch, `finishPdfDownload` | A downloaded file starting with `%PDF-` goes to the PDF library instead of Readium; its catalog row is adopted and synced. |
| `data/remote/BookFileProbe.kt` | `hasPdfSignature`, `isPdf` | PDF signature within the first kilobyte, beside `isEpub`. |
| `data/calibre/BookDownloader.kt` | `validateOpdsEpub` checks | OPDS downloads may be PDF as well as EPUB. |
| `data/opds/OpdsParser.kt` | `rankDownloads`, `parseEntry`, `OpdsBook.mediaType` | `application/pdf` acquisition links are offered after EPUB; the default format's media type is kept. |
| `data/opds/OpdsCatalogClient.kt` | `OpdsBook.toRemote` | Carries `mediaType` into `RemoteBook`. |
| `data/webdav/WebdavCatalogClient.kt` | walk and browse file filters | Lists `.pdf` files beside `.epub` ones; a `.pdf` carries `application/pdf` as its media type. |
| `ui/pdf/PdfReaderScreen.kt` | page view padding, selection popup offset, palette action | The page keeps clear of the status bar, navigation bar and display cutout using insets read ignoring bar visibility; when the chrome is shown the page is inset below the top bar and above the scrubber (which floats over the page on a short landscape viewport) so no line is covered, and the selection popup adds the same offset. A palette action opens display settings directly; the page tone and brightness are persisted and the view resumes the current page and offset after the UI is recreated. |
| `ui/pdf/PdfDocumentSession.kt`, `PdfPages.kt` | platform renderer | Use the backported renderer on Android 12–14 with S extension 13 or later. Other devices use the platform renderer, with text actions from Android 15. |
| `ui/pdf/PdfPageView.kt`, `PdfPaper.kt` | rendering, selection, navigation | Keep a small page preview under the sharp viewport and use its image mask in smart dark mode. Preserve the zoomed viewport during size changes. Resolve page targets and pass settled selection text and rectangles together. Extension across pages creates one highlight per page and anchors a note on the first page. |
| `ui/pdf/PdfSelectionMenu.kt`, `PdfReaderSheets.kt`, `PdfReaderViewModel.kt` | selection actions, search and display | Use reader action settings and the shared definition and note sheets. Invalidate stale search hits and capture current offsets before a delayed render. |
| `data/settings/ReaderPreferencesRepository.kt`, `PdfTone.kt` | `pdfFilterMode`, `pdfBrightness`, setters | Keep the stable PDF tone values 0–2, default missing values to Follow app, and back up the display preferences with the reader settings. |
| `MainActivity.kt` | `Route.Notes` | Merge `pdfbooks.db` highlights and notes into the library Notes list alongside EPUB rows; edits and deletes call `PdfAnnotationRepository` (and `requestBookSync`), and opening a PDF note starts its reader at the note page (`PdfReaderActivity.intent(..., page)`). |
| `data/remote/RemoteAccountRepository.kt`, `AppContainer.kt` | constructor, `carryPeerState`, `forgetSyncPeer` | `forgetPdfPeer`, `rekeyPdfPeer`, `pdfPeerOccupied` carry the peer-keyed `pdf_annotation_sync` states and `pdf_annotation_cursor` with the account, count them when checking a rekey target, and clear them on disconnect; `pdfPeerStore` reaches `pdfbooks.db` only when it already exists. |
| `data/pdf/PdfBooksDatabase.kt`, `PdfPeerSyncStore.kt` | peer-state DAO queries, store | Count, forget and rekey the PDF annotation sync states and cursor; `observeAllAnnotations` / `observeAllBooks` feed the library Notes list. |
| `ui/pdf/PdfReaderActivity.kt`, `PdfReaderViewModel.kt` | `EXTRA_PAGE`, constructor | An optional starting page from a note opens the PDF reader at that page; saved page and offset are used when none is given. |
| `ui/pdf/PdfPageView.kt`, `PdfCrop.kt` | crop mode, detection, centred layout | Automatic margin crop (default): detect the ink box on a 240px probe render, lay the kept region out centred when smaller than the viewport, manual insets trim the detected box; progress stays in whole-page fractions. |
| `ui/pdf/PdfReaderScreen.kt`, `PdfReaderSheets.kt`, `data/settings/ReaderPreferencesRepository.kt`, `PdfCropSettings.kt` | `PdfDisplaySheet`, `pdfCropMode`, `pdfCropInsets` | Crop section in display settings: Off/Auto/Manual, detect again, per-edge manual insets; stored beside `pdfFilterMode` and included in reader backup. |
| `data/library/AnnotationBackupRepository.kt`, `data/library/ReadingPositionBackupRepository.kt`, `data/pdf/PdfBackupMarks.kt`, `AppContainer.kt` | `pdf` property, `pdfContents`, `importPdf`, `pdfPosition` hook | PDF highlights, notes and bookmarks travel in `annotations.json` (Readium-shaped locators carrying the PDF page, rectangles and colour); PDF positions travel as Readium-shaped locators and restore back into `pdf_progress`; `AppContainer` supplies the pdfbooks.db writers. |

**Why.** PDF books are stubs on the shelf like Markdown; upstream paths that assume an EPUB file or a Readium locator must not touch them. A PDF offered by a remote catalog is downloaded by the shared worker, then imported into the PDF reader's own store instead of Readium, so a server's PDFs can be read and synced like locally imported ones.

**Check.** `PdfOutlineReaderTest` (synthetic fixtures plus real books through `PDF_REAL_FIXTURES`), `PdfRemoteAdoptionTest`, `BookFileProbeTest`, `OpdsGenericFeedTest`, `OpdsCatalogClientTest`, `:app:compilePlayDebugKotlin`, lint.
