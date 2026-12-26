# 任务：把上游 chmouel/liseur v0.40.0 发布（57a69bf5）跟进到 gjianbo/liseur fork 的 main
阶段：验收完成（15 项通过，0 项阻塞）

## 1 目标

把上游 chmouel/liseur 的 v0.40.0 发布（tag v0.40.0 → 57a69bf543fb932e39d13d490ac969bee99765ec，`chore: release v0.40.0`，父 be66a450c0d1bd906bcf667ed8fd04f19e0e9a46）跟进到 gjianbo/liseur fork 的 main（HEAD 4e12123b68506a87a54545bdd49ff8c3f4538237）：相对已合入的 be66a450，上游只多这 1 个 commit、3 个文件（app/build.gradle.kts 的 versionCode 128→144、versionName 0.39.0→0.40.0 + docs/release-notes/v0.40.0.md 36 行 + fastlane/metadata/android/en-US/changelogs/144.txt 1 行），0.40.0 的代码已在上轮 4e12123 里；方案 = 在 main 上 git merge v0.40.0（merge commit，第一父 4e12123、第二父 57a69bf5），解 app/build.gradle.kts 的唯一 1 块冲突（fork 133 / 0.39.5 对上游 144 / 0.40.0）。

项目根：liseur

## 2 验收标准

**M — merge 事实（git 命令判定）**

- [x] **M-1** `git merge-base --is-ancestor 57a69bf543fb932e39d13d490ac969bee99765ec HEAD` 退出 0；`git rev-list --count 57a69bf5..HEAD` = 66；`git rev-list --count HEAD..57a69bf5` = 0；`git rev-list --count c7f6026..HEAD` = 178（见 [01-SPEC §9 勘误](01-SPEC.md#9-勘误2026-12-26-用户裁定)）。
- [x] **M-2** 新 HEAD 的 `git log -1 --format=%P` = `4e12123b68506a87a54545bdd49ff8c3f4538237 57a69bf543fb932e39d13d490ac969bee99765ec`（第一父 4e12123、第二父 57a69bf5）；`git log -1 --format=%s` = `merge: Sync upstream v0.40.0`。
- [x] **M-3** `git diff --name-status 4e12123 HEAD` 恰 3 行：M app/build.gradle.kts、A docs/release-notes/v0.40.0.md、A fastlane/metadata/android/en-US/changelogs/144.txt；`git diff --shortstat 4e12123 HEAD` = `3 files changed, 39 insertions(+), 2 deletions(-)`。
- [x] **M-4** `git grep -nE '^(<<<<<<< |=======$|>>>>>>> )' -- . ':!docs/upstream-0.40.0'` 0 命中；`git status --porcelain` 仍只有原 5 个 untracked（.codex-attachments/、.dsh-vision-toolkit/、.pipeline/、docs/upstream-audiobook/、hack/reproducer/webdav-fixture.py）+ `docs/upstream-0.40.0/`，无 tracked 改动。
- [x] **M-5** `git diff --name-only 4e12123 HEAD -- docs/upstream-audiobook` 为空。
- [x] **M-6** `git merge-base --is-ancestor 4e12123 HEAD` 退出 0；`git merge-base 4e12123 57a69bf5` = `be66a450c0d1bd906bcf667ed8fd04f19e0e9a46`。

**V — 版本号**

- [x] **V-1** `app/build.gradle.kts:60` = `versionCode = 144`，`:61` = `versionName = "0.40.0"`（`git grep -nE 'versionCode|versionName' -- app/build.gradle.kts` → :60、:61、:123 versionNameSuffix）。
- [x] **V-2** `git diff 4e12123 HEAD -- app/build.gradle.kts` 只有 2 删 2 增（−versionCode = 133、−versionName = "0.39.5" → +versionCode = 144、+versionName = "0.40.0"）；FORK(gjianbo/liseur) 的 applicationId 注释与 `ndk { abiFilters += "arm64-v8a" }` 原样在（diff 看不到它们）。
- [x] **V-3** `git rev-parse HEAD:docs/release-notes/v0.40.0.md` = 618e1ab35f0833abc396d75cfdd98b0c220a59ed；`git rev-parse HEAD:fastlane/metadata/android/en-US/changelogs/144.txt` = 6c7045a9751c80105f3285eba75ea7402f419a82；`git diff 57a69bf5 HEAD -- docs/release-notes/v0.40.0.md fastlane/metadata/android/en-US/changelogs/144.txt` 为空。
- [x] **V-4** `git diff --name-only 4e12123 HEAD | wc -l` = 3，无第 4 个文件。

**B — 构建与测试**

- [x] **B-1** `./gradlew :app:assembleFossDebug --offline` → BUILD SUCCESSFUL。
- [x] **B-2** `./gradlew :app:testFossDebugUnitTest --offline` → BUILD SUCCESSFUL，0 failures 0 errors，用例数 ≥ 6890。
- [x] **B-3** `./gradlew :app:lintFossDebug --offline` → 0 errors。
- [x] **B-4** `./gradlew :app:compilePlayDebugKotlin --offline` 通过。

**N — 边界**

- [x] **N-1** `git tag --points-at HEAD` 为空（新 merge commit 上没有 tag）；`git diff --name-only 4e12123 HEAD -- docs/upstream-audiobook` 为空（未动上轮文档）。

## 3 影响面
档位：P2
契约命中：无

摘要：上游 v0.40.0 release commit（57a69bf5）merge：3 文件 / 39 insertions(+)、2 deletions(-)，1 文件 1 块冲突（app/build.gradle.kts:60-70，versionCode 133→144、versionName 0.39.5→0.40.0）；五类共享契约 0 命中、硬候选 4 条、档位 P2。详见 [02-IMPACT.md](02-IMPACT.md)。

## 4 改动
| 文件 | 谁改的 | 轮次 |
|---|---|---|
| app/build.gradle.kts | dev-1 | 1 |
| docs/release-notes/v0.40.0.md | dev-1 | 1 |
| fastlane/metadata/android/en-US/changelogs/144.txt | dev-1 | 1 |

## 5 问题清单
| # | 问题 | 档位 | 状态 | 证据 |
|---|---|---|---|---|
| M-1 | 57a69bf5 是祖先，三个提交范围的计数分别为 66、0、178 | P2 | 通过 | 按 01-SPEC §9 勘误复核，四个子项均通过。见 [最终验收报告](05-TEST.md)和 [Git 实测记录](logs/test-round-git-facts.txt)。 |
| M-2 | 两父 = 4e12123 + 57a69bf5；标题 merge: Sync upstream v0.40.0 | P2 | 已验证 | git log -1 --format=%P / %s（HEAD a2e26de） |
| M-3 | diff --name-status 4e12123 HEAD 3 行；shortstat 3 files changed, 39 insertions(+), 2 deletions(-) | P2 | 已验证 | logs/dev-1-git-facts.txt |
| M-4 | 无冲突标记；status 仅 5 个原 untracked + docs/upstream-0.40.0/ | P2 | 已验证 | git grep 0 命中；git status --porcelain |
| M-5 | 未动 docs/upstream-audiobook | P2 | 已验证 | git diff --name-only 4e12123 HEAD -- docs/upstream-audiobook 为空 |
| M-6 | 4e12123 是祖先；merge-base 4e12123 57a69bf5 = be66a450 | P2 | 已验证 | git merge-base --is-ancestor 4e12123 HEAD = 0；git merge-base = be66a450c0d1bd906bcf667ed8fd04f19e0e9a46 |
| V-1 | app/build.gradle.kts:60 versionCode = 144；:61 versionName = "0.40.0"；:123 versionNameSuffix | P2 | 已验证 | git grep -nE versionCode\|versionName -- app/build.gradle.kts |
| V-2 | app/build.gradle.kts diff 2 删 2 增；FORK 注释与 ndk 原样在 | P2 | 已验证 | git diff 4e12123 HEAD -- app/build.gradle.kts；FORK :55,62；ndk :65 |
| V-3 | 两新文件 blob 对；与 57a69bf5 无差 | P2 | 已验证 | 618e1ab…（v0.40.0.md）/ 6c7045a…（144.txt）；git diff 57a69bf5 HEAD 为空 |
| V-4 | diff --name-only 4e12123 HEAD \| wc -l = 3 | P2 | 已验证 | 3 个文件无第 4 个 |
| B-1 | ./gradlew :app:assembleFossDebug --offline → BUILD SUCCESSFUL | P2 | 已验证 | logs/dev-1-assembleFossDebug.log（1m 6s）；APK app/build/outputs/apk/foss/debug/app-foss-debug.apk 57,311,114 B |
| B-2 | ./gradlew :app:testFossDebugUnitTest --offline → BUILD SUCCESSFUL，0 failures 0 errors，≥6890 tests | P2 | 已验证 | logs/dev-1-testFossDebugUnitTest.log；logs/dev-1-testFossDebugUnitTest-summary.txt → 579 XML / 6890 tests / 0 failures / 0 errors / 0 skipped |
| B-3 | ./gradlew :app:lintFossDebug --offline → 0 errors | P2 | 已验证 | logs/dev-1-lintFossDebug.log（7m 36s）；app/build/reports/lint-results-fossDebug.txt → 0 errors, 841 warnings, 8 hints |
| B-4 | ./gradlew :app:compilePlayDebugKotlin --offline 通过 | P2 | 已验证 | logs/dev-1-compilePlayDebugKotlin.log（22s） |
| N-1 | git tag --points-at HEAD 空；docs/upstream-audiobook diff 空 | P2 | 已验证 | git tag --points-at HEAD → 空；git diff --name-only 4e12123 HEAD -- docs/upstream-audiobook → 空 |

> 第一轮审核发现 M-1 原文把提交数写成了 177。按 01-SPEC §9 勘误，以实测 178 为准，由合并前的 176 个提交加上上游发布提交和合并提交得出。第二轮审核已关闭该阻塞项。见 [第二轮审核](04-REVIEW-2.md)。

## 6 产物
build.log: docs/upstream-0.40.0/logs/dev-1-assembleFossDebug.log
logcat: 无
截图: 无
单测输出: docs/upstream-0.40.0/logs/dev-1-testFossDebugUnitTest.log
单测汇总: docs/upstream-0.40.0/logs/dev-1-testFossDebugUnitTest-summary.txt
lint日志: docs/upstream-0.40.0/logs/dev-1-lintFossDebug.log
编译日志: docs/upstream-0.40.0/logs/dev-1-compilePlayDebugKotlin.log
git 实测: docs/upstream-0.40.0/logs/dev-1-git-facts.txt
验收读数: docs/upstream-0.40.0/logs/dev-1-acceptance-checks.txt
M1复核: docs/upstream-0.40.0/logs/dev-1-m1-recheck.txt
FORK 基线: docs/upstream-0.40.0/logs/dev-1-fork-grep.txt
UPSTREAM_EDITS re-check: docs/upstream-0.40.0/UPSTREAM-EDITS-RECHECK.md
