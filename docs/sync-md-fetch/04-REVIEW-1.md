VERDICT: PASS

## 阻塞项
| # | 文件:行 | 问题 | 建议动作 | 档位 |
|---|---|---|---|---|

无阻塞项（0 条）。

## 已核对

- [x] 验收标准 A-1：通过。`RemoteBundleAutoFetchTest.kt:69-86` 用 `CatalogChanges("c1", false, listOf(bundle), emptyList())` 走短路分支，`capture.queued.size == 1`、`bookId == "bundle-1"`、`sha256 == "aa11"`（:80-82），`records == listOf(1)`（:84），`allBooksCalls == 0`（:85）。实现：`RemoteCatalogRepository.kt:264` 在短路分支尾部调 `autoFetchBundles(changes.books, server.accountKey)` → `unheldBundles`（:537-555）→ `bundleAutoFetchSelection`（:1106-1120）→ `enqueue(remoteId, accountKey, sha256)`（:572）。
- [x] 验收标准 A-2：通过。短路 `allBooksCalls == 0`（`RemoteBundleAutoFetchTest.kt:85`），全量 `== 1`（:97）；`CountingCatalog.allBooksCalls` 的计数在 :401、:418。实现：`refreshLocked` 只在 :315 调一次 `client.allBooks`，候选来自同一 page 回调（:324）；短路分支（:246-267）不调 `allBooks`。全文件 `client.allBooks` 仅 :315 与 :516（:516 是 `unownedBundles()` 的既有遍历，未动）。
- [x] 验收标准 A-3：通过。① remote_uuid 绑定：`RemoteBundleAutoFetchTest.kt:104-113`（mdRow remoteUuid="bundle-1" → `capture.queued.isEmpty()`，:112）；② 摘要：:116-135（`BookFingerprintRow(bookUrl="md:book-1", sha256="AA11")` → `queued.isEmpty()`，:134）。判据实现：`RemoteCatalogRepository.kt:540-541`（`byRemoteUuids`）与 :546-549（`booksForSource(SOURCE)` + `fingerprint(md.url)?.sha256?.lowercase()`）。
- [x] 验收标准 A-4：通过。`RemoteBundleAutoFetchTest.kt:140-149`：非 bundle 条目 → `capture.queued.isEmpty()`（:147），普通书目仍按原逻辑入库（:148 `getByUrl(...epub-1)` 非 null）。实现：`RemoteCatalogRepository.kt:324` 的 `page.filter { it.isMarkdownBundle }` 与 :538 的 `books.filter { it.isMarkdownBundle }`。
- [x] 验收标准 A-5：通过。`RemoteBundleAutoFetchTest.kt:154-184`：`fromUnowned = repo.unownedBundles().map{remoteId}.toSet()`（:178），`fromRefresh = capture.queued.map{bookId}.toSet()`（:180），`assertEquals(fromUnowned, fromRefresh)`（:183）是 Set 对 Set 的相等断言（:182 还钉死预期集合 `{bundle-free-1, bundle-free-2}`）。单一实现：`unownedBundles`（:523）与 `autoFetchBundles`（:570）都调同一个 `unheldBundles`（:537-555），无第二份判据。
- [x] 验收标准 A-6：通过。① 1/2/3/4 MB → 最小 3 本：`RemoteBundleAutoFetchTest.kt:189-201`（:200 集合 `{b-1,b-2,b-3}`，:201 size 3，隐含 b-4 不排队）；③ 第 4 本下轮仍排：:203-223（:223 `listOf("b-4")`）；② 60/60/100 MB → 2 本：:227-238（:236-237）。实现：`bundleAutoFetchSelection` 排序 `sizeBytes ?: Long.MAX_VALUE` 再 `remoteId`（:1107-1109）、3 本断（:1113）、200 MiB 预算（:1115）、常量 :1122-1123。
- [x] 验收标准 A-7：通过。A 先入队 → `md-bundle-bundle-a7` 唯一工作 1 个（`RemoteBundleAutoFetchTest.kt:316`），`enqueueAll` 后仍 1 个（:331）；A-first 时 accepted==0 → `bulkStore.clear()` → `store.current()==null`，走 :336-338 的 else 分支断言 accepted==0；download-all 先的 `batch.total == tagged` 在 :362-366，refresh 后仍等（:377-378）。同 `WORK_PREFIX` + KEEP（`MdBundleDownloadWorker.kt:161,201-205`）。
- [x] 验收标准 A-11：通过。`RemoteBundleAutoFetchTest.kt:243-255`：`complete=false` → `capture.queued.isEmpty()`（:253）且 `result == CatalogRefresh.None`（:254）。实现：`walk.complete=false` 在 `RemoteCatalogRepository.kt:394-408` 提前 return（:407），`autoFetchBundles` 在 :422，够不着。
- [x] 验收标准 A-12：通过。`RemoteBundleAutoFetchTest.kt:260-277`：同标题 MD 行（:265）不阻排，`queued == [bundle-1]`（:272），且 `unownedBundles()` 与 queued 集相等（:273-276）。`unheldBundles` 只有两条判据（:540-541 remote_uuid、:546-549 摘要），无第三条（无 title/source_url 比对）。
- [x] 验收标准 B-1：通过。`MarkdownUploadEntryTest.kt:112-125` 三例：liseur-sync + acceptsBundles=true → true（:115-117）；calibre uploader 不接受 → false（:118-123）；router 无 uploader → false（:124）。实现 `LibraryViewModel.kt:2362-2368`（`canUploadTo` + `uploaderFor(server.kind)?.acceptsBundles == true`），`RemoteSources.kt:502` 默认 false，`LiseurSyncUploadClient.kt:42` 覆写 true（另有 :162-165 的默认值/覆写单测）。
- [x] 验收标准 B-2：通过。`MarkdownUploadEntryTest.kt:129-158`：三例 `canUpload` 答案 `[true,false,false]`（:146），三例 `hasShareableFile` 均 false（:147-157）。实现 `UploadDestination.kt:66-75`（`bookActionUploadState` → `canUploadBook` :48-57，`hasShareableFile = !book.isMarkdownBook()`）与 `LibraryScreen.kt:1738-1744,1754-1755` 改读同一函数。

设备项（非本轮可判）：A-8、A-9、A-10、B-3、B-4、B-5 在 03-DEV §5 标「未验证」，本轮无设备，不计本轮判定，也不是阻塞项。

## 实现正确性

- 两条成功路径都收集：短路 `RemoteCatalogRepository.kt:262-266`（`autoFetchBundles(changes.books, server.accountKey)` :264，在 `forAccount` 块 :252-261 之外、`return` 前）；全量 walk :419-428（:422，在 :413-418 的 `forAccount` 之后）。`completed = true` 的 return 全仓只有 :266 与 :424-428 两处。
- 无第二次 allBooks：见 A-2 证据（`client.allBooks` 仅 :315 与 :516）。
- 判据单来源：`unheldBundles`（:537-555）唯一实现，`unownedBundles`（:523）与 `autoFetchBundles`（:570）同调。`unownedBundles` 的 LISEUR_SYNC 门（:509）与 `allBooks` 遍历（:516）原样保留。
- 上限与排序：见 A-6。`walk.complete=false` 不排队：见 A-11。
- 错误/异常路径：`forAccount` 在账号变掉时 throw AccountChanged（:1074-1085，:1084）；外层 catch :429-432 返回 `CatalogRefresh.None`。两条成功路径的 `autoFetchBundles` 都在最后一个 `forAccount` 块之后，账号变了到不了；page 回调里的 `forAccount`（:325）抛 AccountChanged 会穿过 `client.allBooks` 到 :429。其余提前 return（:184/:191/:195/:204/:211/:219）都不走排队。
- 默认与接线：构造参数 `bundleAutoFetch: BundleAutoFetch? = null`（:125），`autoFetchBundles` 先判 null（:568）；`AppContainer.kt:1458-1465` 生产接线（enabled 读设置，enqueue 调 `MdBundleDownloadWorker.enqueue(context, bookId, accountKey, sha256)` 不传 batchId，record 写 `setLastBundleAutoFetchCount`）。
- 设置：`AppSettings.kt:439-441,661-662,814-815,953-960,1647`；`SettingsScreen.kt:395-409`；`SettingsIndex.kt:94-97`；`MainActivity.kt:653`；9 个 locale strings 已加（如 `values/strings.xml:718-720`）。

## 不变量与边界

- 不 branch on ServerKind：`canUploadBundlesTo` 用 `router.uploaderFor(server.kind)?.acceptsBundles`（`LibraryViewModel.kt:2368`）能力位，无 kind 字面比较；UI 无新增 kind 分支。
- Markdown 隔离、不改协议、不改 mdbooks.db：本轮未改 `MdBundleDownloadWorker`（含 :184-188 的 `NetworkType.CONNECTED`）、`SyncableSettings`、`BrowseCatalogRepository`、`MdImporter`/`MdBundleExporter`；未改 liseur-sync 服务端；`mdbooks.db` schema 无改动。
- 边界：本轮触及的文件与 03-DEV §1 列表一致（RemoteCatalogRepository.kt、AppSettings.kt、SettingsScreen.kt、SettingsIndex.kt、MainActivity.kt、AppContainer.kt、9 strings、UPSTREAM_EDITS.md §27、UploadDestination.kt、LibraryScreen.kt、RemoteBundleAutoFetchTest.kt、MarkdownUploadEntryTest.kt）；未碰 C/D/E/F。
- 未改既有测试：`RemoteCatalogRepositoryTest.kt` 不在本轮改动文件里，79 tests 全过；新构造参数带默认值（:125）→ 7 处测试构造不用改。

## 偷工检查

- 无空断言：每条都引用具体的 assertEquals/assertTrue 与值（见「已核对」）。
- 未改软验收标准：01-SPEC §4 与 STATE §2 对读一致，03-DEV 未改 01-SPEC。
- §5 的 8 条裁定逐条落地：Q1 上限（:1106-1123）；Q2 无 Wi-Fi 限制/无新触发（未新增 NetworkType 判定，只挂 `refreshLocked` 两条路径）；Q3 不发进度（enqueue 不传 batchId，`AppContainer.kt:1460-1463`）＋ 设置页一行（`SettingsScreen.kt:402-409`）；Q4 能力位（`RemoteSources.kt:502` / `LiseurSyncUploadClient.kt:42` / `LibraryViewModel.kt:2362-2368`）；Q5 同批；Q6 接受；Q7 :394-408；Q8 判据只有两条（:540-554）。
- 产物可核验：`app/build/test-results/testFossDebugUnitTest/TEST-com.chmouel.liseur.data.remote.RemoteBundleAutoFetchTest.xml`（tests=13, failures=0）、`...TEST-com.chmouel.liseur.ui.library.MarkdownUploadEntryTest.xml`（tests=10, failures=0）；`app/build/reports/lint-results-fossDebug.txt:2858`（0 errors）；`app/build/outputs/apk/foss/debug/app-foss-debug.apk`；`docs/sync-md-fetch/logs/summary.md`。

## 非阻塞观察

- A-4 的单测只走了全量 walk 分支（`RemoteBundleAutoFetchTest.kt:140-149`），短路分支的过滤靠同一个 `unheldBundles`（`RemoteCatalogRepository.kt:538`）覆盖，没有单列短路反例。
- A-12 单测只造了同标题 MD 行（`RemoteBundleAutoFetchTest.kt:260-277`），未造 `source_url` 相同的 md_book 行；判据本身不读 md_book。
- A-7 的 A-first 用例在当前实现下 accepted==0 → `bulkStore.clear()`，`store.current()==null`，走的是 :336-338 的 else 分支；`batch.total == tagged` 只在 download-all-first 用例（:342-379）断言。
- `docs/UPSTREAM_EDITS.md:664` 有一行孤立的 `anchor` 字样，疑似编辑残留（不影响验收）。
