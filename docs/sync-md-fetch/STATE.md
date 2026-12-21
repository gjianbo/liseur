# STATE — sync-md-fetch

任务：A（刷新自动取回服务器上的 MD bundle）+ B（App 内 MD 书上传入口）
仓库：`/Users/jianboguo/Work/ai_prodjct/liseur`（分支 `main`）
规格：见 [01-SPEC.md](01-SPEC.md)
状态：FROZEN（01-SPEC 第 5 节 8 条已全部裁定，不再开放）

## 1. 目标与范围

**目标**

- **A**：目录刷新时，服务器上已有、本机没有的 Markdown bundle 自动取回，落成 `md:` 书架行。复用 `MdBundleDownloadWorker`，不新建 worker、不写 `mdbooks.db`、不改协议。
- **B**：补上 App 内 Markdown 书的上传入口，且只在真正接受 bundle 的服务端出现（能力位判定，不在 UI 里判 `ServerKind`）。 **B 代码已在工作树，待验。**

**范围（做）**

- A 在 `RemoteCatalogRepository.refreshLocked()` 的两条成功路径（全量 walk、增量短路）上**就地收集** bundle 候选，不新增第二次全量目录遍历。
- A 的"本机是否已有"判据与 `unownedBundles()` 共用同一份实现：**已绑定 `remote_uuid` + 已持有摘要**（判据维持两条，不加第三条排除——`MdBundleDownloadWorker.rememberDigest` 早于第一次真机 bundle 下载（commit `6b44067a`，2026-12-15），见 01-SPEC 第 5 节 Q8）。
- A 新增设置：自动取回开关（默认开）、单轮上限 **3 本 / 200 MB 每轮**（按 `sizeBytes` 升序取，超出留到下次刷新）。排队默认不带 `batchId`（不发进度），只在设置页一行「上次自动取回 N 本」。
- A 在 `walk.complete=false` 的全量 walk 未走完一轮不排队（Q7）。
- B 把"这本 MD 书能不能上传"改成 uploader 能力位判定，替换 `BookActionState.canUpload` 里对 `isMarkdownBook()` 的无条件排除；`hasShareableFile` 不变。

**范围（不做）**

- C（M3 标注/笔记/书签同步）、D（per-work 顺序卡死）、E（账号级 AI/书库配置跨设备）、F（MD 位置冲突）均不在本任务。
- 不改 `MdBundleDownloadWorker` 的 `NetworkType.CONNECTED` 约束；不加冷启动触发器（见 01-SPEC 第 5 节 Q2）。
- 不给 MD 书加"分享文件/另存副本"；不改 `BrowseCatalogRepository.add()` 的 bundle 分流；不改 liseur-sync 协议与 `mdbooks.db` schema。

## 2. 验收标准

与 [01-SPEC.md](01-SPEC.md) 第 4 节一致，冻结如下（每条都能在单测或设备上判通过/失败）：

**A**

- A-1 短路路径含一条 bundle 新增条目（无绑定、无摘要）→ 排队恰好 1 次，`bookId`/`sha256` 与条目一致。
- A-2 同一刷新内 `allBooks` 调用次数：短路分支 0，全量分支 1。
- A-3 已绑定 `remote_uuid` 的 bundle、摘要已在本机的 bundle，各断言排队 0 次。
- A-4 `isMarkdownBundle=false` 的条目永不进入 bundle 排队。
- A-5 `unownedBundles()` 与刷新收集路径产出的 `remoteId` 集合完全相等。
- A-6 上限可判定（3 本 / 200 MB 每轮，按 `sizeBytes` 升序取，超出留到下次刷新）：给定 4 本候选（`sizeBytes` 1/2/3/4 MB）→ 单轮排队的 `bookId` 集合恰为最小的 3 本；给定 3 本候选（60/60/100 MB）→ 单轮排队恰为 2 本（120 MB）；第 4 本在下一次 `refreshLocked()` 仍进入候选并排队。
- A-7 A 先入队 `bookId=X` 后再 `enqueueAll(bundles=[X])`：唯一工作 1 个，batch total 等于带 tag 的工作数。
- A-8（设备）服务器新增一本、下拉刷新 → 5 分钟内书架出现 `md:` 行，点开可读。
- A-9（设备）关开关刷新 → `logcat -s MdBundleDownload` 无该 `bookId` 请求；开开关刷新 → 出现。
- A-10（设备）经 B 上传成功后自动刷新不得把该书再取一遍：无 `md-bundle-<bookId>` 行，书架 1 张卡。
- A-11 `walk.complete=false` 的全量 walk：已收集到 bundle 候选也不排队（调用次数 0）。
- A-12 判据只有两条（无第三条排除）：`source_url` 或标题与服务器某 bundle 相同、但无 `remote_uuid` 绑定也无摘要记录 → 该 bundle 仍排队 1 次。

**B**（B 代码已在工作树，待验）

- B-1 纯函数三例：liseur-sync + uploader 接受 bundle → true；calibre（uploader 不接受）→ false；无 uploader → false。
- B-2 对 `md:` 书，`canUpload` 按 B-1 三例分别为 true/false/false；`hasShareableFile` 恒 false。
- B-3（设备）liseur-sync 下上传本机 MD 书 → 服务器出现 `.zip`、`media_type=application/vnd.liseur.gitbook+zip`、`sha256` 与本机导出一致；本地行 `remote_uuid` 非空且 `url` 仍为 `md:`。
- B-4（设备）重复上传 → 服务器 `duplicate=true`，不新增第二张卡、不新增 `md_book` 行。
- B-5（设备）calibre-web / Komga 下 MD 书无上传入口，且 `upload_refusals` 中无该 `md:` url 的行。

## 3. 影响面

档位：P0。契约命中（不变量）：Provider-specific behavior stays behind the `data/remote/` contracts and `RemoteRouter`; callers do not branch on `ServerKind`；A local upload adopts the server identity without rewriting `books.url`；Uploads need both server and folder capability；Settings search only finds rows listed in `ui/settings/search/SettingsIndex.kt`。五类共享契约：无。详见 [02-IMPACT.md](02-IMPACT.md)。

候选文件 29 个（§1 表 35 行）：A 待实现 22 个路径，B 已改待验 9 个文件（两者重叠 2 个：LibraryViewModel.kt、docs/UPSTREAM_EDITS.md）。

- A 的落点：`RemoteCatalogRepository.refreshLocked()` 两条成功路径（短路 `:228-246` / 全量 walk `:290-312`）就地收集；`unownedBundles()` `:478-511` 的判据抽成一处共用；`MdBundleDownloadWorker.enqueue` `:170-206` 排队；`AppSettings.kt:406-476`/`:610-686`、`SettingsScreen.kt:101`、`SettingsIndex.kt:48`、9 个 strings locale、`docs/UPSTREAM_EDITS.md` 加行。
- B 已改待验：`RemoteSources.kt:502`（`BookUploader.acceptsBundles`）、`LiseurSyncUploadClient.kt:42`、`LibraryViewModel.kt:2362-2368`（`canUploadBundlesTo`）、`LibraryScreen.kt:1750-1757`、`UploadDestination.kt:48-58`（`canUploadBook`）、`MainActivity.kt:1834`、`ReaderActivity.kt:906`、`docs/UPSTREAM_EDITS.md` §26、`MarkdownUploadEntryTest.kt`（新）。
- 不碰：liseur-sync 服务端、`mdbooks.db` schema、`MdBundleDownloadWorker` 的 `NetworkType.CONNECTED`、`hasShareableFile`、`BrowseCatalogRepository.add()` 的 bundle 分流、`SyncableSettings`。弱相关：`BrowseCatalogRepository.add()` 的 bundle 分流无「本机是否已有」判定（01-SPEC 7.3，未纳入验收）。

## 4. 实现拆分与落点

**A — 本轮实现**

| 落点 | 文件 / 符号 | 做什么 |
|---|---|---|
| 唯一判据 | `data/remote/RemoteCatalogRepository.kt` → `unheldBundles(books)` | 抽自 `unownedBundles()` 的两条判据（`remote_uuid` 绑定 + MD 行摘要），`unownedBundles()` 与 `autoFetchBundles()` 共用（A-5 / A-12） |
| 候选收集 | `refreshLocked()` 短路分支读 `changes.books`；全量 walk 的 page 回调 `bundleCandidates += page.filter { it.isMarkdownBundle }` | 就地收集，不新增 allBooks（A-2） |
| 排队 | `autoFetchBundles()` → `bundleAutoFetchSelection()` → `BundleAutoFetch.enqueue(bookId, accountKey, sha256)`（不传 batchId） | `sizeBytes` 升序 → 3 本 / 200 MiB → 成功路径尾部才调；`walk.complete=false` 提前 return 前不调（A-11） |
| 构造注入 | `RemoteCatalogRepository(..., bundleAutoFetch: BundleAutoFetch? = null)` | 默认 null，7 处测试构造不改；`AppContainer.remoteCatalog` 生产接线 |
| 设置 | `data/settings/AppSettings.kt`：`bundle_auto_fetch`（默认 true）→ `bundleAutoFetch`；`bundle_auto_fetch_last` → `lastBundleAutoFetchCount: Int?`；`APP_BACKUP_TYPES` 加 `bundle_auto_fetch` | 开关 + 「上次自动取回 N 本」 |
| 设置页 | `ui/settings/SettingsScreen.kt`（Library 组 server 行下 SwitchRow + 一行 Text）、`ui/settings/search/SettingsIndex.kt` → `SettingsEntries.BundleAutoFetch`、`MainActivity.kt` → `onSetBundleAutoFetch` | 设置页入口与搜索登记 |
| 文案 | `app/src/main/res/values*/strings.xml` 9 locale：`settings_bundle_auto_fetch` / `_detail` / `_last` | — |
| 登记 | `docs/UPSTREAM_EDITS.md` §27 | 上游改动行 |

**B — 本轮补齐（仅测试可判定部分）**

- `ui/library/UploadDestination.kt` 新增纯函数 `bookActionUploadState(...)`；`ui/library/LibraryScreen.kt` 的 `BookActionsSheet` 改读它。
- `app/src/test/kotlin/com/chmouel/liseur/ui/library/MarkdownUploadEntryTest.kt` 追加 B-1 三例 `canUploadBundlesTo`、B-2 `BookActionState.canUpload` / `hasShareableFile` 三例、`acceptsBundles` 单测。
- B 的其余未提交改动原样保留（未回滚）。

**测试落点**：`app/src/test/kotlin/com/chmouel/liseur/data/remote/RemoteBundleAutoFetchTest.kt`（dev-2 后 20 个单测）。

**dev-2 修复落点（04-REVIEW-2）**：`RemoteCatalogRepository.kt` 新增按 `accountKey` 的 `carriedBundleCandidates`（开关关 / 本轮 cap 溢出 → 下一轮补排，B1/B2）；`autoFetchBundles(candidates, server)` 的 disabled 留痕 + enqueue 前再次比对账号；`unheldBundles` 的 `byRemoteUuids` 走 `chunkedForSql`；`BundleAutoFetch.record(accountKey, queued)` → `AppSettings.lastBundleAutoFetchAccount` → `SettingsScreen` 按账号显示；`docs/UPSTREAM_EDITS.md` 删孤立 anchor；新增 7 个单测（13 → 20）。

## 5. 验证记录

状态：DEV 完成（dev-2 修复后），待审核

- `./gradlew :app:testFossDebugUnitTest --offline` → BUILD SUCCESSFUL；537 类 / 6432 tests / 0 failures / 0 errors（`app/build/test-results/testFossDebugUnitTest/`，汇总 `docs/sync-md-fetch/logs/summary.md`）
- `./gradlew :app:lintFossDebug --offline` → BUILD SUCCESSFUL；0 errors（`app/build/reports/lint-results-fossDebug.txt`）
- `./gradlew :app:assembleFossDebug --offline` → BUILD SUCCESSFUL；`app/build/outputs/apk/foss/debug/app-foss-debug.apk`
- 新增 `RemoteBundleAutoFetchTest` 13 tests、`MarkdownUploadEntryTest` 10 tests、`RemoteCatalogRepositoryTest` 79 tests 全过
- dev-2 复跑：`./gradlew :app:testFossDebugUnitTest --offline` → BUILD SUCCESSFUL（1m 13s），**537 classes / 6439 tests / 0 skipped / 0 failures / 0 errors**；`RemoteBundleAutoFetchTest` 20 tests；lint 0 errors；assemble BUILD SUCCESSFUL，APK 58,581,731 bytes / 23:15
- dev-2 新增：`a bundle skipped while the switch is off is queued after the switch is turned back on`（B1）、`a cap-overflow bundle on the short-circuit path is queued on the next refresh`（B2）、3 个 selection 边界、`an enabled round that queues nothing records zero`、`the account is checked again before the enqueue`

| 验收 | 状态 | 证据 |
|---|---|---|
| A-1 | 通过（单测） | `app/build/test-results/testFossDebugUnitTest/TEST-com.chmouel.liseur.data.remote.RemoteBundleAutoFetchTest.xml` · `a bundle in an incremental changes page is queued once with its id and digest` |
| A-2 | 通过（单测） | 同上 · `a bundle in an incremental changes page is queued once with its id and digest`（allBooksCalls 0）· `a full walk reads the catalog once and queues the bundle it saw`（allBooksCalls 1） |
| A-3 | 通过（单测） | 同上 · `a bundle a shelf row is linked to is not queued again` · `a bundle whose digest a Markdown row already records is not queued again` |
| A-4 | 通过（单测） | 同上 · `an entry that is not a Markdown bundle never enters the bundle queue` |
| A-5 | 通过（单测） | 同上 · `unownedBundles and the refresh collect exactly the same remote ids` |
| A-6 | 通过（单测） | 同上 · `a round takes the three smallest and the fourth waits for the next refresh` · `a round stops at 200 MB even when the book count allows more` |
| A-7 | 通过（单测） | 同上 · `a bundle the refresh queued is still one unique work when download all queues it too` · `download all first leaves one unique work and a total equal to its tagged count` |
| A-8 | 未验证 | 设备项（真机 liseur-sync）；本轮无模拟器/真机 |
| A-9 | 未验证 | 设备项；本轮无模拟器/真机 |
| A-10 | 未验证 | 设备项；本轮无模拟器/真机 |
| A-11 | 通过（单测） | 同上 · `an incomplete walk does not queue the bundles it did see` |
| A-12 | 通过（单测） | 同上 · `a Markdown row with the same title does not stop the bundle being queued` |
| B-1 | 通过（单测） | `app/build/test-results/testFossDebugUnitTest/TEST-com.chmouel.liseur.ui.library.MarkdownUploadEntryTest.xml` · `canUploadBundlesTo answers from the uploader capability, not the kind` · `acceptsBundles is false by default and liseur-sync sets it true` |
| B-2 | 通过（单测） | 同上 · `a Markdown book's action state follows the three bundle answers and never shares a file` |
| B-3 | 未验证 | 设备项；本轮无模拟器/真机 |
| B-4 | 未验证 | 设备项；本轮无模拟器/真机 |
| B-5 | 未验证 | 设备项；本轮无模拟器/真机 |

## 6. 交付与回滚

交付物：工作树改动（未 commit、未 push）＋ `docs/sync-md-fetch/03-DEV.md` ＋ 本节 STATE 第 4–6 节 ＋ `docs/sync-md-fetch/logs/`。

构建产物：`app/build/outputs/apk/foss/debug/app-foss-debug.apk`（55,994,693 bytes，2026-12-21 21:47）。

本轮 A 新增/改的文件：`data/remote/RemoteCatalogRepository.kt`、`data/settings/AppSettings.kt`、`ui/settings/SettingsScreen.kt`、`ui/settings/search/SettingsIndex.kt`、`MainActivity.kt`、`AppContainer.kt`、`app/src/main/res/values*/strings.xml` 9 个、`docs/UPSTREAM_EDITS.md` §27、`app/src/test/.../RemoteBundleAutoFetchTest.kt`、`ui/library/UploadDestination.kt`、`ui/library/LibraryScreen.kt`、`MarkdownUploadEntryTest.kt`。

回滚：本轮无 commit，未 push。A 独有文件可直接还原；`MainActivity.kt` / `AppContainer.kt` / `LibraryScreen.kt` / `UploadDestination.kt` / `docs/UPSTREAM_EDITS.md` 里还有 B 的未提交改动，**不能整文件 checkout**，只能回退本轮 A 的 hunk（B 的改动必须保留）。回滚后重跑 `:app:testFossDebugUnitTest --offline` 确认既有 `RemoteCatalogRepositoryTest` 79 个仍过。重新验证命令：`./gradlew :app:testFossDebugUnitTest --offline`、`./gradlew :app:lintFossDebug --offline`、`./gradlew :app:assembleFossDebug --offline`。

dev-2 追加（04-REVIEW-2）：改 `RemoteCatalogRepository.kt`（carriedBundleCandidates、autoFetchBundles、unheldBundles 分片）、`AppSettings.kt`（lastBundleAutoFetchAccount）、`AppContainer.kt`（record 签名）、`SettingsScreen.kt`（按账号显示）、`docs/UPSTREAM_EDITS.md`（删 anchor）、`RemoteBundleAutoFetchTest.kt`（+7 tests）。重跑结果同上节。
