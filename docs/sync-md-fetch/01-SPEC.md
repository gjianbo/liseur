# 01-SPEC — sync-md-fetch
状态：FROZEN

## 1. 目标

- **A**：目录刷新时，把服务器上已有、本机没有的 Markdown bundle 自动取回，落成 `md:` 书架行。取回排队复用既有 `MdBundleDownloadWorker`，不新建 worker、不碰 `mdbooks.db`、不改协议。
- **B**：在 App 内补上 Markdown 书的上传入口（当前被 `!book.isMarkdownBook()` 无条件挡掉），且该入口只在"确实接受 bundle 的服务端"出现，避免"点了必然失败"的入口与随之写下的拒收记录。

两项都以"另一台设备 / 另一台手机上看到什么"为验收语言。

## 2. 范围

### 2.1 做

- A 的触发：在 `RemoteCatalogRepository.refreshLocked()` 的两条成功路径上收集 bundle 候选——全量 walk 路径与增量短路路径——**不新增第二次目录遍历**。
- A 的候选取舍：与 `unownedBundles()` 使用**同一份**"本机是否已有"判据（已绑定 `remote_uuid`、已持有该 bundle 的摘要），抽成一处供两处调用。
- A 的排队：过滤后逐本调用 `MdBundleDownloadWorker.enqueue(...)`；默认不传 `batchId`（不发批量进度）。
- A 的开关与上限：新增设置项（默认开）、单轮上限（本数 / 总字节），只在开关打开且本次刷新确有候选时排队。
- B：把"这本 MD 书能不能上传"从一个 **uploader 能力位**上取答案，替换 `BookActionState.canUpload` 里对 `isMarkdownBook()` 的无条件排除；`hasShareableFile`（分享文件）保持不变。
- B：纯函数化的能力判定（server 存在 + 连接持有上传权 + 该 uploader 接受 bundle），供书库页、阅读器、上传提示三处共用同一答案。

### 2.2 不做

- **C（M3 标注/笔记/书签同步）**：不在本任务。
- **D（per-work 顺序卡死风险）**：不在本任务。
- **E（账号级 AI / 书库配置跨设备）**：不在本任务，也不得为它改 `device_settings` 语义。
- **F（MD 位置冲突两处都留）**：不在本任务。
- 不改 `MdBundleDownloadWorker` 的网络约束（仍为 `NetworkType.CONNECTED`）；"仅 Wi-Fi"若要做，只能放在调用处。
- 不为 Markdown 书增加"分享文件 / 另存副本"能力（`hasShareableFile` 仍为 false）。
- 不改 `BrowseCatalogRepository.add()` 的 bundle 分流逻辑。
- 不改 liseur-sync 协议、不新增服务端接口、不改 `mdbooks.db` schema。

## 3. 用户可见行为

- **A-1 服务器多了一本、手机上刷新一下**：在书架下拉刷新，等几秒到几分钟，书架出现这本书（标题、作者与服务器一致），点开进 Markdown 阅读器。整个过程没有任何进度条或弹窗。
- **A-2 已经有的不重复**：本机已有的 MD 书（下载来的或自己传上去的）刷新不会重新出现第二张卡片，也不会被重新下载。
- **A-3 关掉开关**：设置里关掉自动取回后再刷新，书架只多 EPUB，MD 书不再自动出现；"下载全部"仍然会取回它们。
- **A-4 与"下载全部"同时发生**：先刷新再立刻点"下载全部"（或反过来），同一本书只下载一次，不出现两张卡片，批量进度条的总数不出现"永远差一本"的停滞。
- **B-1 手机上传一本本机导入的 MD 书**：书库长按这本书 → 动作面板里有"上传到服务器"；点它，服务器目录里出现一个 `.zip`，其 `media_type` 为 bundle；手机上的这本书随后被绑定到服务器那份（书架上仍是一本，进度不掉）。
- **B-2 重复上传**：同一本再传一次，服务器回 `duplicate`，手机上不会出现第二本。
- **B-3 换了不收 bundle 的服务器**：连 calibre-web 或 Komga 时，MD 书的动作面板里没有"上传到服务器"，也不会出现"这个服务器不收这本书"之类的拒收提示。

## 4. 验收标准（每条都必须能在设备或单测上判定通过/失败）

A（可在 JVM 单测上判定的部分用 fake `CatalogSource` 计数与 fake 队列捕手）：

- [ ] **A-1** 给定一次 `changes` 返回（`full=false`）其中含一条 `media_type` 为 bundle、本机既无 `remote_uuid` 绑定也无摘要记录的条目：`refreshLocked()` 完成后，bundle 排队处被调用 **恰好 1 次**，参数 `bookId` 等于该条 `remoteId`、`sha256` 等于该条 `sha256`。
- [ ] **A-2** 同一刷新内 `CatalogSource.allBooks` 的调用次数：走增量短路分支时为 **0**，走全量分支时为 **1**（断言计数，用 fake client）。
- [ ] **A-3** 两个反例各断言排队次数为 0：①该 bundle 在本机有一条 `remote_uuid` 等于它的书架行；②该 bundle 的 sha256 等于本机某 MD 行已记录的摘要。
- [ ] **A-4** `changes`/walk 中 `isMarkdownBundle=false` 的条目永不进入 bundle 排队（断言排队次数 0，且普通书目仍按原逻辑入库）。
- [ ] **A-5** 判据单来源：同一数据库与同一 catalog 状态下，`unownedBundles()` 返回的 `remoteId` 集合与刷新收集路径产出的候选 `remoteId` 集合 **完全相等**（集合相等断言，不允许只比大小）。
- [ ] **A-6** 上限可判定（3 本 / 200 MB 每轮，按 `sizeBytes` 升序取，超出留到下次刷新）：① 给定 4 本候选（`sizeBytes` 1/2/3/4 MB）→ 单轮排队的 `bookId` 集合恰为最小的 3 本，第 4 本不排队；② 给定 3 本候选（`sizeBytes` 60/60/100 MB）→ 单轮排队恰为 2 本（120 MB），第 3 本不排队；③ 第 4 本在下一次 `refreshLocked()` 仍进入候选并排队。所有断言逐条比对被排队集合与预期集合。
- [ ] **A-7** 与"下载全部"不撞：先由 A 对 `bookId=X` 入了队，再执行 `enqueueAll(bundles=[X])`，则 `md-bundle-X` 唯一工作只有 1 个，且该 batch 的 total 等于带该 batch tag 的工作数（断言 `BulkDownloadStore` 的 total 与 tag 计数一致，不停在"差一本"）。
- [ ] **A-8**（设备，liseur-sync）服务器新增一本 MD 书、本机没有 → 书架下拉刷新 → 5 分钟内书架出现 `md:` 行，标题与服务器一致，点开进 Markdown 阅读器且首章有内容。
- [ ] **A-9**（设备）关掉自动取回开关 → 下拉刷新 → `adb logcat -s MdBundleDownload` 中该 `bookId` 无任何一行请求记录；再打开开关刷新 → 出现。
- [ ] **A-10**（设备）在手机上首次上传一本 MD 书（走 B），上传成功后的自动刷新不得把这本书当"待下载"再取一遍：`logcat -s MdBundleDownload` 无 `md-bundle-<该 bookId>` 行，书架仍是 1 张卡片。
- [ ] **A-11** `walk.complete=false` 的全量 walk：即使本轮已收集到 bundle 候选，`refreshLocked()` 在提前 return 前不调用 bundle 排队（调用次数 **0**）。
- [ ] **A-12** 判据只有两条（无第三条排除）：本机某 MD 行的 `source_url` 或标题与服务器某 bundle 相同、但既无 `remote_uuid` 绑定也无摘要记录 → 该 bundle 仍排队（断言排队 1 次）；`unownedBundles()` 与刷新收集路径的 `remoteId` 集合仍完全相等（A-5）。

B（B 代码已在工作树，待验）：

- [ ] **B-1** 纯函数判定（单测，三例）：①server 为 liseur-sync 且 `canUpload=true`、router 里该 kind 的 uploader 声明接受 bundle → `true`；②server 为 calibre（canUpload=true，其 uploader 不接受 bundle）→ `false`；③router 无该 kind 的 uploader → `false`。
- [ ] **B-2** 单测：对 `url` 以 `md:` 开头的书，`BookActionState.canUpload` 在 B-1 三例的输入下分别为 `true/false/false`；同一本书 `hasShareableFile` 恒为 `false`。
- [ ] **B-3**（设备，liseur-sync）书库长按一本本机 MD 书 → 面板出现"上传到服务器" → 点击后服务器目录出现文件名以 `.zip` 结尾、`media_type=application/vnd.liseur.gitbook+zip` 的条目，且该条目的 `sha256` 与本机导出文件的 sha256 相同；手机上该行 `remote_uuid` 非空、`url` 仍以 `md:` 开头。
- [ ] **B-4**（设备，liseur-sync）对同一本再点一次上传 → 服务器返回 `duplicate=true`，客户端不新增第二张书架卡片、不新增第二条 `md_book` 记录。
- [ ] **B-5**（设备，calibre-web 或 Komga）MD 书的动作面板里没有"上传到服务器"；且对该书 `upload_refusals` 表中不存在本次会话写入的行（`select count(*) from upload_refusals where book_url='md:…'` 为 0）。

## 5. 已裁定（不再开放）

> 2026-12-21 用户逐条裁定，以下为结论，不再开放。Q8 的 git 证据见本条。

1. **Q1 · 单轮上限**：**3 本 / 200 MB 每轮**；按 `sizeBytes` 升序取，超出留到下次刷新。
2. **Q2 · 网络与触发**：**不做 Wi-Fi 限制，不加冷启动触发**；只挂现有刷新路径（下拉刷新、连接账号后的刷新、上传成功后的刷新）。
3. **Q3 · 进度**：**不发进度**；只在设置页一行「上次自动取回 N 本」。
4. **Q4 · B 的入口**：**限定**；门槛在 `BookUploader` 能力位（工作树里已有 `acceptsBundles` / `canUploadBundlesTo`）。
5. **Q5 · 交付批次**：**同批交付**。
6. **Q6 · 增量短路只取一页**：**接受**「多刷一次才取全」。
7. **Q7 · `walk.complete=false`**：**不排队**。
8. **Q8 · 摘要缺失**：**判据维持两条（绑定 `remote_uuid` + 摘要），不加第三条排除**。git 证据：`git blame` 的 101–120 行（`MdBundleDownloadWorker.rememberDigest` 本体）与 `:76` 的调用点都属 commit `6b44067a206992070eef3ef31840ceea1bdf8d02`（2026-12-15 12:31:12 +0800，`feat: A Markdown book's place travels between devices`）；`git show --stat 6b44067a` 显示 `MdBundleDownloadWorker.kt` 208 行全为新增（`git log --follow` 只有这一条，此前没有 bundle 下载实现）。第一次真机 bundle 下载（`liseur-sync/docs/markdown-books-todo.md` 的 2026-12-15 真机联调记录）晚于它 → `rememberDigest` 早于第一次真机 bundle 下载 → 不存在「已下载但没记摘要」的 MD 行。

## 6. 技术约束与不变量

- **provider 差异不出 `data/remote`**：`ServerKind` 判断只允许留在 `data/remote` 内部（仓库里已有先例：`RemoteCatalogRepository` 的 `LISEUR_SYNC` 判断）。UI / ViewModel 里不得为 B 新增 `ServerKind` 分支；B 的门槛放在 `BookUploader` 能力位上，由 router 回答。
- **Markdown 与上游隔离**：不把 `.md` 分支散进 EPUB/Readium 共享逻辑；新增注册点（若有）必须登记 `docs/UPSTREAM_EDITS.md`。
- **Markdown 数据只在 `mdbooks.db`**：A 与 B 都不直接写 `mdbooks.db`；下载导入仍由 `MdImporter` 完成，上传导出仍由 `MdBundleExporter` 完成。
- **一次刷新不得产生第二次全量目录遍历**：候选必须从本轮已有的 walk / changes 结果里收集，`unownedBundles()` 保留不动（"下载全部"仍需要它）。
- **"本机是否已有"只能有一份判据**：`unownedBundles()` 与刷新路径必须算出同一个答案（抽成一处共用）。
- **网络判定只能在调用处**：worker 的约束是 `NetworkType.CONNECTED`，不理解移动数据；任何更严的策略由排队处决定。
- **不动 liseur-sync 协议**：不新增路由、不改 append-only 语义、不引入随机 id。
- **FOSS 兼容**：不新增依赖；用户可见文案要同时进 en / fr / cs / es / ru / it / de / pt-BR / zh-Hans。
- **不变量：本地上传采纳服务器身份但不改写 `books.url`**：B 的上传成功后 `md:` URL 保持不变，位置/阅读状态继续挂在这个 URL 上。

## 7. 事实依据（文件:行 → 结论）

> 行号是本次阅读时的观察值（2026-12-21）。阅读过程中该工作树**被并发修改**（`LibraryViewModel.kt` 2486 → 2541 行，`LibraryScreen.kt` 3424 → 3430 行），因此以"符号名 + 行号"成对定位；符号名是可靠锚点。

### 7.1 逐条验证 proposal-v2 与 review 的断言

| 断言（出处） | 结论 | 证据 |
|---|---|---|
| 增量短路路径会提前 return（review §1.2） | **成立** | `RemoteCatalogRepository.kt:228-246`；条件为 `changes != null && !changes.full && !hasSuspectedCatalogRemovals() && localDigest == server.catalogLocalDigest?.removePrefix("overlap:") && !mightMatch && (!hadOverlap \|\| preservesMatches)`，命中后写库并在 `:245` `return CatalogRefresh(completed = true, …)`，全程不调 `allBooks` |
| 短路路径能拿到 bundle 条目（review §1.2） | **成立** | 短路分支用的是 `changes.books`（`:235`、`:239`）；客户端 `LiseurSyncCatalogClient.changes` 用 `books(rows)` 解析并读 `media_type`（`:75`、`:118-119`、`:237`）→ `isMarkdownBundle` 可用。服务端 `/v1/catalog/changes` 用同一个 `catalogBookJSON`、不按 `media_type` 过滤（`liseur-sync/internal/api/catalog.go:594-632`、`:342`） |
| `unownedBundles()` 自己又走了一遍 `client.allBooks`（review §1） | **成立** | `RemoteCatalogRepository.kt:478-511`，`:486` 调 `client.allBooks`；`refreshLocked` 的全量 walk 在 `:290` |
| proposal 说"在 `:210` 之后调 `unownedBundles()`"（proposal §3） | 位置断言成立，**做法被 review 推翻** | `:210` 是 `client.changes(...)`；紧随其后的是短路分支，所以在 `:210` 后调 `unownedBundles()` 会让短路路径也全量再走一遍 → 与"刷新耗时翻倍"一致 |
| 去重判据现在有几处（review §8.1） | **只有 1 处** | `RemoteCatalogRepository.kt:494-495`（按 `remote_uuid` 排除）+ `:500-503`（按 MD 行摘要排除）+ `:504-509`（过滤）。`BrowseCatalogRepository.kt:769-802` 的浏览添加**没有**任何"本机已有"判定，只靠 worker 的 `ExistingWorkPolicy.KEEP` 挡住重复排队 |
| `MdBundleDownloadWorker` 约束写死 `NetworkType.CONNECTED`（review §2） | **成立** | `MdBundleDownloadWorker.kt:184-188` |
| `batchId` 可选、不传就不打 `batch:` tag（review §2） | **成立** | 参数 `:175`，tag 条件 `:194-198` |
| unique work 策略（proposal/review 引用 `:201-205`） | **成立** | `:201-205`，`WORK_PREFIX + bookId` + `ExistingWorkPolicy.KEEP`，前缀 `"md-bundle-"`（`:161`） |
| review「网络判定沿用现有移动数据设置（与 `BookDownloadWorker` 同一来源）」 | **不成立：不存在这个设置** | 全仓 4 个 worker 全部硬编码 `NetworkType.CONNECTED`（`BookDownloadRepository.kt:515`、`BookUploadRepository.kt:81`、`PositionSyncWorker.kt:89`、`MdBundleDownloadWorker.kt:186`）；`res/values/strings.xml` 无 Wi-Fi / 移动数据文案 → 没有可复用的"是否允许用流量"来源，要做只能新建 |
| 「下载全部」怎么排 bundle，会不会与 A 撞（review §8.2） | **不会重复下载；"进度少算一本"不成立** | 顺序：先普通书（`BookDownloadRepository.kt:356-375`），再 bundle（`:379-388`，同一 `batchId`）。total 先设为 `candidates+bundles`（`:355`），但 `accepted = confirmMembership(batchTag)` 按 tag 计数（`:389`、`:412-413`）后 `setTotal(batchId, accepted)`（`:398`）→ 分母自动对齐，不会停在"差一本"；A 先入队时 KEEP 丢掉带 tag 的那份，真实后果是**该 bundle 不受这批次的取消管辖**，不是计数错 |
| `canUpload` 的确切行与条件（proposal §4、review §6） | **观察时成立，随后被并发改动** | 首次读到时：`LibraryScreen.kt:1746` `canUpload = !book.isMarkdownBook() && book.livesOnlyOnThisDevice() && canUploadToServer && !uploading && !uploadHeld`；随后同一文件变为 `:1750-1752` `canUpload = (if (book.isMarkdownBook()) canUploadBundleToServer else canUploadToServer) && book.livesOnlyOnThisDevice() && !uploading && !uploadHeld`，并新增 `canUploadBundleToServer`（`:1706`、`:1416`） |
| `BookUploadWorker` 的 bundle 分支已可用（proposal §4、review §6） | **成立（代码路径层面）** | `snapshot()` 在 `:319-351`，`:325` 对 `book.isMarkdownBook()` 转 `markdownSnapshot()`（`:362-379`，调 `mdBundleExporter.export`）；上传文件名按 bundle 加 `.zip`（`:87-91`、`:462-473`）。是否真机跑通未验（TODO M2-06 自述） |
| 拒收时写 `UploadRefusal`（review §3 引用 `:108-119`、`:140-204`） | **部分不成立** | 写 `UploadRefusal` 的是 `record()`（`:140-204`，`uploadRefusalDao().upsert` 在 `:192-201`），调用点在 `:65-69`（FILE_UNREADABLE）、`:98-102`（UNLINKED）、`:110-114`（TOO_LARGE）、`:115-119`（SERVER_REFUSED）、`:284-290`（UNLINKED）。`NotAllowed`（`:108-109`）走的是 `refuse()`（`:435-445`），**不写 UploadRefusal，而是把整条连接的 `canUpload` 置 false**——对 calibre/Komga 的后果比 review 描述的更重 |
| `adopt()` 末尾触发刷新（review §3） | **成立** | `BookUploadWorker.kt:292` `container.remoteCatalog.refreshDetached()`；`refreshDetached` 见 `RemoteCatalogRepository.kt:130-149`，与 `refresh()`（`:152-159`）共用 `refreshLocked` |
| 客户端怎么判断服务端是不是 liseur-sync（本任务追加） | **两种既有做法，且都不在 UI 里** | `ServerKind` 取值 `ServerKind.kt:40-101`（BOOKORBIT / LISEUR_SYNC / CALIBRE / KOMGA / WEBDAV / CUSTOM）；连接行里可取 `RemoteServer.kind`；provider 行为走 `RemoteRouter`（`uploaderFor` `RemoteRouter.kt:77`、`catalogFor` `:48`）。`data/remote` 内允许多处 kind 判断（`RemoteCatalogRepository.kt:226`、`:254`、`:479`、`:527`）；`LibraryViewModel` 也有既存 kind 分支（`:1201-1202`、`:1226-1229`），但 B 不应再加一条 |
| 不变量"callers 不 branch on ServerKind"如何影响 B 的落点 | **决定落点：能力位** | AGENTS.md「Provider-specific behavior stays behind the `data/remote/` contracts and `RemoteRouter`; callers do not branch on `ServerKind`」+ `RemoteRouter.kt:6-14` 的类注释。工作树里已出现符合该不变量的形态：`BookUploader.acceptsBundles`（`RemoteSources.kt:502` 默认 false，`LiseurSyncUploadClient.kt:42` 为 true）+ `canUploadBundlesTo(server, router)`（`LibraryViewModel.kt:2362-2368`）→ 这就是 B 应走的路线 |

### 7.2 决定 A 落点的其他事实

| 事实 | 证据 |
|---|---|
| 冷启动不碰服务器，只有下拉刷新/连接后/上传后/系列操作才刷新 | `ui/library/LibraryRefresh.kt:19-24`、`:45-58`（`scanQuietly` 只扫文件夹）、`:60-121`（`all()` / `allWhenFree()`）；刷新入口 `LibraryViewModel.kt:919`（`refreshCatalog = { catalog.refresh() }`）、`RemoteCatalogRepository.kt:130`（`refreshDetached`）、`BookUploadWorker.kt:292`、`ServerAccountViewModel.kt:863` |
| `store()` 有意跳过 bundle，不建目录行 | `RemoteCatalogRepository.kt:616-622`（`if (remote.isMarkdownBundle) return@forEach`） |
| bundle 的"已在服务器"身份 = `media_type` 常量，不在客户端复制字符串 | `RemoteBook.kt:96-103`（`isMarkdownBundle` = `mediaType == MdBundle.MEDIA_TYPE`） |
| MD 书架行的身份与状态：`md:` 前缀、`download_state=DOWNLOADED` | `MdShelfBridge.kt:23-28`、`:50`、`:90`（`Book.isMarkdownBook()`）；因此 `livesOnlyOnThisDevice()`（`LibraryViewModel.kt` `Book.livesOnlyOnThisDevice`，`remoteUuid == null && !ServerKind.isRemoteUrl(url)`）对未绑定的 MD 行为 true |
| "已持有"的两条排除在数据库层面成立 | `Book.kt:1385-1386`（`byRemoteUuids` 按 `remote_uuid` 查，不含 `browse_server_id` 行）、`Book.kt:666-667`（`booksForSource`）；摘要来源 `MdBundleDownloadWorker.kt:101-120`（`rememberDigest` 写 `bookUrl = md:<id>` 的指纹行） |
| 摘要丢失即视为"没有"：没有第三条排除 | `RemoteCatalogRepository.kt:494-509` 只查这两条 |
| 单本 bundle 的下载上限是 512 MiB（服务端默认上传上限 200 MiB） | `MdBundleFetcher.kt:81-90` |
| 短路用的 changes 一页 64 条 | `liseur-sync/internal/api/catalog.go:609`（`CatalogChanges(..., 64)`） |
| 服务端 bundle 上传语义：bundle 由字节摘要识别，重复上传回 `duplicate` | `liseur-sync/internal/api/upload.go:59-101`（`duplicate` true/false）、客户端映射 `LiseurSyncUploadClient.kt:131-146`（`Uploaded(alreadyThere = duplicate)`） |
| "下载全部"的入口与 bundle 价格合计 | `ServerAccountViewModel.kt:1031`（`bulkEstimate`）、`:1047-1063`（`enqueueAll(accountKey, only, bundleOnly)`）；价格里 bundle 大小在 `BookDownloadRepository.kt:285-303` |

### 7.3 本任务之外但已核对的相邻事实（记录用，不实现）

- 浏览页新增 bundle 不过"本机已有"判定，重复添加一本已下载的 bundle 只有 worker 的 KEEP 挡排队（`BrowseCatalogRepository.kt:769-802`）——**不属 A/B，未纳入验收**，但它是"判据只能有一份"这一条唯一可能被破坏的地方。
- `hasShareableFile = !book.isMarkdownBook()`（`LibraryScreen.kt:1747`）保持不变：MD 行没有可分享的 EPUB 文件。
