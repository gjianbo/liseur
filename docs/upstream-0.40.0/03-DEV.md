# 03-DEV · upstream-0.40.0

阶段：dev-1

## 1. 改动清单

merge commit `a2e26deafa56952d2ce8ae742f476f36a66d87ec`，主题 `merge: Sync upstream v0.40.0`，第一父 `4e12123b68506a87a54545bdd49ff8c3f4538237`，第二父 `57a69bf543fb932e39d13d490ac969bee99765ec`（v0.40.0）。在 main 的 4e12123 上 `git merge v0.40.0` 生成；没 rebase、没 cherry-pick。

取对象：`git fetch origin tag v0.40.0`（没 `--tags`）→ `v0.40.0^{commit}` = 57a69bf5；本地 `v0.39.0` 仍指 8e840a3（未被改）。

| 文件 | 改了什么 | 对应验收 |
|---|---|---|
| `app/build.gradle.kts` | 唯一 1 块冲突（:60-70）：取上游 `versionCode = 144`（:60）/ `versionName = "0.40.0"`（:61），保留 fork 的 `FORK(gjianbo/liseur)` 注释（:62-64）与 `ndk { abiFilters += "arm64-v8a" }`（:65）；`applicationId = "com.hnwd.liseur"`（:57）没碰 | V-1、V-2 |
| `docs/release-notes/v0.40.0.md` | 新文件，原样取上游：36 行 / 4,972 B / blob 618e1ab35f0833abc396d75cfdd98b0c220a59ed | V-3 |
| `fastlane/metadata/android/en-US/changelogs/144.txt` | 新文件，原样取上游：1 行 / 375 B / blob 6c7045a9751c80105f3285eba75ea7402f419a82 | V-3 |

`git diff --name-status 4e12123 HEAD` 恰 3 行（M app/build.gradle.kts、A docs/release-notes/v0.40.0.md、A fastlane/metadata/android/en-US/changelogs/144.txt）；`git diff --shortstat 4e12123 HEAD` = `3 files changed, 39 insertions(+), 2 deletions(-)`。

冲突原文（app/build.gradle.kts:60-70，`git merge v0.40.0` 的 `<<<<<<< HEAD` 侧是 fork 133 / 0.39.5 + FORK 注释 + ndk，`=======` 侧是上游 144 / 0.40.0）→ 解法：只取上游两行版本号，FORK 注释与 ndk 两行原样留着。解后 60-65 行 = `versionCode = 144` / `versionName = "0.40.0"` / `// FORK(gjianbo/liseur): this build is only ever installed on 64-bit ARM` / `// phones, so the x86, x86_64 and armeabi native libraries are dead` / `// weight — 44 MB of the APK, most of it ML Kit's translation library.` / `ndk { abiFilters += "arm64-v8a" }`。全仓无冲突标记（`git grep -nE '^(<<<<<<< |=======$|>>>>>>> )' -- . ':!docs/upstream-0.40.0'` 0 命中）。

UPSTREAM_EDITS re-check：33 条逐条见 `docs/upstream-0.40.0/UPSTREAM-EDITS-RECHECK.md`（1 条 §1 早被 §6 取代，只记录；其余 32 条通过）。总 `FORK(gjianbo/liseur)` 81 行 / 28 文件，与 4e12123 基线逐文件一致（`logs/dev-1-fork-grep.txt`）。重点第 2 条：`app/build.gradle.kts:55,62` 的 FORK 2 行在、applicationId 在 :57。

## 2. 验收标准逐条对照

| 验收 | 状态 | 证据 |
|---|---|---|
| M-1 | 未通过（原文） | 3 个子句通过：`git merge-base --is-ancestor 57a69bf5 HEAD` exit 0；`git rev-list --count 57a69bf5..HEAD` = 66；`git rev-list --count HEAD..57a69bf5` = 0。第 4 子句 `git rev-list --count c7f6026..HEAD` 实测 178 ≠ 原文 177（`git rev-list --count c7f6026..4e12123` = 176，merge 新带 57a69bf5 + merge commit = +2 → 178）；不改 FROZEN 标准，交 01-SPEC 所有者勘误。见 `logs/dev-1-git-facts.txt` |
| M-2 | 通过 | `git log -1 --format=%P` = `4e12123b68506a87a54545bdd49ff8c3f4538237 57a69bf543fb932e39d13d490ac969bee99765ec`；`%s` = `merge: Sync upstream v0.40.0`（HEAD a2e26de） |
| M-3 | 通过 | `git diff --name-status 4e12123 HEAD` 3 行；`git diff --shortstat 4e12123 HEAD` = `3 files changed, 39 insertions(+), 2 deletions(-)` |
| M-4 | 通过 | 冲突标记 grep 0 命中（exit 1 无匹配）；`git status --porcelain` = 原 5 个 untracked（.codex-attachments/、.dsh-vision-toolkit/、.pipeline/、docs/upstream-audiobook/、hack/reproducer/webdav-fixture.py）+ `docs/upstream-0.40.0/`，无 tracked 改动 |
| M-5 | 通过 | `git diff --name-only 4e12123 HEAD -- docs/upstream-audiobook` 为空 |
| M-6 | 通过 | `git merge-base --is-ancestor 4e12123 HEAD` exit 0；`git merge-base 4e12123 57a69bf5` = `be66a450c0d1bd906bcf667ed8fd04f19e0e9a46` |
| V-1 | 通过 | `git grep -nE 'versionCode\|versionName' -- app/build.gradle.kts` → :60 `versionCode = 144`、:61 `versionName = "0.40.0"`、:123 `versionNameSuffix = "-dev"` |
| V-2 | 通过 | `git diff 4e12123 HEAD -- app/build.gradle.kts` 只 2 删 2 增（−133、−0.39.5 → +144、+0.40.0）；FORK 注释（:62-64）与 `ndk { abiFilters += "arm64-v8a" }`（:65）原样在（diff 看不到它们） |
| V-3 | 通过 | `git rev-parse HEAD:docs/release-notes/v0.40.0.md` = 618e1ab…；`…/144.txt` = 6c7045a…；`git diff 57a69bf5 HEAD -- <两文件>` 为空 |
| V-4 | 通过 | `git diff --name-only 4e12123 HEAD \| wc -l` = 3（3 个文件，无第 4 个） |
| B-1 | 通过 | `./gradlew :app:assembleFossDebug --offline` → BUILD SUCCESSFUL in 1m 6s（`logs/dev-1-assembleFossDebug.log`）；APK `app/build/outputs/apk/foss/debug/app-foss-debug.apk` 57,311,114 B |
| B-2 | 通过 | `./gradlew :app:testFossDebugUnitTest --offline` → BUILD SUCCESSFUL in 2m 8s（`logs/dev-1-testFossDebugUnitTest.log`）；579 个 XML / 6890 tests / 0 failures / 0 errors / 0 skipped（`logs/dev-1-testFossDebugUnitTest-summary.txt`） |
| B-3 | 通过 | `./gradlew :app:lintFossDebug --offline` → BUILD SUCCESSFUL in 7m 36s（`logs/dev-1-lintFossDebug.log`）；`app/build/reports/lint-results-fossDebug.txt` → 0 errors, 841 warnings, 8 hints |
| B-4 | 通过 | `./gradlew :app:compilePlayDebugKotlin --offline` → BUILD SUCCESSFUL in 22s（`logs/dev-1-compilePlayDebugKotlin.log`） |
| N-1 | 通过 | `git tag --points-at HEAD` 为空；`git diff --name-only 4e12123 HEAD -- docs/upstream-audiobook` 为空 |

**M-1 说明（未改 01-SPEC 第 4 节）**：原文最后一句 `git rev-list --count c7f6026..HEAD` = 177 与实测 178 矛盾。merge 前 `git rev-list --count c7f6026..4e12123` = 176（01-SPEC §7.1 自己写的值），本 merge 使 57a69bf5（+1）与 merge commit a2e26de（+1）新可达，176+2=178。按原文记未通过，交 01-SPEC 所有者勘误。

## 3. 发现但未处理

- M-1 第 4 子句数字对不上（实测 178，原文 177）：算术上 176 基线 + 57a69bf5 + merge commit = 178，原文只 +1。按「不改 FROZEN 01-SPEC」只记录，交 01-SPEC 所有者勘误。其余 3 子句通过。
- `git fetch origin tag v0.40.0` 同时带入了上游同名 tag `code/144`（同指 57a69bf5）。不是 `--tags` 全量；`git tag --points-at HEAD` 仍空。本地 v0.39.0 未被改（仍 8e840a3）。
- 本轮无其它留而未决。

## 4. 证据与日志路径

- git 实测：`docs/upstream-0.40.0/logs/dev-1-git-facts.txt`（M/V/N 全部命令与输出）；`docs/upstream-0.40.0/logs/dev-1-acceptance-checks.txt`（判定读数）
- FORK 基线对照：`docs/upstream-0.40.0/logs/dev-1-fork-grep.txt`（81 行 / 28 文件，逐文件与 4e12123 同）
- 构建：`docs/upstream-0.40.0/logs/dev-1-assembleFossDebug.log` → `app/build/outputs/apk/foss/debug/app-foss-debug.apk`
- 单测：`docs/upstream-0.40.0/logs/dev-1-testFossDebugUnitTest.log`、`docs/upstream-0.40.0/logs/dev-1-testFossDebugUnitTest-summary.txt`（579 XML / 6890 tests / 0 fail / 0 err / 0 skipped）
- lint：`docs/upstream-0.40.0/logs/dev-1-lintFossDebug.log`；报告 `app/build/reports/lint-results-fossDebug.txt`（0 errors, 841 warnings, 8 hints）
- play 编译：`docs/upstream-0.40.0/logs/dev-1-compilePlayDebugKotlin.log`
- re-check：`docs/upstream-0.40.0/UPSTREAM-EDITS-RECHECK.md`
- 04-REVIEW-1 #1 复核：`docs/upstream-0.40.0/logs/dev-1-m1-recheck.txt`

## 5. 04-REVIEW-1 #1 复核（dev-1）

04-REVIEW-1 第 1 行 VERDICT: BLOCKED，阻塞项 #1 = 01-SPEC §4 M-1 第 4 子句 `git rev-list --count c7f6026..HEAD` 原文 177、实测 178。

复核结论：**属实是 01-SPEC §4 M-1 的算术笔误，记录没有错。**

- 实测 178：`git rev-list --count c7f6026..HEAD` = 178；`git rev-list --count c7f6026..4e12123` = 176（01-SPEC §7.1 自己也写 176）；`git rev-list --count 4e12123..HEAD` = 2，`git rev-list --oneline 4e12123..HEAD` = `a2e26de merge: Sync upstream v0.40.0` + `57a69bf5 chore: release v0.40.0` → 176 + 2 = 178。
- 原文只算 +1（漏了 57a69bf5 自身也可达：`git merge-base --is-ancestor 57a69bf5 4e12123` exit 1，merge 前它不是 4e12123 的祖先）→ 177 不可达。
- 其余 3 子句照样通过：ancestor exit 0；`git rev-list --count 57a69bf5..HEAD` = 66；`git rev-list --count HEAD..57a69bf5` = 0。
- 处理：不改 01-SPEC §4（FROZEN），不改判——M-1 仍按原文记「未通过（原文）」，不写成通过；交 01-SPEC 所有者出勘误。证据 `docs/upstream-0.40.0/logs/dev-1-m1-recheck.txt`。
