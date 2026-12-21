# 02-IMPACT — sync-md-fetch

档位：P0
契约命中：Provider-specific behavior stays behind the `data/remote/` contracts and `RemoteRouter`; callers do not branch on `ServerKind`；A local upload adopts the server identity without rewriting `books.url`；Uploads need both server and folder capability；Settings search only finds rows listed in `ui/settings/search/SettingsIndex.kt`

**为什么是 P0。** B 已经动了 `data/remote` 的公共接口能力位：`BookUploader.acceptsBundles`（`RemoteSources.kt:502`，默认 false；`LiseurSyncUploadClient.kt:42` 覆写 true），并由 `canUploadBundlesTo(server, router)`（`LibraryViewModel.kt:2362-2368`）把同一个答案供给书库页、阅读器、上传提示三处——这一条命中「跨模块公共契约（`data/remote` 的接口/能力位）」。改动面也 ≥5 个文件：B 已改 7 个 Kotlin 文件 + `docs/UPSTREAM_EDITS.md`，另加 1 个新测试；A 还要动 `RemoteCatalogRepository`、`AppSettings`、设置页、`SettingsIndex` 与 9 个 locale 的 strings。01-SPEC 第 5 节 8 条已全部裁定，没有要用户点头的取舍。

**五类共享契约（数据库字段 / 接口路由 / 序列化字段名 / 事件名 / 技能或 preset 的输出格式）命中：无。** 01-SPEC 2.2 明确不改 liseur-sync 协议、不新增服务端接口、不改 `mdbooks.db` schema；本任务也不动任何既有 DB 字段、路由、事件名。上面「契约命中」一行列的是 AGENTS.md / DEVELOPER.md 的不变量（必须守住的边界），不是五类共享契约。

> 行号是 2026-12-21 本轮阅读的当前工作树（含未提交的 B 改动）观察值。01-SPEC 第 7 节已提醒该树被并发改过——定位以「符号名 + 行号」成对看，符号名是可靠锚点。

## 1. 受影响文件与符号（候选）

### A — 待实现（候选）

| 文件 | 符号 | 为什么在候选里（证据 file:line） |
|---|---|---|
| `app/src/main/kotlin/com/chmouel/liseur/data/remote/RemoteCatalogRepository.kt` | `refreshLocked()` | 两条成功路径的收集点：增量短路分支 `:228-246`（读 `changes.books`，`:235`、`:239`；`:245` 提前 `return CatalogRefresh(completed = true, …)`）；全量 walk 的 page 回调 `:290-312`；`walk.complete=false` 的提前 return `:368-382`（`:381`）。其余提前 return：`:166`、`:173`、`:177`、`:186`、`:193`、`:201`。`client.changes` `:210`、`client.allBooks` `:290` 是 A-2 计数的两处；方法体 `:162-434`。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/remote/RemoteCatalogRepository.kt` | `unownedBundles()` | 判据唯一来源：`:494-495` 按 `remote_uuid` 排除（`bookDao.byRemoteUuids`）；`:500-503` 按 MD 行摘要排除（`bookDao.booksForSource(MdShelfBridge.SOURCE)` + `identityDao?.fingerprint(md.url)`）；`:504-509` 过滤；`:510` 映射 `BulkBundle`。它自己 `:486` 又走一遍 `client.allBooks`；`:478-511` 全段。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/remote/RemoteCatalogRepository.kt` | `store()` | `:616-622` 的 `if (remote.isMarkdownBundle) return@forEach`——bundle 不建 shelf 行，候选只能从 walk/changes 的 `RemoteBook` 拿，不能从库里拿。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/remote/RemoteCatalogRepository.kt` | `RemoteCatalogRepository` 构造 `:90-108` | 现在没有 settings、没有排队依赖（也没有 `Context`）；生产构造 `AppContainer.kt:1442-1454`，测试直接构造 7 处（`RemoteCatalogRepositoryTest.kt:200,252,1505,1553,1710,1977`、`ServerAccountLocalNetworkTest.kt:546`）——新增参数须有默认值。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/remote/RemoteBook.kt` | `isMarkdownBundle` `:102-103`；`sizeBytes` `:26` | 判 bundle 的唯一定义（`mediaType == MdBundle.MEDIA_TYPE`）；A-6 的排序键 `sizeBytes: Long?` 可空。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/markdown/MdShelfBridge.kt` | `SOURCE` `:24` | `unownedBundles()` 摘要来源的字面量（`bookDao.booksForSource(SOURCE)`，RemoteCatalogRepository.kt:501）。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/db/Book.kt` | `remoteUuid` `:68`；`byRemoteUuids` `:1386` | 判据一（已绑定 `remote_uuid`）的字段与查询。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/db/WorkIdentity.kt` | `fingerprint(bookUrl)` `:182` | 判据二读的摘要（`identityDao?.fingerprint(md.url)`，RemoteCatalogRepository.kt:502）。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/liseursync/MdBundleDownloadWorker.kt` | `enqueue(...)` `:170-206` | 排队入口：参数 `:170-176`（`batchId: String? = null` `:175`）、`WORK_PREFIX` `:161`、`NetworkType.CONNECTED` `:184-188`、batch tag `:194-198`、`enqueueUniqueWork(KEEP)` `:201-205`。A 只调不改。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/calibre/BookDownloadRepository.kt` | `enqueueAll(...)` `:332-400`；bundle 排队 `:379-388`；`remoteBundles` `:184`、`:290` | 「下载全部」的现存 bundle 排队，A-7 的撞车面；`confirmMembership` `:412-413`、`setTotal` `:398` 的 total 对齐。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/calibre/BulkDownload.kt` | `BulkBundle` `:77-81` | 候选的载体：`remoteId`、`sha256`、`bytes`。 |
| `app/src/main/kotlin/com/chmouel/liseur/AppContainer.kt` | `remoteCatalog` 构造 `:1442-1454`；`bundleDownload` 先例 `:1505-1508`；`remoteBundles` `:849` | 唯一生产构造点；浏览页的 bundle 排队回调可照抄；`unownedBundles()` 的接线。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/remote/BrowseCatalogRepository.kt` | `bundleDownload` 参数 `:291`；`add()` `:760-806`（bundle 分流 `:769`、排队 `:800-802`） | 现有 bundle 排队先例；本任务不改（01-SPEC 2.2）；「判据只有一份」唯一可能被破坏的旁路（01-SPEC 7.3）。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/settings/AppSettings.kt` | `AppSettings` `:406-476`；`Keys` `:610-686`；读 `:700-853`；`setUploadPolicy` `:940-942`；`APP_BACKUP_TYPES` `:1604-1663` | 新设置项照既有键的加法：数据类字段（`uploadPolicy` `:437`）+ `Keys.UPLOAD_POLICY` `:656` + 读取 `:807` + setter `:940`。新键要不要进 `APP_BACKUP_TYPES` 要定。 |
| `app/src/main/kotlin/com/chmouel/liseur/ui/settings/SettingsScreen.kt` | `SettingsScreen(...)` `:101`；`SettingsGroup` 各段 `:182-475` | 设置页既有入口（「上次自动取回 N 本」一行的候选落点）。 |
| `app/src/main/kotlin/com/chmouel/liseur/ui/settings/ServerAccountScreen.kt` | `uploadPolicy` 区 `:1387-1388`、`:1691-1702`（`if (server.canUpload) ServerSection(upload_policy)`） | 现有上传设置的所在页，另一候选落点。 |
| `app/src/main/kotlin/com/chmouel/liseur/ui/settings/ServerAccountViewModel.kt` | `uploadPolicy` 状态 `:179`；collect `:290-295`；`setUploadPolicy` `:873-874`；`downloadAll` `:1041-1063` | 设置值→UI 的既有通道；「下载全部」的入口（`enqueueAll` 调用 `:1063`）。 |
| `app/src/main/kotlin/com/chmouel/liseur/ui/settings/search/SettingsIndex.kt` | `SettingsEntries` `:48`；`entry(...)` `:51-59` | DEVELOPER.md:1264 的不变量：新 settings 行必须登记 `SettingsEntry` 并挂 `Modifier.settingsAnchor`。 |
| `app/src/main/res/values*/strings.xml` | 9 个 locale 文件 | AGENTS.md 要求用户可见文案同改 en/fr/cs/es/ru/it/de/pt-BR/zh-Hans（`values`、`values-cs`、`values-de`、`values-es`、`values-fr`、`values-it`、`values-pt`、`values-ru`、`values-b+zh+Hans`）。 |
| `docs/UPSTREAM_EDITS.md` | 新 §26 `:606-633`（B 已加）；§9 bundle `:218`；`:188` 的 bundle 跳过行 | fork 的 Markdown 改上游文件要登记；A 改 `RemoteCatalogRepository.kt`（上游文件）还要加一行。 |
| `app/src/test/kotlin/com/chmouel/liseur/data/remote/RemoteCatalogRepositoryTest.kt` | 79 个 `@Test` / 114 处 `.refresh()`；bundle 用例 `:314`、`:331`、`:350`、`:386`；`FakeCatalog` `:176-194`；`repository(...)` `:196-226`、`:252-270` | 所有 `refreshLocked()` 行为都靠它；加排队回调须有默认值不破这 7 处构造；`allBooks` 计数断言 `:107`、`:435`、`:442`、`:1579`、`:1585`、`:2768`、`:2771`。 |
| `app/src/test/kotlin/com/chmouel/liseur/ui/settings/ServerAccountLocalNetworkTest.kt` | `RemoteCatalogRepository(...)` `:546` | 另一处直接构造（新增构造参数须有默认）。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/remote/BookUploadWorker.kt` | `adopt()` `:292` `container.remoteCatalog.refreshDetached()` | 上传成功后自动刷新 → A-10 的入口。 |
| `app/src/main/kotlin/com/chmouel/liseur/ui/library/LibraryViewModel.kt` | `refreshCatalog` `:919`、`:1888`、`:2064` | 下拉刷新 / 系列操作后的 refresh 入口。 |
| `app/src/main/kotlin/com/chmouel/liseur/ui/settings/ServerAccountViewModel.kt` | `catalog.refreshDetached` `:863` | 连接账号后的刷新入口。 |
| `docs/SERVER_CAPABILITIES.md` | `canUploadTo()` 清单 `:214`；Upload infrastructure `:195-218` | 文档列了 upload 能力位的既有清单；B 的 `acceptsBundles` / `canUploadBundlesTo` 是否要补一行，待确认。 |

### B — 已改，待验（工作树未提交）

| 文件 | 符号 | 为什么在候选里（证据 file:line） |
|---|---|---|
| `app/src/main/kotlin/com/chmouel/liseur/data/remote/RemoteSources.kt` | `BookUploader.acceptsBundles` `:502`（接口 `:490`） | 已改，待验：默认 `false` 的能力位（doc comment `:491-501`）。 |
| `app/src/main/kotlin/com/chmouel/liseur/data/liseursync/LiseurSyncUploadClient.kt` | `acceptsBundles` `:42` | 已改，待验：liseur-sync 覆写 `true`。 |
| `app/src/main/kotlin/com/chmouel/liseur/ui/library/LibraryViewModel.kt` | `canUploadBundlesTo` `:2362-2368`；`canUploadBundlesToServer` `:310`；赋值 `:1216`；`awaitingUpload` 调用 `:1236-1239`；`booksToSendUp` 调用 `:1526-1531`；`uploadOnOpen` `:2447-2460`；`booksToSendUp` `:2484-2499`；`awaitingUpload` `:2509-2516`；`uploadableHere` `:2535-2536`；`mayGoUp` `:2525` | 已改，待验。 |
| `app/src/main/kotlin/com/chmouel/liseur/ui/library/LibraryScreen.kt` | `canUploadBundleToServer` 参数 `:1706`；`canUpload = canUploadBook(...)` `:1750-1757`；调用点 `:1416` | 已改，待验。 |
| `app/src/main/kotlin/com/chmouel/liseur/ui/library/UploadDestination.kt` | `canUploadBook` `:48-58` | 已改，待验：新纯函数。 |
| `app/src/main/kotlin/com/chmouel/liseur/MainActivity.kt` | `:1834` | 已改，待验：`BookActionsSheet` 调用点加 `canUploadBundleToServer`。 |
| `app/src/main/kotlin/com/chmouel/liseur/reader/ReaderActivity.kt` | `:906`（import `:71`） | 已改，待验：`uploadOnOpen(..., bundlesAccepted = canUploadBundlesTo(server, container.remoteRouter))`。 |
| `docs/UPSTREAM_EDITS.md` | §26 `:606-633` | 已改，待验：B 的登记（新表 + why + Check）。 |
| `app/src/test/kotlin/com/chmouel/liseur/ui/library/MarkdownUploadEntryTest.kt` | 新文件（1-119 行） | 已改，待验：`canUploadBook` / `uploadOnOpen` / `awaitingUpload` / `booksToSendUp` 的测试。 |

## 2. 调用点 / 调用者（谁会被改到）

**A — 进入 `refreshLocked()` 的全部路径（都会跑 A 的收集）**

- `RemoteCatalogRepository.refresh()` `:152-159` → `:155` 调 `refreshLocked()`（`refreshing.tryLock()` 在 `:153`）。
- `RemoteCatalogRepository.refreshDetached()` `:130-149` → `:137` 调 `refreshLocked()`。
- → `LibraryViewModel.kt:919`（`refreshCatalog = { timedRefresh("catalog") { catalog.refresh() } }`，下拉刷新）、`:1888`、`:2064`；`ServerAccountViewModel.kt:863`（连接账号后）；`BookUploadWorker.kt:292`（`adopt()` 后 `refreshDetached()`，A-10）。
- `refreshLocked()` 只被上面两处调用（全仓 grep：`:137`、`:155`）。

**A — `unownedBundles()` 的全部调用者**

- `AppContainer.kt:849` `remoteBundles = { remoteCatalog.unownedBundles() }` → `BookDownloadRepository.kt:184`（构造参数）→ `:290` `bulkEstimate()` → `ServerAccountViewModel.kt:1031` → `downloadAll` `:1063` → `enqueueAll` `:332`。
- 单测：`RemoteCatalogRepositoryTest.kt:342`、`:382`、`:407`。

**A — `MdBundleDownloadWorker.enqueue` 的签名与所有调用点**

- 签名 `MdBundleDownloadWorker.kt:170-176`：`enqueue(context, bookId, accountKey, sha256, batchId = null)`，返回 `androidx.work.Operation`（`:176`）。全仓调用点只有 2 处：`BookDownloadRepository.kt:380-386`（`enqueueAll` 的 bundle 循环，传 `batchId`）；`BrowseCatalogRepository.kt:801`（经 `bundleDownload` 回调 `:291`，`AppContainer.kt:1505-1508` 接 `MdBundleDownloadWorker.enqueue(context, bookId, accountKey, sha256)`）。新调用点将是 `RemoteCatalogRepository.refreshLocked()` 的收集路径（默认不传 `batchId`，`MdBundleDownloadWorker.kt:175`）。
- `enqueueAll` 的调用点：`ServerAccountViewModel.kt:1063`（`downloadAll`）。
- `BulkBundle` 的产出点：`RemoteCatalogRepository.kt:510`；消费：`BookDownloadRepository.kt:344`、`:379-388`。

**A — 设置与设置页的既有入口**

- `AppSettingsRepository.settings`（`AppSettings.kt:855` 的 `current()` 与相邻的 `settings` flow）——`ServerAccountViewModel.kt:290-295` 的 `appSettings.settings.collect { … uploadPolicy … }` 是读法示例；`setUploadPolicy` `:940-942` 是 setter 示例；`MainActivity.kt:1522` 的 `onSetUploadPolicy = viewModel::setUploadPolicy` 是绑定示例。
- `SettingsScreen.kt:101` 的 `SettingsScreen(...)` 参数表（`:101-136`）；`SettingsGroup` 段 `:182-475`；`SettingsIndex.kt:48-59` 的 `SettingsEntries.entry(...)`。
- `ServerAccountScreen.kt:1691-1702`：`if (server.canUpload) ServerSection(upload_policy)` 的现成区（`:1387-1388` 是它的参数声明）。

**B — 已改符号的调用点（已改，待验）**

- `canUploadBundlesTo(server, router)` 的调用点：`LibraryViewModel.kt:1216`、`:1239`、`:1531`；`ReaderActivity.kt:906`（import `:71`）。定义 `:2362-2368`。
- `canUploadBook(...)` 的调用点：`LibraryScreen.kt:1750-1757`（唯一）；定义 `UploadDestination.kt:48-58`。
- `uploadOnOpen(...)` 的调用点：`LibraryViewModel.kt:2492`（`booksToSendUp` 内）、`ReaderActivity.kt:900-907`（`bundlesAccepted = …` 在 `:906`）；测试 `UploadOnOpenTest.kt:57,72,88,101,111,113,121`、`UploadDestinationTest.kt:146-152`。
- `booksToSendUp(...)`：`LibraryViewModel.kt:1526-1531`；测试 `BooksToSendUpTest.kt:22,30,37,44,59`、`UploadDestinationTest.kt:135`。
- `awaitingUpload(...)`：`LibraryViewModel.kt:1236-1239`；测试 `AwaitingUploadTest.kt:18,24,30,36,41,54`、`UploadDestinationTest.kt:136`。
- `uploadableHere(...)`：`LibraryViewModel.kt:2458`、`:2515`（`mayGoUp` 仍在 `:2525`）。
- `acceptsBundles` 的读者：`LibraryViewModel.kt:2368`（`router.uploaderFor(server.kind)?.acceptsBundles == true`）；`RemoteRouter.kt:77` 的 `uploaderFor(kind)` 是路由器入口。`BookUploader` 的实现：`LiseurSyncUploadClient.kt:39`（覆写 true）、`BookOrbitUploadClient.kt:60`（不覆写，继承 false）。
- `LibraryUiState.canUploadBundlesToServer`：`LibraryViewModel.kt:310`（字段）→ `:1216`（赋值）→ `LibraryScreen.kt:1416` / `MainActivity.kt:1834`（两个 `BookActionsSheet` 调用点）→ `LibraryScreen.kt:1706`（参数）→ `:1753`（`canUploadBundle = …`）。

## 3. 测试面（现有测试、会被打破的断言）

**会被 A 碰到的现有测试（`RemoteCatalogRepositoryTest.kt`，79 个 `@Test`、114 处 `.refresh()`）**

- `:314` `a bundle in the catalog does not become a library row`：walk 里已经出现一个 `media_type = MdBundle.MEDIA_TYPE` 的条目（`:318`）→ A 之后它会成为候选、会被排队；`:326` 的 `rows.size == 1` 仍应成立，但需要 fake 排队捕手（默认无注入时不能真调 WorkManager）。
- `:331` `a bundle the catalog lists is offered for download all`、`:350` `a bundle already on the device is not offered again`、`:386` `a bundle uploaded from this device is not offered again`：`unownedBundles()` 的现有行为（A-5 的基线），判据抽取后必须原样通过。
- `allBooks` 调用次数断言：`:107` 0、`:435`/`:442` 1→2、`:1579`/`:1585` 1→2、`:2768`/`:2771` 1→2 —— 任何第二次 `allBooks` 都会打破它们（A-2 的现成保护）。
- 直接构造 `RemoteCatalogRepository(...)` 的 7 处：`:200`、`:252`、`:1505`、`:1553`、`:1710`、`:1977` 和 `ServerAccountLocalNetworkTest.kt:546` → 新构造参数必须带默认值。
- `FakeCatalog` `:176-194` 目前只回放 walk，不数 `allBooks`（`walks` 字段只在 `CountingCatalog:121-142` 里）；A-2 的断言要用带计数的 fake。
- `app/src/test/kotlin/com/chmouel/liseur/data/liseursync/` 没有 `MdBundleDownloadWorker` 的单测（只有 `MdBundleFetcherTest.kt`）——排队次数只能用 fake 队列捕手，不去起 WorkManager。

**会被 B 签名改到的现有测试**

- `UploadOnOpenTest.kt`：`:57,72,88,101,111,113,121` 调 `uploadOnOpen`，`booksToSendUp` 在 `:113`；新增的 `bundlesAccepted` 有默认值（`LibraryViewModel.kt:2453`）→ 这些调用不变；`decide(...)` 辅助在 `:119-121`。
- `BooksToSendUpTest.kt`：`:22,30,37,44,59` 调 `booksToSendUp`；`AwaitingUploadTest.kt`：`:18,24,30,36,41,54` 调 `awaitingUpload`；`UploadDestinationTest.kt:135-136`。
- `UploadDestinationTest.kt:169-183` 的 `router()` 用动态代理的 `BookUploader`（`:173-175` 的 `error("not asked")`）——若新路径对它读 `acceptsBundles` 会抛；这些测试没走 `canUploadBundlesTo`，不破。
- `BookActionLayoutTest.kt:35`/`:97` 只设 `BookActionState.canUpload` 布尔，不经 `canUploadBook`，不受影响。
- `BulkDownloadTest.kt:215-227` 的 `limitedTo` bundle 切片不受影响（`BulkBundle` 未改）。
- `MarkdownUploadEntryTest.kt`（新、未跟踪、119 行）：覆盖 `canUploadBook`、`uploadOnOpen`、`awaitingUpload`、`booksToSendUp`；**没有** B-1 要的三例 `canUploadBundlesTo` 单测，也没有 `acceptsBundles` 单测（见 §5）。

## 4. 不碰的（明确划界）

- `liseur-sync` 服务端（`/Users/jianboguo/Work/ai_prodjct/liseur-sync`，只读）——不改协议、不新增路由、不改 `internal/api/catalog.go`/`upload.go`（01-SPEC 2.2「不改 liseur-sync 协议、不新增服务端接口」）。本任务不改服务端。
- `mdbooks.db` schema / `MdImporter` / `MdBundleExporter`——不写不改（01-SPEC 2.2）。
- `MdBundleDownloadWorker` 的 `NetworkType.CONNECTED` 约束 `:184-188` 不改；不做 Wi-Fi 限制、不加冷启动触发（Q2）。
- `hasShareableFile = !book.isMarkdownBook()`（`LibraryScreen.kt:1747`）保持不变；不给 MD 书加分享/另存。
- `BrowseCatalogRepository.add()` 的 bundle 分流（`BrowseCatalogRepository.kt:769-802`）不改（01-SPEC 2.2）。
- `unownedBundles()` 保留不动（01-SPEC 2.2）；`AppContainer.kt:849` 的 `remoteBundles` 接线不动。
- `SyncableSettings.kt:70-429` 的 `syncableSettings()` 与 `device_settings` 语义不改（01-SPEC 2.2 的 E 不做）。
- `RemoteBook.isMarkdownBundle`（`RemoteBook.kt:102-103`）与 `MdBundle.MEDIA_TYPE`（`MdBundle.kt`）不动。
- 不新建 worker；不改 `MdBundleDownloadWorker` 除调用外的任何代码。
- 不做 01-SPEC 2.2 的 C/D/E/F。
- 不碰 `BookOrbitUploadClient.kt:60`（不覆写 `acceptsBundles`，继承 false）和 calibre/Komga（无 uploader，`RemoteRouter.uploaderFor` `:77` 返回 null）。
- `docs/project-analysis/*`、`docs/adr/*` 不改；`docs/` 里只有 `docs/UPSTREAM_EDITS.md` 要加行（A），`docs/SERVER_CAPABILITIES.md:214` 的清单看要不要补（见 §5）。
- 排除生成物：`build/`、`*.lock`、`*.g.dart`（grep 时排除；`tmp/` 下的旧副本不算源码）。

**弱相关（不进硬候选，留一行给管家去问）**：`BrowseCatalogRepository.add()` 的 bundle 分流（`BrowseCatalogRepository.kt:769-802`）没有「本机是否已有」判定，只靠 worker 的 KEEP 挡重复排队——是「判据只有一份」唯一可能被破坏的旁路（01-SPEC 7.3，明确未纳入验收）；`hasShareableFile` 的 `!book.isMarkdownBook()`（`LibraryScreen.kt:1747`）同属相邻不改项。

## 5. 待开发确认（只列问题，不下结论）

1. 「同一份判据」抽成什么、放哪里、签名？（`unownedBundles()` 的判据在 `RemoteCatalogRepository.kt:494-509`，其中 `identityDao?.fingerprint(md.url)` 是 suspend，`:501-503`；`changes.books` 的 `RemoteBook`（`RemoteSources.kt:30-35`）与 `allBooks` 的 `RemoteBook` 字段是否一致？）
2. `RemoteCatalogRepository` 现在没有 settings、没有 `Context`（构造 `:90-108`）；`MdBundleDownloadWorker.enqueue` 要 `Context`（`:171`）。注入走构造参数还是照 `BrowseCatalogRepository.bundleDownload`（`:291`、`AppContainer.kt:1505-1508`）的回调？默认值怎么让 7 处测试构造不破？
3. 新设置键：键名、默认值、放 `AppSettings` 哪个字段？要不要进 `APP_BACKUP_TYPES`（`:1604-1663`）或 `syncableSettings()`（`SyncableSettings.kt:70`）？（01-SPEC 2.2 说不改 `device_settings` 语义。）
4. 「上次自动取回 N 本」一行落哪页：`SettingsScreen`（`:101`）还是 `ServerAccountScreen` 的 upload policy 区（`:1691-1702`）？存哪里、跨重启要不要留？新 settings 行要不要按 DEVELOPER.md:1264 进 `SettingsEntries`（`SettingsIndex.kt:48`）？
5. `sizeBytes` 为 null 的候选怎么排、算不算进 200 MB 预算（`RemoteBook.sizeBytes: Long?` `:26`，`BulkBundle.bytes: Long?` `:79`）？同 size 怎么定序？
6. 每次 `enqueue(...)` 的 `Operation` 要不要 `await()`（`enqueueAll` 在 `BookDownloadRepository.kt:388` await，`BrowseCatalogRepository.kt:801` 不 await）？
7. 候选收集放 `forAccount(server)`（`RemoteCatalogRepository.kt:234`/`:299`）的里还是外？`AccountChanged`（`:399`）被 catch 时已收集的候选是否丢弃？短路分支 `store(...)`（`:238-239`）与收集的先后？
8. 走 `refreshDetached()`（`:130-149`，`ServerAccountViewModel.kt:863`、`BookUploadWorker.kt:292`）的刷新是否同 `refresh()` 一样排队（同一个 `refreshLocked`，`:137` 与 `:155`）？
9. B-1 要求的三例 `canUploadBundlesTo` 纯函数单测现在没有（`MarkdownUploadEntryTest.kt:18-98` 只覆盖 `canUploadBook`/`uploadOnOpen`/`awaitingUpload`/`booksToSendUp`），`acceptsBundles` 也没有单测（`LiseurSyncUploadClientTest` 无此项）——要不要补？
10. `BookOrbitUploadClient`（`:60`）不覆写 `acceptsBundles`，继承默认 false——确认它不接受 bundle？
11. `docs/SERVER_CAPABILITIES.md:214` 的 `canUploadTo()` 清单要不要补 `canUploadBundlesTo` / `acceptsBundles` 一行？
12. 全量 walk 的 `walk.complete=false` 已按 Q7 不排队；`changes` 短路路径的 `changes.books` 是否带 `sizeBytes`（01-SPEC 7.1 说 `books(rows)` 读 `media_type`，未明说 size）？若缺，A-6 的排序如何拿？
