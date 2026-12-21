VERDICT: BLOCKED

## 阻塞项
| # | 文件:行 | 问题 | 建议动作 | 档位 |
|---|---|---|---|---|
| B1 | `app/src/main/kotlin/com/chmouel/liseur/data/remote/RemoteCatalogRepository.kt:569`（配合 :260、:264；`docs/sync-md-fetch/05-TEST.md:24`） | 开关关闭时被跳过的 bundle 在重新打开开关后不会再被自动取回，A-9「再打开开关刷新 → 出现」没有成立。off 的刷新已在 :260 用 `changes.cursor` 调 `finishCatalog` 把游标推进，:569 的 `!autoFetch.enabled()` 直接 return，不留下任何候选记录；重新打开开关的下一次 refresh 走短路分支（:246-267），`changes.books` 不含已被游标吃掉的那条，:264 的 `autoFetchBundles(empty)` 在 :569 立即返回。05-TEST 自己写「重开后同条不重来」，改用另一条 change 的 A9 新书2 充当「出现」的证据。 | 开关关闭时也要把本轮候选留痕（如记下跳过的 remoteId），重新打开后的一轮把它补排；或被开关挡掉的那轮不要推进 cursor，让下一轮重新读到候选。补一个「开关 off 刷新 → 开 刷新 → 同一 remoteId 被排队」的测试。 | 高 |
| B2 | `app/src/main/kotlin/com/chmouel/liseur/data/remote/RemoteCatalogRepository.kt:264`（配合 :246-267、:260；`app/src/test/kotlin/com/chmouel/liseur/data/remote/RemoteBundleAutoFetchTest.kt:189-223`） | A-6③「第 4 本在下一次 refreshLocked() 仍进入候选并排队」只在全量 walk 的 fake 下成立。A-6 的用例用 `CountingCatalog(pages=...)`（changes=null，每次都走 :315 的全量 walk）测。真实短路成功一次后 :260 已把 cursor 推进，下一次 refresh 的 `changes.books` 不再含第 4 本 → :264 拿到空候选 → 不排队（要等那 3 本下载完、`localDigest` 变了才回退到全量 walk；若它们下载失败就永远丢失）。「超出留到下次刷新」在短路路径不成立。 | 把本轮未选中的候选持久化/记住，下一轮补排（或在选中满额时强制下一轮走全量 walk）；给短路分支的 fake 补一条「先满额、下一次 refresh 仍排队」的用例。 | 中 |

## 发现（逐条：严重度 / file:line / 症状 / 为什么是 bug）

1. 【高】B1 —— `RemoteCatalogRepository.kt:569` + `:260` + `:264`；`05-TEST.md:24`。症状：关一次「自动取回」开关，期间服务器新增的 bundle 被 changes 游标吃掉；重新打开开关再刷新也不出现（05-TEST 用新 change 的 A9 新书2 才验到「出现」，同条 A9 新书自己写明「重开后同条不重来」）。为什么是 bug：A-9 的原文是「关掉开关 → 下拉刷新 → 该 bookId 无请求记录；再打开开关刷新 → 出现」，同一 bookId 并没有出现；代码上 `autoFetchBundles` 在 `!enabled()` 时 :569 直接 return，没有任何地方留下被跳过的候选，而 :260 已推进 `catalogCursor`，下一次短路分支的 `changes.books` 里没有它（:246-267 不会退到 :315 的 allBooks）。这是用户可见的「关一次开关就永久丢掉那批新书」。
2. 【中】B2 —— `RemoteCatalogRepository.kt:264,246-267,260`；`RemoteBundleAutoFetchTest.kt:189-223`。症状：A-6③ 的「第 4 本在下一次 refreshLocked() 仍进入候选并排队」只在 `changes == null` 的全量 walk fake 成立；在占多数的短路成功路径，下一次 refresh 的 `changes.books` 已不含第 4 本，`autoFetchBundles` 收到空 list → 不排队。为什么是 bug：cap 的「超出留到下次刷新」承诺在短路路径不成立（3 本下完、localDigest 变化前会一直空转；3 本下载失败则第 4 本永远不再排）。A-6 的用例没有覆盖短路路径。
3. 【低】`RemoteCatalogRepository.kt:571-573` + `AppSettings.kt:441` + `SettingsScreen.kt:402`。`record(chosen.size)` 只在 `chosen.isNotEmpty()` 时调用（:571 的 early return），0 本时既不写 0 也不清；且 `lastBundleAutoFetchCount` 是全局单值，切账号/断开不清。后果：「上次自动取回 N 本」在一轮 0 本之后仍是旧数字，换账号也沿用旧账号的计数。不是验收项，但属状态一致性瑕疵。建议：空轮写 0 或按 accountKey 存/清。
4. 【低】`RemoteCatalogRepository.kt:264,422` vs `:1074-1085`。`autoFetchBundles` 在最后一个 `forAccount(server)` 块**之后**、不在同一事务里：从 forAccount 返回后到 `enqueue` 之间还有 `enabled()`/`unheldBundles` 的挂起点，若这时切账号，会用旧 `accountKey` 入队。`MdBundleDownloadWorker.kt:47-50` 的 `expected != server.accountKey` 会 giveUp（不会跨账号下载），只留一个死工作项。低。
5. 【低】边界用例缺：`bundleAutoFetchSelection`（`RemoteCatalogRepository.kt:1106-1120`）的 `bytes + size > MAX`（:1115）是「恰好 200 MiB 通过、多 1 字节跳过」；`sizeBytes == null` 排 `Long.MAX_VALUE`、预算按 0 计（:1107-1114）；0 字节、同 size 的 remoteId 次序。`RemoteBundleAutoFetchTest` 的 A-6 只测了 1/2/3/4 MB 与 60/60/100 MB，这些边界没有断言。实现本身读起来正确（`>` 允许恰好等于），但没有用例钉住。
6. 【低】`RemoteBundleAutoFetchTest.kt:104-135` 的 A-3 两个用例只断言 `capture.queued.isEmpty()`，没有先断言 `refresh().completed`；一次提前 return 的 `CatalogRefresh.None`（异常被吞）也能让断言通过（同文件 A-1 的 :78、A-4 的 :145 都有 `assertTrue(...completed)`）。断言偏弱。
7. 【低】`docs/UPSTREAM_EDITS.md:664` 有一行孤立的 `anchor` 字样（编辑残留，非代码、不影响功能）。
8. 【低】`RemoteCatalogRepository.kt:540` 把全部 bundle id 一次传给 `bookDao.byRemoteUuids(...)`，没有走 :1133 的 `URL_CHUNK`（500）分片；项目 `minSdk = 26`（<31），bundle 数 >999 时会触 SQLite 变量上限。旧 `unownedBundles()` 也是同一写法，不是本轮新引入，但 `unheldBundles` 现在两条路径共用它。
9. 【低】`RemoteCatalogRepository.kt:553`：`sha256 == null` 的候选永远算 unheld。liseur-sync 每个条目都发 sha，但一旦某条缺 sha，下载成功后 `MdBundleDownloadWorker.kt:107` 的 `rememberDigest` 直接 return（不记摘要）→ 下一次 refresh 又把它当候选重排、重复导入。

## 已核对
- [x] 验收标准 A-1：通过。`RemoteBundleAutoFetchTest.kt:69-86`：`queued.size==1`、bookId=="bundle-1"、sha256=="aa11"、accountKey==server.accountKey、records==[1]、allBooksCalls==0；实现 `RemoteCatalogRepository.kt:264 → 567-574`。
- [x] 验收标准 A-2：通过。短路 `allBooksCalls==0`（`RemoteBundleAutoFetchTest.kt:85`），全量 `==1`（:97）；全文件 `client.allBooks` 只在 :315 与 :516（:516 是 `unownedBundles()` 原有遍历）。
- [x] 验收标准 A-3：通过（断言偏弱见发现 6）。`RemoteBundleAutoFetchTest.kt:104-113`（remote_uuid 绑定）、:116-135（摘要，`BookFingerprintRow.sha256="AA11"` 大写仍命中，:548 与 :553 两边都 lowercase）。
- [x] 验收标准 A-4：通过。`RemoteBundleAutoFetchTest.kt:140-149`：非 bundle → queued 空，epub 仍入库；:324 `page.filter { it.isMarkdownBundle }`、:538 同。
- [x] 验收标准 A-5：通过。`RemoteBundleAutoFetchTest.kt:154-184`：`assertEquals(Set, Set)`（:182-183）且钉死 `{bundle-free-1,bundle-free-2}`；两边同调 `unheldBundles`（:523 / :570）。
- [ ] 验收标准 A-6：①② 通过（`RemoteBundleAutoFetchTest.kt:189-238`）；③ 只在全量 walk fake 成立，短路路径不成立 → 阻塞项 B2。
- [x] 验收标准 A-7：通过。`RemoteBundleAutoFetchTest.kt:299-379` 两向用例；`MdBundleDownloadWorker.kt:161,201-205` 同一 unique name + KEEP。注：A-first 用例走 :336-338 的 else（accepted==0），`batch.total==tagged` 只在 download-all-first 用例断言（review-1 已记）。
- [x] 验收标准 A-8：通过。`05-TEST.md` §2 A-8 与 §4：模拟器/真机连 liseur-sync 后 books 4 条（1 EPUB + 3 md:），标题一致，点开进 MdReaderActivity，正文 1–25 段；`/tmp/sync-md-fetch-ui/EVIDENCE.md:6-13`。
- [ ] 验收标准 A-9：05-TEST §2 自注「重开后同条不重来」，用新 change 的 A9 新书2 代替「再打开开关刷新 → 出现」；同 bookId 的复开路径在代码上走不通 → 阻塞项 B1。
- [x] 验收标准 A-10：通过。05-TEST §2/§4：上传后无 md-bundle-<bookId>、logcat 无行、books 只 1 条。
- [x] 验收标准 A-11：通过。`RemoteBundleAutoFetchTest.kt:243-255`：complete=false → queued 空、result==CatalogRefresh.None；实现 :394-408 提前 return，:422 够不到。
- [x] 验收标准 A-12：通过。`RemoteBundleAutoFetchTest.kt:260-277`：同标题不阻排、queued==[bundle-1] 且与 unownedBundles 集合相等；`unheldBundles`（:537-555）只有 remote_uuid 与摘要两条，无 title/source_url 第三条。
- [x] 验收标准 B-1：通过。`MarkdownUploadEntryTest.kt:112-125` 三例 true/false/false；:162-165 acceptsBundles 默认 false / LiseurSyncUploadClient true；实现 `LibraryViewModel.kt:2362-2368`。
- [x] 验收标准 B-2：通过。`MarkdownUploadEntryTest.kt:129-158` 三例 canUpload true/false/false、hasShareableFile 恒 false；`UploadDestination.kt:66-75` 的 `bookActionUploadState` 与 `canUploadBook` :48-57 和原式等价（`destinationTakesIt && livesOnlyOnThisDevice() && !uploading && !uploadHeld`，`hasShareableFile = !book.isMarkdownBook()`）；`LibraryScreen.kt:1738-1744,1754-1755` 只改读这两个字段。
- [x] 验收标准 B-3：通过。05-TEST §2/§4：服务器 第一章 引言.zip、media_type=application/vnd.liseur.gitbook+zip、sha256 与本地导出一致、remote_uuid 非空、url 仍 md:。
- [x] 验收标准 B-4：通过（05-TEST 自述是清 remote_uuid 后复现重复上传）。
- [x] 验收标准 B-5：通过（05-TEST 自述用 remote_server.kind=CALIBRE 模拟，无真实 calibre-web 握手，已在 §3 披露）。

## 其余核对结论（未发现问题）

- 判据单来源：`unheldBundles`（`RemoteCatalogRepository.kt:537-555`）只此一处，`unownedBundles`（:523）与 `autoFetchBundles`（:570）同调；`heldIds` 来自 `byRemoteUuids`（:540-541，`Book.kt:1385` 限 `browse_server_id IS NULL`）；`heldDigests` 来自 `booksForSource(SOURCE)` + `fingerprint(md.url)?.sha256?.lowercase()`（:546-549）。大小写两边都 lower；null sha 落 `!in` 为 true（算未持有，与旧 `unownedBundles` 行为一致）。
- 候选收集：`bundleCandidates += page.filter { it.isMarkdownBundle }`（:324）在 `forAccount(server) { store(...) }`（:325）之前；短路分支 `autoFetchBundles(changes.books, ...)`（:264）在 `forAccount` 块（:252-261）之后、`return` 之前。`walk.complete=false`（:394-408）与 `AccountChanged`（:429-432）都到不了 :422。`refreshLocked` 只有 :266 与 :424-428 两处 `completed=true`。
- 开关：`AppContainer.kt:1459` 的 `enabled = { appSettings.current().bundleAutoFetch }` 读的是 current()（新值），不是快照；`autoFetchBundles` 在 :569 先于 `unheldBundles` 返回（不查库、不排队）。
- 重复刷新：同一 `md-bundle-<id>` unique name + `ExistingWorkPolicy.KEEP`（`MdBundleDownloadWorker.kt:161,201-205`），未完成时再次 enqueue 被忽略；成功后 `rememberDigest`（:76,102-120）写摘要 → `unheldBundles` 排除。无重复 enqueue。
- 设置面：`AppSettings.kt:439-441`（bundleAutoFetch 默认 true、last 默认 null）、:661-662 键、:814-815 读、:953-960 setter、:1647 `APP_BACKUP_TYPES` 只加 `bundle_auto_fetch`（last 不进，符合 03-DEV §2#3）；`SettingsIndex.kt:94-97` entry 与 `SettingsScreen.kt:400` 的 `settingsAnchor(SettingsEntries.BundleAutoFetch)` 对上（`SettingsScreen.kt:395-409`）；9 个 locale（values / zh-Hans / cs / de / es / fr / it / pt / ru）三键齐全，`settings_bundle_auto_fetch_last` 均为 `%1$d`；`MainActivity.kt:653` 已接 `onSetBundleAutoFetch`。
- B 抽函数等价性：`bookActionUploadState`（`UploadDestination.kt:66-75`）= 原 `BookActionState.canUpload = (if (book.isMarkdownBook()) canUploadBundleToServer else canUploadToServer) && book.livesOnlyOnThisDevice() && !uploading && !uploadHeld` 逐项一致，`hasShareableFile` 仍 `!book.isMarkdownBook()`；`LibraryScreen.kt` 已无 `isMarkdownBook` 引用。
- 回归：`RemoteCatalogRepositoryTest` 79 tests 0 failures（XML 第 2 行）；`bundleAutoFetch` 默认 null → `autoFetchBundles` 第一行 `?: return`（:568）不触任何查询，既有 allBooks 计数断言不受影响；`unownedBundles()` 语义由同一 `unheldBundles` 承接，:331-408 三条原测试通过。
- 产物：`app/build/test-results/testFossDebugUnitTest/TEST-com.chmouel.liseur.data.remote.RemoteBundleAutoFetchTest.xml`（tests=13, failures=0）、`...MarkdownUploadEntryTest.xml`（tests=10, failures=0）、`...RemoteCatalogRepositoryTest.xml`（tests=79, failures=0）。
- 边界：改动文件与 03-DEV §1 清单一致，未见越界；`docs/UPSTREAM_EDITS.md:664` 的孤立 `anchor` 见发现 7。
