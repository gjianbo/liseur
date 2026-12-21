# 03-DEV — sync-md-fetch

阶段：dev-2

## 1. 改动清单（文件 → 改了什么）

| 文件 | 改了什么 | 对应验收 |
|---|---|---|
| `app/src/main/kotlin/com/chmouel/liseur/data/remote/RemoteCatalogRepository.kt` | 新增 `BundleAutoFetch`（enabled / enqueue / record 三个 suspend 回调）与构造参数 `bundleAutoFetch: BundleAutoFetch? = null`；`refreshLocked()` 短路分支读 `changes.books`、全量 walk 的 page 回调 `bundleCandidates += page.filter { it.isMarkdownBundle }` 就地收集；两条成功路径末尾调 `autoFetchBundles(...)`；`unheldBundles()` 抽出一份「本机是否已有」判据供 `unownedBundles()` 与刷新路径共用；新增 `autoFetchBundles()`、`bundleAutoFetchSelection()`、`BUNDLE_AUTO_FETCH_MAX_BOOKS = 3`、`BUNDLE_AUTO_FETCH_MAX_BYTES = 200 MiB` | A-1、A-2、A-3、A-4、A-5、A-6、A-11、A-12 |
| `app/src/main/kotlin/com/chmouel/liseur/data/settings/AppSettings.kt` | `AppSettings` 加 `bundleAutoFetch: Boolean = true`、`lastBundleAutoFetchCount: Int? = null`；`Keys.BUNDLE_AUTO_FETCH` = `bundle_auto_fetch`、`Keys.BUNDLE_AUTO_FETCH_LAST` = `bundle_auto_fetch_last`；读入与 `setBundleAutoFetch` / `setLastBundleAutoFetchCount`；`APP_BACKUP_TYPES` 加 `bundle_auto_fetch`（BOOLEAN） | 设置开关（A-9 的前置）、「上次自动取回 N 本」 |
| `app/src/main/kotlin/com/chmouel/liseur/ui/settings/SettingsScreen.kt` | `SettingsScreen(...)` 新参数 `onSetBundleAutoFetch: (Boolean) -> Unit = {}`；Library 组 server 行下加 `SwitchRow`（`settingsAnchor(SettingsEntries.BundleAutoFetch)`）与 `lastBundleAutoFetchCount?.let { Text(settings_bundle_auto_fetch_last, it) }` 一行 | 「上次自动取回 N 本」设置页一行 |
| `app/src/main/kotlin/com/chmouel/liseur/ui/settings/search/SettingsIndex.kt` | `SettingsEntries.BundleAutoFetch`（key `bundle_auto_fetch`，Route.Settings，section settings_library） | DEVELOPER.md:1264 的 settings search 不变量 |
| `app/src/main/kotlin/com/chmouel/liseur/MainActivity.kt` | `SettingsScreen(...)` 调用点加 `onSetBundleAutoFetch = { enabled -> scope.launch { repository.setBundleAutoFetch(enabled) } }` | 开关读写通路 |
| `app/src/main/kotlin/com/chmouel/liseur/AppContainer.kt` | import `BundleAutoFetch`；`remoteCatalog` 构造加 `bundleAutoFetch = BundleAutoFetch(enabled = { appSettings.current().bundleAutoFetch }, enqueue = { ... MdBundleDownloadWorker.enqueue(context, bookId, accountKey, sha256) }, record = { appSettings.setLastBundleAutoFetchCount(it) })` | 生产接线（A-1 的排队入口） |
| `app/src/main/res/values*/strings.xml`（9 个 locale：values / values-b+zh+Hans / values-cs / values-de / values-es / values-fr / values-it / values-pt / values-ru） | 新增 `settings_bundle_auto_fetch`、`settings_bundle_auto_fetch_detail`、`settings_bundle_auto_fetch_last` | 文案 9 locale |
| `docs/UPSTREAM_EDITS.md` | 新 §27（A 的 upstream 改动行，含表） | 01-SPEC §6 的登记 |
| `app/src/main/kotlin/com/chmouel/liseur/ui/library/UploadDestination.kt` | 新增纯函数 `bookActionUploadState(book, canUploadEpub, canUploadBundle, uploading, uploadHeld): BookActionState`（`canUpload = canUploadBook(...)`、`hasShareableFile = !book.isMarkdownBook()`） | B-2 可单测 |
| `app/src/main/kotlin/com/chmouel/liseur/ui/library/LibraryScreen.kt` | `BookActionsSheet` 的 `BookActionState` 改读 `bookActionUploadState(...)` 的两个字段；移除不再用的 `isMarkdownBook` import | B-2 可单测 |
| `app/src/test/kotlin/com/chmouel/liseur/data/remote/RemoteBundleAutoFetchTest.kt`（新） | 13 个单测：A-1、A-2、A-3×2、A-4、A-5、A-6×2、A-7×2、A-11、A-12、开关关 | A-1…A-7、A-11、A-12 |
| `app/src/test/kotlin/com/chmouel/liseur/ui/library/MarkdownUploadEntryTest.kt` | 追加 B-1 三例 `canUploadBundlesTo` 单测、B-2 `bookActionUploadState` 三例单测、`acceptsBundles` 默认 false / liseur-sync true 单测 | B-1、B-2、acceptsBundles |
| `docs/sync-md-fetch/logs/`（新） | `summary.md` + 三条 gradle 的日志 | 第 3、4 节 |

B 的原工作树未提交改动原样保留，未重新设计、未回滚。

## 2. 实现要点与 02-IMPACT §5 的 12 条确认

1. **判据抽哪、放哪、签名**：抽成 `RemoteCatalogRepository` 的 `private suspend fun unheldBundles(books: List<RemoteBook>): List<RemoteBook>`。它先 `books.filter { it.isMarkdownBundle }.distinctBy { it.remoteId }`，再按 `bookDao.byRemoteUuids(ids)` 的 `remoteUuid` 集合与 `bookDao.booksForSource(MdShelfBridge.SOURCE)` 的 `identityDao?.fingerprint(md.url)?.sha256?.lowercase()` 集合排除——只有这两条（A-12 不加第三条）。`unownedBundles()` 直接 `unheldBundles(listed).map { BulkBundle(...) }`；`autoFetchBundles()` 用同一函数。`changes.books` 与 `allBooks` 的 `RemoteBook` 都走 `LiseurSyncCatalogClient.books()` 同一个解析器，字段一致（含 `mediaType`、`sha256`、`sizeBytes`）。
2. **构造参数怎么注**：`RemoteCatalogRepository(..., private val bundleAutoFetch: BundleAutoFetch? = null)` 加在构造参数表最后、带默认 `null`（= 不自动取回，不碰 WorkManager）→ 7 处测试构造（`RemoteCatalogRepositoryTest.kt:200,252,1505,1553,1710,1977` 与 `ServerAccountLocalNetworkTest.kt:546`）一处不改。`BundleAutoFetch` 是同一文件里的 3 个 suspend 回调对象：`enabled` / `enqueue(bookId, accountKey, sha256)` / `record(queued)`。生产在 `AppContainer.remoteCatalog` 的构造里传。
3. **新设置键**：`bundle_auto_fetch`（boolean，默认 **true**）→ `AppSettings.bundleAutoFetch: Boolean`；`bundle_auto_fetch_last`（int）→ `AppSettings.lastBundleAutoFetchCount: Int?`（null = 从未取回）。`APP_BACKUP_TYPES` 只加 `"bundle_auto_fetch" to BackupValueType.BOOLEAN`（同 `upload_policy` 先例）；`bundle_auto_fetch_last` 是结果计数、不进备份。**不进** `syncableSettings()`——`device_settings` 语义不动（01-SPEC 2.2 的 E 不做）。
4. **「上次自动取回 N 本」落哪页**：`SettingsScreen` 的 Library 组、server account 行正下方：一个 `SwitchRow` + `settings.lastBundleAutoFetchCount?.let { Text(...) }` 一行；存 `AppSettings` 的 DataStore 键（跨重启保留，不备份不同步）。`SettingsEntries.BundleAutoFetch` 已登记并 `Modifier.settingsAnchor(...)`；最后计数那行不是可搜索设置行，不另立 entry。
5. **sizeBytes 为 null 怎么排**：排序键 `it.sizeBytes ?: Long.MAX_VALUE`（无大小的排最后）；预算里按 `0L` 计（不占 200 MB，但仍占 3 本名额）；同 size 用 `thenBy { it.remoteId }` 定序（确定性）。有 size 的按升序。
6. **Operation 要不要 await**：不 await。`enqueue` 回调只调 `MdBundleDownloadWorker.enqueue(context, bookId, accountKey, sha256)` 并丢掉返回的 `Operation`（同 `BrowseCatalogRepository` 调用点），刷新不阻塞在 WorkManager 调度上。
7. **收集放 forAccount 里外 / AccountChanged / store 先后**：候选只是内存 list，`page` 回调里在 `forAccount { store(...) }` 之前累加；真正 `autoFetchBundles(...)` 在每条成功路径的 `forAccount(server) { ...; finishCatalog(...) }` **之后**调用（`forAccount` 抛 `AccountChanged` 就进 catch，候选丢弃、不排队）。短路分支顺序是 `store(...)`（forAccount 内）→ `finishCatalog` → 出了 forAccount 才 `autoFetchBundles(changes.books, ...)`。
8. **refreshDetached 是否同样排队**：是。`refresh()` 与 `refreshDetached()` 都走同一个 `refreshLocked()`（`:137` / `:155`），所以连接账号后（ServerAccountViewModel:863）与 `BookUploadWorker.adopt()` 后（:292）的刷新同样排队。
9. **B-1 三例单测 / acceptsBundles 单测**：已补在 `MarkdownUploadEntryTest.kt`——`canUploadBundlesTo answers from the uploader capability, not the kind`（liseur-sync+accepts true→true；calibre uploader 不接受→false；router 无 uploader→false）、`acceptsBundles is false by default and liseur-sync sets it true`、`a Markdown book's action state follows the three bundle answers and never shares a file`（B-2）。
10. **BookOrbitUploadClient**：确认不覆写 `acceptsBundles` → 继承 `BookUploader.acceptsBundles` 默认 `false`（只有 `LiseurSyncUploadClient` 覆写 `true`）。未改其代码。
11. **docs/SERVER_CAPABILITIES.md**：不改。§Upload infrastructure 的 `canUploadTo()` 是接入清单概述，不是契约判据；B 的判据在 `BookUploader.acceptsBundles` 能力位与单测里，文档补行不在验收里。
12. **changes.books 是否带 sizeBytes**：带。`LiseurSyncCatalogClient.changes` → `books(rows)` → `book(json)`：`sizeBytes = json.optLong("size_bytes").takeIf { it > 0 }`（同 `allBooks` 的 `books(page)` 同一解析器），`sha256`、`media_type` 同样在 → A-6 的排序键可用。

其它落地决定：单轮上限是常量（`BUNDLE_AUTO_FETCH_MAX_BOOKS=3` / `BUNDLE_AUTO_FETCH_MAX_BYTES=200*1024*1024`，Q1 已裁定固定，不做用户可编辑设置）；`enqueue` 不传 `batchId`；`record(chosen.size)` 只在 `chosen.isNotEmpty()` 时调用（「上次自动取回 N 本」只在真有取回时出现）；开关 `enabled` 关时在 `autoFetchBundles` 入口直接 return（不查库、不排队）。

## 3. 构建与测试记录（命令 + 结果）

- `./gradlew :app:testFossDebugUnitTest --offline` → **BUILD SUCCESSFUL**（首次全量 1m 45s）。聚合 `app/build/test-results/testFossDebugUnitTest/TEST-*.xml`：**537 classes，6432 tests，0 skipped，0 failures，0 errors**。新增 `RemoteBundleAutoFetchTest` 13 tests / `MarkdownUploadEntryTest` 10 tests；既有 `RemoteCatalogRepositoryTest` 79 tests 全过；相关 `AppSettingsRepositoryTest` 33、`BackupPreferencesTest` 2、`SettingsSearchTest` 10、`UploadDestinationTest` 11、`UploadOnOpenTest` 10、`BooksToSendUpTest` 5、`AwaitingUploadTest` 14、`BookActionLayoutTest` 16、`LibraryViewModelTest` 10、`LibraryRefreshTest` 11 全过。
- `./gradlew :app:lintFossDebug --offline` → **BUILD SUCCESSFUL**（首次 7m 8s）；`app/build/reports/lint-results-fossDebug.txt`：**0 errors**，802 warnings，6 hints。
- `./gradlew :app:assembleFossDebug --offline` → **BUILD SUCCESSFUL**（首次 1m 31s）。
- 日志：`docs/sync-md-fetch/logs/summary.md`、`docs/sync-md-fetch/logs/testFossDebugUnitTest.log`、`docs/sync-md-fetch/logs/lintFossDebug.log`、`docs/sync-md-fetch/logs/assembleFossDebug.log`。

验收 → 单测对照（均见 `app/build/test-results/testFossDebugUnitTest/TEST-com.chmouel.liseur.data.remote.RemoteBundleAutoFetchTest.xml`）：

- A-1 → `a bundle in an incremental changes page is queued once with its id and digest`（queued 1，bookId=remoteId，sha256 相等，accountKey 相等）
- A-2 → 同上（`allBooksCalls == 0`）+ `a full walk reads the catalog once and queues the bundle it saw`（`allBooksCalls == 1`）
- A-3 → `a bundle a shelf row is linked to is not queued again`、`a bundle whose digest a Markdown row already records is not queued again`
- A-4 → `an entry that is not a Markdown bundle never enters the bundle queue`
- A-5 → `unownedBundles and the refresh collect exactly the same remote ids`（`assertEquals(Set, Set)`）
- A-6 → `a round takes the three smallest and the fourth waits for the next refresh`（1/2/3/4 MB → {b-1,b-2,b-3}；第 4 本下轮排到）、`a round stops at 200 MB even when the book count allows more`（60/60/100 → 2 本）
- A-7 → `a bundle the refresh queued is still one unique work when download all queues it too`、`download all first leaves one unique work and a total equal to its tagged count`
- A-11 → `an incomplete walk does not queue the bundles it did see`
- A-12 → `a Markdown row with the same title does not stop the bundle being queued`
- 开关 → `with the switch off nothing is queued`
- B-1 → `canUploadBundlesTo answers from the uploader capability, not the kind`；acceptsBundles → `acceptsBundles is false by default and liseur-sync sets it true`
- B-2 → `a Markdown book's action state follows the three bundle answers and never shares a file`

## 4. 构建产物路径

- APK：`app/build/outputs/apk/foss/debug/app-foss-debug.apk`（58,581,731 bytes，2026-12-21 23:15）
- 单测结果：`app/build/test-results/testFossDebugUnitTest/`
- lint 报告：`app/build/reports/lint-results-fossDebug.txt`
- 检查日志汇总：`docs/sync-md-fetch/logs/summary.md`

## 5. 偏离与未完成

- 无偏离；未改 01-SPEC 第 3 节验收标准，未碰 C/D/E/F。
- 未验证（设备项，本轮无模拟器/真机，留测试阶段）：A-8、A-9、A-10、B-3、B-4、B-5。对应理由：本轮只做 JVM 单测 + lint + foss debug 构建。
- 发现但未处理：`BrowseCatalogRepository.add()` 的 bundle 分流没有「本机是否已有」判据（01-SPEC 7.3，明确未纳入验收，未动）；`hasShareableFile = !book.isMarkdownBook()` 保持；`docs/SERVER_CAPABILITIES.md` 未改（§2 第 11 条）。
- 为让 B-2 可在 JVM 单测判定，把 `BookActionsSheet` 里两个字段的算式抽成 `bookActionUploadState(...)`（行为等价，仅抽函数）；B 的其余未提交改动原样未动。

## dev-2 修复（04-REVIEW-2）

### 阻塞项

- **B1（高）· 开关关掉的那轮会丢掉候选 → 已修**。`RemoteCatalogRepository` 新增按 `accountKey` 的 `carriedBundleCandidates: MutableMap<String, LinkedHashMap<String, RemoteBook>>`（内存，随 repository 实例）。`autoFetchBundles(candidates, server)` 不再在 `!enabled()` 处直接 return：总是先算 `unheld = unheldBundles(candidates + carried.values)`；开关关 → 把 `unheld` 记进 `carriedBundleCandidates[accountKey]` 后 return（不 enqueue、不 record）；下一次开关开 → `candidates + carried` 一起进 `unheldBundles` → `bundleAutoFetchSelection` → 同一 `remoteId` 被排队。补单测 `a bundle skipped while the switch is off is queued after the switch is turned back on`（off 刷新 completed、queued 空；`catalog.changes` 变空（游标已过）后 enabled 刷新 → queued == ["bundle-1"]）。
- **B2（中）· 短路路径的 cap 溢出 → 已修**。同一个 carry 也接住「本轮选满了没排上的」：`unheld - chosen` 留在 `carriedBundleCandidates[accountKey]`，下一轮即使 `changes.books` 为空也会被合并进候选。补短路分支用例 `a cap-overflow bundle on the short-circuit path is queued on the next refresh`（`changes` 4 本 1/2/3/4 MB → 首轮 b-1..b-3；`changes` 变空 → 第二轮只排 b-4）。

### 低严重度 3–9

3. **已修**：`record` 改为 `record(accountKey, queued)`，enabled 的每轮都 `record(accountKey, chosen.size)`（含 0，0 会清零）；`AppSettings` 加 `lastBundleAutoFetchAccount`（`bundle_auto_fetch_account`），`SettingsScreen` 只在 `lastBundleAutoFetchAccount == catalog?.accountKey` 时显示「上次自动取回 N 本」。补单测 `an enabled round that queues nothing records zero`。
4. **已修**：`autoFetchBundles` 在 `chosen.isNotEmpty()` 之后、enqueue 之前再次 `serverDao.get()` 比对 `accountKey` 与 `addedAt`（forAccount 的同一条件）；不一致 → 把 `unheld` 留进 carry 并 return。补单测 `the account is checked again before the enqueue`。
5. **已修**：补边界单测 `the selection allows exactly 200 MiB and stops one byte over`、`a bundle with no size sorts last and costs no budget`、`equal sizes break by remoteId and zero is a size`。
6. **已修**：A-3 的两个用例现在先 `assertTrue(result.completed)` 再 `assertTrue(capture.queued.isEmpty())`。
7. **已修**：删掉 `docs/UPSTREAM_EDITS.md` 里孤立的 `anchor` 一行。
8. **已修**：`unheldBundles` 的 `bookDao.byRemoteUuids(...)` 改为 `chunkedForSql`（`URL_CHUNK = 500`）分片，不再一次传全部 id。
9. **未修（写明）**：修它要么改 `MdBundleDownloadWorker.rememberDigest`（02-IMPACT 的划界：`MdBundleDownloadWorker` 除调用外不动），要么在 `unheldBundles` 加第三条排除（A-12 明确禁止）。liseur-sync 的 `book()` 每条都发 `sha256`（`json.optString("sha256").takeIf { it.isNotEmpty() }`），`sha256 == null` 的条目不是合法 liseur-sync 目录条目；保持现状并记录在案。

### dev-2 复跑

- `./gradlew :app:testFossDebugUnitTest --offline` → BUILD SUCCESSFUL（1m 13s）；**537 classes / 6439 tests / 0 skipped / 0 failures / 0 errors**（`RemoteBundleAutoFetchTest` 13 → **20** tests，`MarkdownUploadEntryTest` 10，`RemoteCatalogRepositoryTest` 79）。
- `./gradlew :app:lintFossDebug --offline` → BUILD SUCCESSFUL；`0 errors, 802 warnings, 6 hints`。
- `./gradlew :app:assembleFossDebug --offline` → BUILD SUCCESSFUL；`app/build/outputs/apk/foss/debug/app-foss-debug.apk`（58,581,731 bytes，2026-12-21 23:15）。
