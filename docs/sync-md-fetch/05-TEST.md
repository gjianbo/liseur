# 05-TEST — sync-md-fetch

## 1. 环境

- 仓库：`/Users/jianboguo/Work/ai_prodjct/liseur`，main @ `242f8f2` + 03-DEV 的未提交工作树；JDK 17（17.0.17），`./gradlew`。
- 单测复跑：`./gradlew :app:testFossDebugUnitTest --offline` → BUILD SUCCESSFUL；537 classes / 6432 tests / 0 skipped / 0 failures / 0 errors。定向复跑 `--tests …RemoteBundleAutoFetchTest --tests …MarkdownUploadEntryTest --tests …RemoteCatalogRepositoryTest` → BUILD SUCCESSFUL，13 / 10 / 79 全过（2026-12-21 21:59）。
- 环境：AVD `phone`（sdk_gphone16k_arm64，Android 17 / API 37），serial `emulator-5554`，1080×2400 @420dpi，`emulator @phone -no-window`，sys.boot_completed=1。注：`emulator -list-avds` 只有 phone / tablet，Makefile 默认的 `liseur_phone_api36` 不存在（`make emulator` 报 AVD not found），改用 `AVD=phone` 启动成功。
- APK：`app/build/outputs/apk/foss/debug/app-foss-debug.apk`（55,994,693 B，2026-12-21 21:47），versionName 0.39.1 / versionCode 129。模拟器原装 com.hnwd.liseur 签名不同，先 uninstall 再 install（模拟器可弃置）。
- liseur-sync：`liseur-sync/tmp/lsrv` + dev 库的 /tmp 副本，127.0.0.1:8586（模拟器经 http://10.0.2.2:8586 访问）；用户 mdt，admin mint-token（scopes sync,library-read,library-upload）；目录「MD箱」accepts_uploads=1。临时文件 `/tmp/sync-md-fetch-lsrv`，界面 dump / 截图 `/tmp/sync-md-fetch-ui`。
- 真机 `20250527154036`（T700）：首轮只做过只读的 `adb devices -l`；TG 授权后的真机复核见 §4（装独立 dev 包 `com.hnwd.liseur.dev`，未动正式包 `com.hnwd.liseur`）。

## 2. 逐条结果

| 验收 | 结果（通过/不通过/豁免） | 证据 |
|---|---|---|
| A-1 | 通过 | 单测 `RemoteBundleAutoFetchTest` · `a bundle in an incremental changes page is queued once with its id and digest`：queued=1，bookId==remoteId，sha256 相等，allBooksCalls=0（`app/build/test-results/testFossDebugUnitTest/TEST-com.chmouel.liseur.data.remote.RemoteBundleAutoFetchTest.xml`，13 tests / 0 failures） |
| A-2 | 通过 | 单测同上：该用例 allBooksCalls=0；`a full walk reads the catalog once and queues the bundle it saw` allBooksCalls=1 |
| A-3 | 通过 | 单测同上：`a bundle a shelf row is linked to is not queued again`、`a bundle whose digest a Markdown row already records is not queued again`（各 queued=0） |
| A-4 | 通过 | 单测同上：`an entry that is not a Markdown bundle never enters the bundle queue`（queued=0，普通书目仍按原逻辑入库） |
| A-5 | 通过 | 单测同上：`unownedBundles and the refresh collect exactly the same remote ids`（Set 对 Set 相等断言） |
| A-6 | 通过 | 单测同上：`a round takes the three smallest and the fourth waits for the next refresh`、`a round stops at 200 MB even when the book count allows more` |
| A-7 | 通过 | 单测同上：`a bundle the refresh queued is still one unique work when download all queues it too`、`download all first leaves one unique work and a total equal to its tagged count` |
| A-8 | 通过 | 模拟器（liseur-sync）：全新安装后连 http://10.0.2.2:8586，books 表 4 条 = 1 EPUB + 3 条 md:（md:633633d4411f48e8 第一章 长文；md:9f9f5111f7b27a78 Harness Engineering；md:a9d7ec1bd0a10416 零基础学 AI），标题与服务器目录一致（a88b… / 91d67… / d629…）；点开 第一章 长文 → topResumedActivity=com.hnwd.liseur/com.chmouel.liseur.ui.markdown.MdReaderActivity，页面显示章节标题与「这是第1段…」正文（段落 1–25） |
| A-9 | 通过 | 模拟器（liseur-sync）：Settings 的「Fetch Markdown books automatically」置 off（switch_state=off）→ 服务端新增 bundle A9 新书（41af94c119aa9bd04db14ffc41a0b791，scan added=1）→ 下拉刷新（catalog_synced_at 1797862539126）→ md: 书仍 3 条，WorkName 无 md-bundle-41af94c1…，`adb logcat -d -s MdBundleDownload` 无行。开关 on → 新增 A9 新书2（9d7edad48e40ace64b01c385f6b6c7f9）→ 下拉刷新 → md 3→4（md:797730f2e9d84710 A9 新书2），WorkName 出现 md-bundle-9d7edad4…。注（dev-2 前）：off 那次刷新已把 A9 新书 的 changes 游标吃掉，重开后同条不重来（该本后在 post-upload 的 refreshDetached 里补到 md:a6eabb02c6014e80），「重开→出现」用新 change 的 A9 新书2 验 |
| A-10 | 通过 | 模拟器（liseur-sync）：经 B-3 首次上传 第一章 引言（md:3c78a38ed674e174 → remote_uuid 81d48252afbb409bb105ccdac8f11c0d）后，WorkName 无 md-bundle-81d48252…；`adb logcat -d -s MdBundleDownload` 无行（grep 81d48252 计 0）；books 7 条中 第一章 引言 只 1 条（md:3c78a38ed674e174），md_book 6 条无重复。上传后的 refreshDetached 另补到遗留的 A9 新书（md:a6eabb02c6014e80），不是被上传的那本 |
| A-11 | 通过 | 单测同上：`an incomplete walk does not queue the bundles it did see`（queued=0，CatalogRefresh.None） |
| A-12 | 通过 | 单测同上：`a Markdown row with the same title does not stop the bundle being queued`（queued=1，且与 unownedBundles 的 remoteId 集相等） |
| B-1 | 通过 | 单测 `MarkdownUploadEntryTest` · `canUploadBundlesTo answers from the uploader capability, not the kind`（true/false/false）· `acceptsBundles is false by default and liseur-sync sets it true`（`app/build/test-results/testFossDebugUnitTest/TEST-com.chmouel.liseur.ui.library.MarkdownUploadEntryTest.xml`，10 tests / 0 failures） |
| B-2 | 通过 | 单测同上 · `a Markdown book's action state follows the three bundle answers and never shares a file`（canUpload=true/false/false，hasShareableFile 恒 false） |
| B-3 | 通过 | 模拟器（liseur-sync）：Add books → Add a book → 文件选择器选 mdanchor.zip → toast「Imported chapters: 2」→ 新行 md:3c78a38ed674e174「第一章 引言」（books 6）；长按该书 → 动作面板有「Upload to server」；点击后服务器 MD箱 出现 第一章 引言.zip（2604 B），catalog 行 id 81d48252afbb409bb105ccdac8f11c0d、media_type=application/vnd.liseur.gitbook+zip、original_filename=第一章 引言.zip、content_sha256=c3f2c42d744f1e25f888215122438a0689566394f6cad2ad0d36a1353205bee9；本机导出 files/md/bundles/3c78a38ed674e174.zip 的 sha256 同值；books 行 id 6：url=md:3c78a38ed674e174（仍 md: 开头）、remote_uuid=81d48252afbb409bb105ccdac8f11c0d 非空 |
| B-4 | 通过 | 模拟器：上传后 remote_uuid 非空使「Upload to server」消失（livesOnlyOnThisDevice=false）。复现「再点一次上传」：把 books id=6 的 remote_uuid 清回 NULL → 长按又见 Upload to server → 点它 → 完成后 remote_uuid 仍 81d48252…；服务端 books 总数 9 未增、第一章 引言 仍 1 条、md_book 6 条未增、books 7 条未增；同字节再 POST 响应 200 {"book_id":"81d48252…","duplicate":true,"content_sha256":"c3f2…"}（curl 同端点同文件复验） |
| B-5 | 通过 | 模拟器（无真实 calibre-web/Komga 服务端：把已连接 remote_server.kind 改 CALIBRE、can_upload=1 模拟 calibre-web 连接）：长按 MD 书 A9 新书2 的动作面板 = Book details / Edit details / Reading / Mark as read / Reading stats / Manage book，无「Upload to server」（liseur-sync 下同位置有）；`select count(*) from upload_refusal`（表名 upload_refusal）= 0；截图 /tmp/sync-md-fetch-ui/shot-b5-calibre-action-sheet.png |

## 3. 未通过项与豁免

无未通过项。无豁免项：A-8、A-9、A-10、B-3、B-4、B-5 均在模拟器 AVD phone（API 37）上实测；其中 B-5 的 calibre-web 连接由 `remote_server.kind=CALIBRE` 模拟（无真实 calibre-web/Komga 服务端，非真实握手），其余用本机 liseur-sync 真实 HTTP 服务端。

## 4. 真机复核（2026-12-21，TG 授权后）

- 真机 20250527154036 / T700，Android 14（API 34），1200×2000 @213dpi，横屏（rotation 3，界面坐标 2000×1200）。
- 授权后装 dev 包：`./gradlew :app:assembleFossDev --offline` → BUILD SUCCESSFUL；`app/build/outputs/apk/foss/dev/app-foss-dev.apk`（55,155,063 B，22:34）→ `adb -s 20250527154036 install -r` → `com.hnwd.liseur.dev`，versionName 0.39.1-dev / versionCode 129（firstInstallTime 22:35:07）。正式包 `com.hnwd.liseur` 未 uninstall、未清数据、未改库；dev 包保留。
- liseur-sync 副本重启：`/tmp/sync-md-fetch-lsrv`（127.0.0.1:8586，基线 3 条 bundle）＋ `adb reverse tcp:8586 tcp:8586` → 真机连 http://127.0.0.1:8586；admin mint-token（sync,library-read,library-upload）。
- 为输入地址临时切过 LatinIME，已切回原输入法；dev 包 app locale 设为 en。

| 验收 | 结果 | 证据 |
|---|---|---|
| A-8 | 通过 | 真机连 127.0.0.1:8586 后 books 4 条 = 1 EPUB + 3 md:（md:9f9f5111f7b27a78 Harness Engineering；md:633633d4411f48e8 第一章 长文；md:a9d7ec1bd0a10416 零基础学 AI），标题与服务器目录一致；点开 第一章 长文 → mCurrentFocus=com.hnwd.liseur.dev/com.chmouel.liseur.ui.markdown.MdReaderActivity，页面显示「第一章 长文」与「这是第1段…」正文（段落 1–25） |
| A-9 | 通过 | 开关 off（switch_state=off）→ 新增 A9 新书（e7e93177eba2993d3ba5a5ec6eb6355d，scan added=1）→ 下拉刷新（catalog_synced_at 1797864024460→1797864191663，cursor …-4:8→…-4:15）→ md 仍 3 条，WorkName 无 md-bundle-e7e93177…，`adb logcat -d -s MdBundleDownload` 无行。开关 on → 新增 A9 新书2（021b34957c50fb4ccbaa9c0ca4a1a407）→ 下拉刷新 → md 3→4（md:797730f2e9d84710 A9 新书2），WorkName 出现 md-bundle-021b34957c50fb4ccbaa9c0ca4a1a407 |
| A-10 | 通过 | 经 B-3 上传 第一章 引言（md:3c78a38ed674e174 → remote_uuid 0cd550ea6786bb1a3443bc0b84576a23）后：WorkName 无 md-bundle-0cd550ea…；`adb logcat -d -s MdBundleDownload` 无行（grep 0cd550ea 计 0）；books 7 条里 第一章 引言 只 1 条（id 6），md_book 6 条无重复。上传后 refreshDetached 另补到遗留 A9 新书（md:a6eabb02c6014e80，id 7），不是被上传的那本 |
| B-3 | 通过 | Add books → Add a book → 文件选择器选 /sdcard/Download/mdanchor.zip → 新行 md:3c78a38ed674e174「第一章 引言」（books 6）；长按 → 动作面板有「Upload to server」；点击后服务器出现 第一章 引言.zip（2604 B），id 0cd550ea6786bb1a3443bc0b84576a23、media_type=application/vnd.liseur.gitbook+zip、original_filename=第一章 引言.zip、content_sha256=c3f2c42d744f1e25f888215122438a0689566394f6cad2ad0d36a1353205bee9；本机 files/md/bundles/3c78a38ed674e174.zip 的 sha256 同值；books id 6：url=md:3c78a38ed674e174、remote_uuid=0cd550ea… 非空 |
| B-4 | 通过 | 上传后 remote_uuid 非空 → 「Upload to server」消失；把 books id=6 的 remote_uuid 清回 NULL → 重开（弹「Send to the server?」→ Not now）→ 长按又见 Upload to server → 点它 → remote_uuid 回 0cd550ea…；服务器 books 9 未增、第一章 引言 1 条、md_book 6 未增、books 7 未增；同字节再 POST 200 {"book_id":"0cd550ea…","duplicate":true,"content_sha256":"c3f2…"} |
| B-5 | 通过 | 无真实 calibre-web/Komga：把已连接 remote_server.kind 改 CALIBRE（can_upload=1）→ 长按 A9 新书2 的动作面板：Book details / Edit details / Reading / Mark as read / Reading stats / Manage book，无「Upload to server」；`select count(*) from upload_refusal` = 0；截图 /tmp/sync-md-fetch-phone/shot-phone-b5-calibre-action-sheet.png |

真机复核六条全部通过，与 §2 的模拟器结果一致。遗留：`com.hnwd.liseur.dev` 保留在真机（独立包，未动正式包 `com.hnwd.liseur` 的数据）；`adb reverse tcp:8586 tcp:8586` 为临时转发。

## 5. dev-2 后复测（2026-12-21）

- 依据：04-REVIEW-2 的 B1/B2 已修（carry `carriedBundleCandidates`），04-REVIEW-3 PASS。dev-2 复跑 `./gradlew :app:testFossDebugUnitTest --offline --rerun-tasks` → BUILD SUCCESSFUL（3m17s），**537 classes / 6439 tests / 0 skipped / 0 failures / 0 errors**；`RemoteBundleAutoFetchTest` 20 tests（新增 `a bundle skipped while the switch is off is queued after the switch is turned back on`、`a cap-overflow bundle on the short-circuit path is queued on the next refresh` 等），`MarkdownUploadEntryTest` 10、`RemoteCatalogRepositoryTest` 79。lint `lintFossDebug` 0 errors / 802 warnings / 6 hints、`assembleFossDebug` BUILD SUCCESSFUL（照 03-DEV / logs，app-foss-debug.apk 58,581,731 B，23:15）。
- 设备复测：AVD `phone`（sdk_gphone16k_arm64，Android 17 / API 37），emulator-5554；装 dev-2 的 `app-foss-debug.apk`（23:15，versionCode 129），`pm clear com.hnwd.liseur` 后全新状态；liseur-sync 副本重置回基线 3 条 bundle，http://10.0.2.2:8586，新 mint token。**未动真机**。

| 验收 | 结果 | 证据 |
|---|---|---|
| A-8 | 通过 | 连 10.0.2.2:8586 后 books 4 条 = 1 EPUB + 3 md:（md:9f9f5111f7b27a78 Harness Engineering；md:633633d4411f48e8 第一章 长文；md:a9d7ec1bd0a10416 零基础学 AI），标题与服务器一致；点开 第一章 长文 → topResumedActivity=com.hnwd.liseur/com.chmouel.liseur.ui.markdown.MdReaderActivity，显示「第一章 长文」与「这是第1段…」正文 |
| A-9 | 通过 | dev-2 关键复验。开关 off（switch_state=off）→ 新增 A9 新书（remoteId eeddfacfd0a0e97500fcc1c3e43e785c，scan added=1）→ 下拉刷新：md 仍 3 条、cursor 5D7E…-4:14→-4:15、WorkName 无 md-bundle-eeddfacf…、logcat 无行（候选进 carry）。**同一进程**开关 on → 下拉刷新（changes 已空、cursor 仍 -4:15）→ md 3→4：md:a6eabb02c6014e80「A9 新书」，WorkName 出现 md-bundle-eeddfacfd0a0e97500fcc1c3e43e785c（同一条 remoteId） |
| A-10 | 通过 | 经 B-3 上传 第一章 引言（md:3c78a38ed674e174 → remote_uuid cf51d1d74a006ac9f71225fed84387c5）后：WorkName 无 md-bundle-cf51d1d7…；`adb logcat -d -s MdBundleDownload` 无行（grep cf51d1d7 计 0）；books 6 条里 第一章 引言 只 1 条（id 6），md_book 5 条无重复 |
| B-3 | 通过 | Add books → Add a book → 文件选择器搜 mdanchor.zip → 新行 md:3c78a38ed674e174「第一章 引言」（books 6）；长按 → 动作面板有「Upload to server」；点击后服务器出现 第一章 引言.zip（2604 B），id cf51d1d74a006ac9f71225fed84387c5、media_type=application/vnd.liseur.gitbook+zip、original_filename=第一章 引言.zip、content_sha256=c3f2c42d744f1e25f888215122438a0689566394f6cad2ad0d36a1353205bee9；本机 files/md/bundles/3c78a38ed674e174.zip 的 sha256 同值；books id 6：url=md:3c78a38ed674e174、remote_uuid=cf51d1d7… 非空 |
| B-4 | 通过 | 上传后 remote_uuid 非空 → 「Upload to server」消失；把 books id=6 的 remote_uuid 清回 NULL → 重开（「Send to the server?」→ Not now）→ 长按又见 Upload to server → 点它 → remote_uuid 回 cf51d1d7…；服务器 books 8 未增、第一章 引言 1 条、md_book 5 未增、books 6 未增；同字节再 POST 200 {"book_id":"cf51d1d7…","duplicate":true,"content_sha256":"c3f2…"} |
| B-5 | 通过 | 把已连接 remote_server.kind 改 CALIBRE（can_upload=1）→ 长按 A9 新书 的动作面板：Book details / Edit details / Reading / Mark as read / Reading stats / Manage book，无「Upload to server」；`select count(*) from upload_refusal` = 0 |

dev-2 后复测：六条设备项全部通过（A-9 的同 remoteId 复开已由本轮模拟器实测证明，取代 §2 的 dev-2 前记录）；单测 6439 / 0 failures。

失败项：0
