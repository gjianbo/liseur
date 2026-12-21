VERDICT: PASS

## 阻塞项
| # | 文件:行 | 问题 | 建议动作 | 档位 |
|---|---|---|---|---|

无阻塞项（0 条）。04-REVIEW-2 的 B1、B2 本轮核实已修，修复未引入新的阻塞级缺陷。

## 已核对

- [x] 04-REVIEW-2 B1 / 验收标准 A-9（同一 remoteId 复开可排）已修：`RemoteCatalogRepository.kt:136` 新增按 accountKey 的 `carriedBundleCandidates`；`autoFetchBundles` 的 `!autoFetch.enabled()` 分支（`:584-594`）不再丢弃本轮 `unheld`，而是写进 `carriedBundleCandidates[accountKey]`（`:590-591`）后 return，下一轮 `:582-583` 的 `unheldBundles(candidates + carried.values)` 把 carry 并回 → `bundleAutoFetchSelection`（`:595`）→ `enqueue`（`:605`）。新单测 `RemoteBundleAutoFetchTest.kt:300-323`：off 轮 `completed` 且 queued 空（`:314-315`）→ `catalog.changes = CatalogChanges("c2", false, emptyList(), emptyList())`（`:318`，模拟游标已过）→ enabled 后 `queued == ["bundle-1"]`（`:322`）。断言钉的就是同一 remoteId。
- [x] 04-REVIEW-2 B2 / 验收标准 A-6③（短路路径 cap 溢出）已修：`RemoteCatalogRepository.kt:608-615` 把 `unheld - chosen` 写回 carry（`chosenIds` `:608`、`remaining` `:609`、`:610-615`），下一轮 candidates 为空时 `:582-583` 仍合并。新单测 `RemoteBundleAutoFetchTest.kt:327-350`：changes 4 本 1/2/3/4 MB → 首轮 `{b-1,b-2,b-3}`（`:341`），`changes` 置空后第二轮 `["b-4"]`（`:349`）。
- [x] carry 设计复核（无阻塞级新风险）：判据仍单来源——carry 每轮经 `unheldBundles`（`:583` → `:544-564`）重筛，无第三条判据，已下载/已绑定会由 `:548-558` 的 heldIds/heldDigests 从 carry 滤掉。账号——carry 按 `accountKey` 分桶（`:136`），`:598-603` 在 `chosen` 之后、`enqueue`（`:604-606`）之前再次 `serverDao.get()` 比对 `accountKey` + `addedAt`（同 `forAccount` `:1120` 的判据），单测 `RemoteBundleAutoFetchTest.kt:389-409` 钉住。并发——carry 只在 `refreshLocked` 内读写，`refreshLocked` 只经 `refreshing` Mutex 进入（`:162`、`:178-183`）。内存态、跨账号残桶等见下。
- [x] 低 3：已修。`record` 签名改 `(accountKey, queued)`（`:92`），enabled 每轮都 `autoFetch.record(accountKey, chosen.size)`（`:607`，含 0）；`AppSettings.kt:443,665,819,962-966` 新增 `lastBundleAutoFetchAccount` 并随 count 同写；`SettingsScreen.kt:402-403` 只在账号相同才显示；单测 `RemoteBundleAutoFetchTest.kt:381-387`。
- [x] 低 4：已修。`:598-603` 的账号复核在 enqueue 前生效（见上）；单测 `:389-409`。
- [x] 低 5：已修。边界三测 `RemoteBundleAutoFetchTest.kt:354-379`（恰好 200 MiB / 多 1 字节、无 size 排最后不占预算、同 size 按 remoteId、0 是 size）。
- [x] 低 6：已修。A-3 两例先 `assertTrue(result.completed)`（`:112`、`:135`）再断言 queued 空。
- [x] 低 7：已修。`docs/UPSTREAM_EDITS.md` 已无孤立 `anchor` 行（全文件 `anchor` 只在 :53、:60 的正文里）。
- [x] 低 8：已修。`RemoteCatalogRepository.kt:548-550` 的 `byRemoteUuids` 走 `chunkedForSql`（`URL_CHUNK = 500`，`:1175-1181`）。
- [x] 低 9：未修；理由大体成立，但「只能二选一」不严密——可在候选入口（`bundleAutoFetchSelection` 前）丢弃 `sha256.isNullOrBlank()` 的条目，既不动 `MdBundleDownloadWorker` 也不加「已持有」第三判据。非阻塞。
- [x] 其余验收（A-1…A-5、A-7、A-11、A-12、B-1、B-2）与 04-REVIEW-2 结论一致，dev-2 未改这些路径；本轮 XML 复核 `app/build/test-results/testFossDebugUnitTest/TEST-com.chmouel.liseur.data.remote.RemoteBundleAutoFetchTest.xml:2` tests=20 skipped=0 failures=0 errors=0，`...RemoteCatalogRepositoryTest.xml:2` tests=79，`...MarkdownUploadEntryTest.xml:2` tests=10；`app/build/reports/lint-results-fossDebug.txt:2858` 0 errors。
- [x] 未改软断言：既有断言原样保留（如 `RemoteBundleAutoFetchTest.kt:84` records==[1]），A-3 只增 `assertTrue(result.completed)`，无删除断言。
- [x] 边界：dev-2 改动仍在 03-DEV / STATE 登记的范围内（RemoteCatalogRepository.kt、AppSettings.kt、SettingsScreen.kt、AppContainer.kt、UPSTREAM_EDITS.md、RemoteBundleAutoFetchTest.kt），未越界。

## 低严重度发现（不阻塞）

1. 【低】`RemoteCatalogRepository.kt:136`：carry 是进程内内存态。进程被杀/重启即清空，而开关关的那轮 `finishCatalog` 已推进 `catalogCursor`（`:267` / `:424`），重启后 `changes.books` 不再含该条 → B1 的洞在「中间进程被杀」这条路径上仍开。建议：carry 落盘（按 accountKey），或开关关的那轮不推进 cursor / 下一轮强制全量 walk。非阻塞：A-9 的同进程序列已由 `:300-323` 单测覆盖。
2. 【低】`RemoteCatalogRepository.kt:136`：`carriedBundleCandidates` 按 accountKey 分桶，但账号断开/换号后旧桶不清（只有成功轮后 remove 本桶，`:611`）；同 accountKey 重连会沿用旧 carry。不同账号不会串。体量受目录未下载 bundle 数约束（非无限），但长驻内存。
3. 【低】`RemoteCatalogRepository.kt:583`：carry 每轮重筛不校验服务器目录是否还列该 bundle；服务器删掉后仍会被 enqueue 一次（worker 404 失败后从 carry 清掉）。无验收覆盖。
4. 【低】`RemoteCatalogRepository.kt:583`：开关关闭时现在也会先跑 `unheldBundles`（`:583` 在 `:584` 之前），之前 enabled 短路是不查库的——开关关的每次刷新多一遍 DB 读（booksForSource + fingerprint）。性能小回归。
5. 【低】`RemoteCatalogRepository.kt:607`：enabled 的每轮都 `record(accountKey, chosen.size)`（含 0），设置页「上次自动取回 N 本」会在每次空刷新后显示 0（低 3 的有意修法）。语义从「上次有取回」变「最近一轮」。
6. 【低】`RemoteCatalogRepository.kt:598-603`：账号复核是普通读（非 `forAccount` 的 inTransaction），check 到 `forEach enqueue`（`:605`，suspend）之间仍有挂起点；`MdBundleDownloadWorker.kt:47-50` 的 expected accountKey 兜底（giveUp，不下载）。同 04-REVIEW-2 低 4 的残留。
7. 【低】`docs/sync-md-fetch/05-TEST.md:24,48` 的 A-9 设备记录是 dev-2 前实现的实测（自述「重开后同条不重来」），dev-2 只复跑 JVM 单测，未重跑设备；本轮 A-9 的「同条复开」以 `RemoteBundleAutoFetchTest.kt:300-323` 单测为证，设备复测待做。设备项非本轮可判，不阻塞。
