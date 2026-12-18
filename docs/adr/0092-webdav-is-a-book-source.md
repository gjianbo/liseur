# 92. WebDAV 是一类书源：一个协议，一条逐层浏览的路

Status: accepted

## 背景

国内读者的书大多不在 Gutenberg，也不在 OPDS 上，而在自己的 NAS 里：群晖、威联通、绿联、
TrueNAS、Nextcloud、坚果云，以及最常见的 **OpenList/alist**——它把阿里云盘、百度网盘、115、
夸克统一挂在一个路径下，默认就开一个 `/dav` 的 WebDAV 口。

所以接一个 WebDAV，等于一次接住一堆网盘和 NAS。这是所有候选里通用性最高的一条。

## 决定

### `ServerKind.WEBDAV`，一个 kind，不是一堆

```kotlin
WEBDAV("webdav")
```

- `signsWithStoredPassword = true`：WebDAV 没有会话可以换取，每个 `PROPFIND` 和每次下载都
  要重新签名，所以密码必须留着（与 calibre-web、Custom 同类）。
- `syncAbility = NONE`、`hostsKosyncPeer = true`：文件系统没有阅读位置，配对 KOReader 同步
  的路子与 Custom 一致。
- `linksAreAbsolute = false`：`href` 里常写反代后面的内部地址，一律重挂到「应答的那个地址」。

### 逐层浏览，不摊平整棵树

一次请求一个目录：里面的子文件夹变成可点的分组，里面的 `.epub` 变成可选的书。点进去再取
下一层，面包屑与返回栈复用 `BrowseLibrariesViewModel.path` 已有的机制。

摊平（一次 BFS 走完整个共享）被否掉，理由是三条都真实：

1. 共享根目录常同时放着书、电影、照片和备份，摊平会把与书无关的几万条也走一遍；
2. 摊平之后「空文件夹」不出现，读者看不到书以后会放在哪；
3. 首屏时间取决于整个磁盘，而不是取决于一个目录。

**只列 `.epub`，其他格式一律不管**（`.pdf`、`.azw3`、`.txt`、`.md` 都不列）。这条路径只通向
Readium 的 EPUB 阅读器——工程里没有任何 Readium PDF 依赖——列一个打不开的文件等于给读者一个
假按钮。这是一条决定，不是遗漏：一个真实的 OpenList 书库里 PDF 和 azw3 常常占多数，把它们列
出来只会让每一次点击都以失望结束。

顺带一条同类规则：名字以 `.` 开头的条目整段跳过。OpenList 把 `复制`/`备份` 的产物放在
`.openlist-copy-…`、`.openlist-backup-…` 里，就在书旁边。

### 起始目录，是连接的一部分

读者可以只填一个 `电子书`（或 `/电子书/`），那个文件夹就是书库根；不填就是地址本身。

- 存储：`ServerCapabilities.catalogUrl` = 起始目录的绝对地址，`baseUrl` 仍是共享根。
  因此**换起始目录不算换账号**——`accountKey` 用 `baseUrl`，已下载的书、已读的位置都还在。
- 探测：`PROPFIND` 打在起始目录上，不是打在共享根上。目录写错时给
  `SetupFailure.FolderMissing`（「该共享目录下没有这个文件夹」），不是「这不是 WebDAV」。
- 契约：新增 `StartDirectory` 接口（`connectAt(rawUrl, startPath, …)`），只有 WebDAV 实现。
  没有改 `ServerSetup.connect` 的签名，其他四种 kind 一行没动。
- 编辑既有连接时，起始目录从 `catalogUrl - baseUrl` 反推回输入框（`startPathOf`），改地址不会
  静默把书库挪回根目录。

### 起始目录是「选」的，不是「填」的

手填一个目录名，要读者复现服务器自己的拼法——大小写、标点、简体还是繁体。差一个字服务器
回「目录不存在」，而读者只会怀疑自己的密码。所以起始目录字段右侧给一个目录图标（
`WebdavFolderPickerDialog`），点开就是这一层的子文件夹列表：

- 一次一层，`PROPFIND` 打在当前这一层上：共享里有几万个文件也只花一步一个请求；不预先
  遍历，不缓存（服务器上的目录随时会变）。
- 「用这个目录」返回的是相对共享根的路径（`电子书/人民文学出版社`），与手填的写法完全一致；
  根目录本身也是一个合法答案，此时路径为空。
- 读的是**表单里刚填的地址与账号密码**，不是已保存账号的：连接还没保存，能读到就说明这组
  凭据是通的。`..` 由 `startFolderUrl` 拒掉，服务端说什么就只信什么。
- 契约：`FolderPicker` 接口（`folders(address, path, credentials, allowHttp)`），只有 WebDAV
  实现，`BrowseCatalogRepository` 从 `setups` 里按 kind 找它，不额外维护一张表。
- 两处表单都能选：书源表单（`BrowseLibrariesScreen`）与设置页的「主账户」WebDAV 表单
  （`ServerAccountScreen`）共用同一个 `WebdavFolderPickerDialog` 与同一条
  `FolderPicker` 契约，只是凭据来源不同——书源读已登录成功的那份，主账户读表单里刚填的。

### 加一个书源是两步：先登录，再命名

表单不是一次填完的：

1. **第一步**只有地址、账号、密码和一个「登录」。`BrowseCatalogRepository.probe()` 只问服务器
   答不答，不写任何一行。
2. **第二步**（服务器答了才出现）：已登录摘要 + 「更换」、书库名称（**必填**）、起始目录。
   `save()` 再按选中的目录探一次——目录在登录后被挪走就拒绝保存，而不是存出一个指向空气的书库。

理由是「名字和目录都是关于一台已经应答的服务器的说法」：登录不成功时，名字没有意义，保存更没
有意义，而先存后验会让每个错误密码都留下一行。`signedIn` 存在 ViewModel 里而不是 Compose 状态
里，旋转后第二步还在；密码只存在 `remember` 里，旋转后会丢，所以选择目录读的是 `signedIn`
而不是输入框。

保存进行中不允许关闭表单：请求已经发出去了，取消只会让读者既看不到结果又不知道答案。

### 免费书目不占第二张卡

点「浏览免费图书」第一次会落一行匿名 `CUSTOM`（书要有归属、重开不该再探一次），但那一行就
是「浏览免费图书」这张快捷卡本身：列表把它过滤掉（`FreeCatalog.of(server) != null`），点快捷
卡直接进已保存的那条。两份入口读起来像两份书目，而这个列表的职责就是把它们分开。

名字不写进库（`display_name` 留空），因为那会把一个语言的字符串焊进数据库，换系统语言后不跟
着变；品牌名由界面按 `FreeCatalog` 解析。

### 书源有名字，而且不按地址做主键

一个 NAS 上常常不止一个书库（`/dav/电子书A`、`/dav/电子书B`），一个共享也可能有两个登录名，
看到的东西不一样。地址既不是名字，也不是身份：

- **名字**：`remote_server.display_name`（新列，可空）。为空时列表照旧显示地址的短写；
  有名字就显示名字。列表卡的 ⋮ 菜单里有「重命名」，连接表单里也能直接填（`Study share A`）。
  名字只是标签——不参与 `accountKey`、不参与封面指纹、不上报。
- **身份**：`accountKey = "webdav|$baseUrl|$username"`，地址只是其中一段。加上「每次保存都是
  新的一行（`nextBrowseId()`），从不按地址去重」，同一个地址的两个登录名就是两个书源、两套
  已下载的书、两个目录位置，互不覆盖。这条在 `BrowseLibrariesViewModelTest` 里有测试钉住。

### 进远程书库先看书库列表，添加在右上角

远程书库是**一个源列表**，不是一次性的引导页：

- 进入就是列表（标题「远程书库」），空的时候也是列表，只有一句说明；
- 右上角一个 `+`，点了先选**类型**（`ServerKindSheet`，WebDAV 在其中），再填地址；
- **添加完回到列表**，不直接钻进目录：加一个源和从它里面挑书是两个决定，第二个决定读者
  得看着整张列表来做；
- 点列表里的一张卡才进目录，逐层挑书；「浏览免费图书」是同一张列表里的一行，不是另一个入口。

这条推翻了先前"空书架第一个按钮是连接 WebDAV"的写法：三个大按钮互相竞争，还把"添加源"
这一件事拆到两个地方。添加入口只有一个，就在列表右上角。

### 书架模型就是文件树

一本书 = 一个文件；标题 = 文件名去扩展名；系列 = 它所在的那一层文件夹（只要最近的一层，
`人民文学出版社/人民文学出版社001` 里的书系列是 `人民文学出版社001`）。不猜作者、不猜封面：
从文件名猜出来的作者和真作者无法区分，比空着更糟；为找封面去下载整本 EPUB 是读者没要求的
下载。

### 解析与限界的细节

- 按 local name 匹配，不按前缀：`D:`、`d:`、`dav:`、默认命名空间都要能吃下。
- 只用 `resourcetype` / `getcontentlength` / `getlastmodified` / `getcontenttype`；`status`
  不是 200 的 `propstat` 整段跳过；`DOCTYPE` 直接拒绝（XXE）；响应体 16 MB 上限。
- 递归遍历（用于「搜索」和以后的分组下载）限深 6 / 400 文件夹 / 5000 本，超限标
  `complete = false`，目录不会因为「没看见」而删书。
- 搜索没有服务端支持：`DAV:search` 是私有扩展，实际部署的服务器不实现，所以在遍历结果里匹配
  标题。

### 不做什么

**不做内置内容目录。** 一度设计过「GitHub 中文技术书源清单」和「ctext 古籍 provider」，两个都
撤了，理由是同一条：内容是运营，不是代码。清单里每一行都是半年后可能 404 的地址（实测
`progit2-zh`、`Python-100-Days`、`the-way-to-go_ZH_CN` 的默认分支是 `master`，`es6tutorial`
已经没了），ctext 的目录要随包维护、HTML 抓取会随改版失效、繁简与注疏的取舍要一直调。没有
人接手，它们就从功能变成负债。

所以书籍来源只有三类：读者自己的 WebDAV、读者自己的文件、读者自己粘的链接。开源书站（GitHub
上的 GitBook 仓库等）由读者用现成的「从链接导入 ZIP」手工导——那条路已经是零维护的。

## 后果

- 新增 `data/webdav/`（client、catalog、file、setup、start path）+ 一个 `ServerKind` 值。
  起始目录复用 `catalog_url`（换目录不算换账号）；`kind` 存 name，所以一开始没有 schema
  变更。后来书源要名字，才加了 `remote_server.display_name`（可空）+ `AutoMigration(91, 92)`
  ——一个宿主字段，不是本 fork 的附属表，所以进主库而不是另开一张表。
- 一个 kind 出现，编译器的 22 处 `when` 全部报错，逐个补分支。这是这套设计的价值，也是它的
  代价：加 kind 不是加文件，是承认它在每个界面上的样子。
- 不做：写操作（上传/删除/重命名）、封面、非 EPUB 收录、Digest 认证（只做 Basic）。国内 NAS
  默认关闭 Digest；真遇到再补，单独一个 ADR。

## 验证

1. `./gradlew :app:testPlayDebugUnitTest --tests "*WebdavClientTest*"`：文件夹与文件分得开、
   percent-encoded 中文名还原、RFC 1123 日期不变时区、HTML 与 `DOCTYPE` 都不被当成目录、
   越界路径不算本书、一层列表把子文件夹当分组、空文件夹是空列表而不是失败、起始目录的四种
   拼法归一、`..` 被拒、存下的起始目录能反推回输入框。
2. 真实服务器（一个 OpenList 的 `/dav`，2026-12-18）：depth 0 与 depth 1 都是 `207`，前缀是
   大写 `D:`，目录的长度属性在一个 404 的 propstat 里且为空，`href` 是百分号编码的绝对路径，
   带与不带尾斜杠都直接 207，`Range` 下载回 `206` + `application/epub+zip` + `PK\x03\x04`。
   用 App 自己的 `WebdavClient.parse` / `browse` / `startFolder` 喂这些响应：起始目录拼对，
   `电子书` 一层 11 个文件夹、0 本书，再下一层一个目录里解析出 153 本 EPUB，`.azw3`/`.pdf`
   与 `.openlist-*` 都被排除。
3. 模拟器 + 真机：连 `http://192.168.x.x:5005/dav/`（Basic），起始目录填 `电子书` → 首屏是
   书库根 → 点进子文件夹 → 选一本 EPUB → 下载 → 打开、翻页、选中、翻译。再连一个 OpenList
   的 `/dav`，重复一遍。
4. 起始目录写错：给「该共享目录下没有这个文件夹」；地址指向普通网站：给「该地址没有以
   WebDAV 应答」；密码写错：给凭据类提示。
