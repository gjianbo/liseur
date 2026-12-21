# sync-md-fetch — dev 检查记录

日期：2026-12-21。工作树：`/Users/jianboguo/Work/ai_prodjct/liseur`（main，未提交，保留 B 的改动）。
dev-2 修复后（04-REVIEW-2）的复跑结果见下。

## 1. `./gradlew :app:testFossDebugUnitTest --offline`

- dev-2 复跑：BUILD SUCCESSFUL in 1m 13s
- 聚合（`app/build/test-results/testFossDebugUnitTest/TEST-*.xml`）：537 个测试类，**6439 tests，0 skipped，0 failures，0 errors**
- 新增/相关：
  - `RemoteBundleAutoFetchTest`：**20 tests**，0 failures（`app/build/test-results/testFossDebugUnitTest/TEST-com.chmouel.liseur.data.remote.RemoteBundleAutoFetchTest.xml`）
  - `MarkdownUploadEntryTest`：10 tests，0 failures
  - `RemoteCatalogRepositoryTest`：79 tests，0 failures
  - 相关 settings/library 套件全过：`AppSettingsRepositoryTest` 33、`BackupPreferencesTest` 2、`SettingsSearchTest` 10、`UploadDestinationTest` 11、`UploadOnOpenTest` 10、`BooksToSendUpTest` 5、`AwaitingUploadTest` 14、`BookActionLayoutTest` 16、`LibraryViewModelTest` 10、`LibraryRefreshTest` 11
- 日志：`docs/sync-md-fetch/logs/testFossDebugUnitTest.log`
- 结果目录：`app/build/test-results/testFossDebugUnitTest/`

## 2. `./gradlew :app:lintFossDebug --offline`

- dev-2 复跑：BUILD SUCCESSFUL in 2m 51s（最后复跑）/ up-to-date
- `app/build/reports/lint-results-fossDebug.txt`：**0 errors**，802 warnings，6 hints
- 报告：`app/build/reports/lint-results-fossDebug.html` / `.txt` / `.xml` / `.sarif`
- 日志：`docs/sync-md-fetch/logs/lintFossDebug.log`

## 3. `./gradlew :app:assembleFossDebug --offline`

- dev-2 复跑：BUILD SUCCESSFUL in 7s（最后复跑）/ up-to-date
- 构建产物：`app/build/outputs/apk/foss/debug/app-foss-debug.apk`（58,581,731 bytes，2026-12-21 23:15）
- 同目录 `app/build/outputs/apk/foss/debug/output-metadata.json`
- 日志：`docs/sync-md-fetch/logs/assembleFossDebug.log`

## dev-2 新增测试（04-REVIEW-2）

- B1: `a bundle skipped while the switch is off is queued after the switch is turned back on`
- B2: `a cap-overflow bundle on the short-circuit path is queued on the next refresh`
- 边界: `the selection allows exactly 200 MiB and stops one byte over`、`a bundle with no size sorts last and costs no budget`、`equal sizes break by remoteId and zero is a size`
- `an enabled round that queues nothing records zero`、`the account is checked again before the enqueue`
- A-3 两例补 `assertTrue(result.completed)`
