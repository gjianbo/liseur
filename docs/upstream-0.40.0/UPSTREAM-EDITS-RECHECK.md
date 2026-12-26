# upstream-0.40.0 · docs/UPSTREAM_EDITS.md 33 条 re-check（dev-1）

对象：`docs/UPSTREAM_EDITS.md` 的 `### 1`..`### 33`（`grep -c '^### '` = 33，847 行 / 57,707 B）。
时点：merge 之后 HEAD = `a2e26deafa56952d2ce8ae742f476f36a66d87ec`（`merge: Sync upstream v0.40.0`）。
方法：逐节读 `File(s)` / `Where` / `Marker`；对 `File(s)` 路径 `git ls-files` 确认存在，`git grep -n 'FORK(gjianbo/liseur)' <file>` 数标记行；无 Marker 的条目按该节 `Where` 的符号 `grep -n`。行号 = 当前 HEAD。

| # | 条目 | 结论 | 证据（当前 HEAD） |
|---|---|---|---|
| 1 | Sync skips Markdown books | 已被 §6 取代（该 filter 已不在） | `LiseurSyncPositionSync.kt` 无 `isMarkdownBook`（git grep 0）；§6 行 L968 `moreMarkdown = timedStage("markdown")` 的 Markdown 阶段仍在。§1 的 `.filterNot { it.isMarkdownBook() }` 按 §6 「run() 的 book list drops filterNot」不再保留 |
| 2 | The fork ships under its own application id | 通过 | `app/build.gradle.kts:55,62` FORK 2 行；`applicationId com.hnwd.liseur` 在（:57）|
| 3 | Uploading a Markdown book exports it first | 通过 | `BookUploadWorker.kt:85,322` FORK 2 行；`book.isMarkdownBook()` 在 :90,:325 |
| 4 | A catalog book says what its bytes are | 通过（无 Marker） | `RemoteBook.kt:93 mediaType`、`:103-104 isMarkdownBundle`；`LiseurSyncCatalogClient` `media_type` 在 |
| 5 | A bundle downloads through its own worker | 通过 | `BrowseCatalogRepository.kt:285,766` FORK 2 行 |
| 6 | The Markdown position pass, and the shelf row it shares | 通过 | `LiseurSyncPositionSync.kt:109 markdown` 参数、`:968 moreMarkdown`、`:972 markdown?.sync` |
| 7 | A bundle is not a catalog row | 通过 | `RemoteCatalogRepository.kt:740` FORK + `isMarkdownBundle` skip；`LiseurSyncPositionSync.kt:819,882,969,1778` 4 行 FORK |
| 8 | A Markdown book has a digest but no file | 通过 | `BookFingerprintStore.kt:46`、`WorkResolver.kt:86`、`WorkIdentifiers.kt:55` FORK 各 1 行 |
| 9 | Bundles in "download all" | 通过（无 Marker） | `BulkDownload.kt:77 BulkBundle`、`:109 bundles`；`BookDownloadRepository.kt:184 remoteBundles` |
| 10 | ImmersiveMode lives in reader/chrome | 通过 | `ReaderScreen.kt:278` FORK（+974,6737 共 3 行）；`reader/chrome/ImmersiveMode.kt` 存在 |
| 11 | ReadingScrubber can leave a band out | 通过（无 Marker，默认 true） | `ReadingProgressUi.kt:867 showChapterCount: Boolean = true`；`MdReaderControls.kt:117` 在用 |
| 12 | The upstream Release workflow stays upstream | 通过 | `.github/workflows/release.yml:39` FORK 1 行 |
| 13 | The EPUB selection bar carries the AI explain action | 通过 | `SelectionActionLayout.kt:16`、`SelectionPopup.kt:99`、`ReaderScreen.kt:974` FORK 3 行 + 3 个文件 5 行 |
| 14 | An EPUB passage gives translation a source when the book does not | 通过 | `ReaderScreen.kt:6737` FORK 1 行（同文件 3 行） |
| 15 | The free catalog is Gutenberg in Chinese, and only Gutenberg | 通过（无 Marker） | `data/opds/FreeCatalog.kt`、`GutenbergBrowse.kt`、`StarterCatalog.kt` 存在（git ls-files），`FreeCatalog` 符号在 |
| 16 | A fifth server kind: WebDAV | 通过 | 6 个文件 22 行 FORK（`ServerKind.kt`、`WebdavFolderPicker.kt` 等；`data/webdav/` 在） |
| 17 | The Chinese–Chinese dictionary answers definitions first | 通过 | `DefinitionSheet.kt:269` FORK 1 行；`ReadingNavigationScreen.kt:253` |
| 18 | A saved library can be named, and its start folder picked | 通过 | `display_name` 列 + `91→92` 在 94 schema；`LiseurDatabase.kt` autoMigrations 91→92；`RemoteServer.kt` 有 displayName |
| 19 | A settings backup carries Markdown books | 通过（无 Marker） | `SettingsBackupRepository.kt:486 mdUrls`、`:134 mdBookCount` 在；`AnnotationBackupRepository.kt` md 分支在 |
| 20 | A settings backup carries every catalog | 通过 | 5 文件 8 行 FORK（`AccountBackup.kt`、`CatalogBackup.kt`、`ConnectionBackupRepository.kt`、`SettingsBackupRepository.kt`、`AppContainer.kt`） |
| 21 | Backup restore preserves book identities and reconnectable libraries | 通过 | 5 文件 21 行 FORK（`BookBackupRepository.kt`、`LocalLibraryRepository.kt` 等） |
| 22 | Statistics says why, and can fall back on request | 通过 | `LiseurSyncSnapshots.kt:63`、`ReadingStatsViewModel.kt:351` FORK 2 行 |
| 23 | One transition for every screen | 通过 | `MainActivity.kt:731` FORK 1 行；`transitionSpec` 处 |
| 24 | A folder cannot be entered from inside itself | 通过（无 Marker） | `BrowseLibrariesViewModel.kt:608 openCategory()` 在 |
| 25 | A pull on the saved libraries checks them | 通过 | `BrowseLibrariesScreen.kt`、`BrowseLibrariesViewModel.kt`、`BrowseCatalogRepository.kt` FORK 2 行 |
| 26 | Sending a Markdown book up is asked as its own question | 通过 | `LiseurSyncUploadClient.kt` acceptsBundles、`UploadDestination.kt` canUploadBook 在（FORK 1 行：UploadDestination） |
| 27 | A catalog refresh fetches the Markdown bundles this device does not hold | 通过 | 5 文件 20 行 FORK（`RemoteCatalogRepository.kt` 10 行、`AppContainer.kt` 等） |
| 28 | The account card says how many Markdown positions were skipped | 通过 | 3 文件 9 行 FORK（`ServerAccountScreen.kt:1380,1653`、`ServerAccountViewModel.kt:175,243,1170`） |
| 29 | Markdown annotations get their device key and signal a book sync | 通过 | `AppContainer.kt` 8 行 FORK（221,247,258,641,935,1152,1713,1822） |
| 30 | Markdown annotations ride the Markdown stage and follow their account | 通过 | 3 文件 18 行 FORK（`RemoteAccountRepository.kt:126..1459`、`MdAnnotationSync.kt`、`LiseurSyncPositionSync.kt`） |
| 31 | The EPUB annotation pass ignores Markdown books and Markdown rows | 通过 | `LiseurSyncAnnotations.kt:11,126,143,190,315` FORK 5 行 |
| 32 | Offline engine voices are deduplicated across locale aliases | 通过（无 Marker） | `tts/DeviceVoices.kt`（DeviceVoice、languages、offline）与 `tts/DeviceSpeechService.kt` 存在，`DeviceVoice` 类型在 `DeviceSpeechService.kt:89` |
| 33 | Room schema numbering after the audiobook merge | 通过 | `LiseurDatabase.kt:70 version = 94`、`:76-78 autoMigrations`；`app/schemas/.../93.json` + `94.json` 存在 |

结论汇总：1 条（§1）是合并前就已被 §6 取代的旧文（不改它，只记）；其余 32 条在 merge 后仍在（文件存在 + 标记/符号命中）。总 FORK(gjianbo/liseur) 标记 81 行 / 28 文件，与 4e12123 基线逐文件一致（见 `logs/dev-1-fork-grep.txt`）。本轮 merge 只动 `app/build.gradle.kts` 2 行版本号（versionCode 133→144、versionName 0.39.5→0.40.0），不涉及其余 32 条的文件；`docs/UPSTREAM_EDITS.md` 本身 `git diff 4e12123 HEAD -- docs/UPSTREAM_EDITS.md` 为空（仍 33 条）。
重点第 2 条：`app/build.gradle.kts` 是本 merge 唯一触碰的文件 —— `FORK(gjianbo/liseur)` 2 行仍在（:55,62），`applicationId = "com.hnwd.liseur"` 在 :57，`ndk { abiFilters += "arm64-v8a" }` 在 :65。
