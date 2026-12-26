# 05-TEST · upstream-0.40.0

环境：macOS（arm64）· JDK 17.0.8（Oracle 17.0.8+9-LTS-211）· Gradle 9.9.3（wrapper，`--offline`）· main @ a2e26deafa56952d2ce8ae742f476f36a66d87ec · 界面：无（无设备 / 模拟器项）

能力目录核对：本会话 available_skills 中没有与本次「构建 / 单测复测」精确匹配的 skill，也无匹配的 MCP / host 工具；复测用 shell 的 git / Gradle wrapper 临时步骤完成。

## 本轮复跑

| 命令 | 退出 | 结果 | 日志 |
|---|---|---|---|
| `./gradlew :app:testFossDebugUnitTest --offline --rerun-tasks` | 0 | BUILD SUCCESSFUL in 7m 13s（36 actionable tasks: 36 executed）；579 classes / 6890 tests / 0 failures / 0 errors / 0 skipped | `docs/upstream-0.40.0/logs/test-round-testFossDebugUnitTest.log` · `docs/upstream-0.40.0/logs/test-round-testFossDebugUnitTest-summary.txt` |
| `./gradlew :app:assembleFossDebug --offline` | 0 | BUILD SUCCESSFUL in 15s（42 actionable tasks: 42 up-to-date）；APK 57,311,114 B 存在 | `docs/upstream-0.40.0/logs/test-round-assembleFossDebug.log` · `app/build/outputs/apk/foss/debug/app-foss-debug.apk` |
| `./gradlew :app:lintFossDebug --offline` | 0 | BUILD SUCCESSFUL in 16m 54s；0 errors, 841 warnings, 8 hints | `docs/upstream-0.40.0/logs/test-round-lintFossDebug.log` · `app/build/reports/lint-results-fossDebug.txt` |
| `./gradlew :app:compilePlayDebugKotlin --offline` | 0 | BUILD SUCCESSFUL in 3s（11 actionable tasks: 11 up-to-date） | `docs/upstream-0.40.0/logs/test-round-compilePlayDebugKotlin.log` |
| git 事实重算（M-1…M-6、V-1…V-4、N-1） | — | 全部复算值见 `docs/upstream-0.40.0/logs/test-round-git-facts.txt` | `docs/upstream-0.40.0/logs/test-round-git-facts.txt` |

复跑时间：2026-12-26 09:33–10:08（CST）。上一轮 dev-1 的 06:04–06:14 结果文件已被本轮 `--rerun-tasks` 覆盖重写（`app/build/test-results/testFossDebugUnitTest/*.xml` mtime 09:51:02）。

## 用例（逐条验收结果 · 01-SPEC §4，含 §9 勘误）

汇总：15 条验收标准 → 通过 15 · 豁免 0 · 不通过 0。

验收项按 01-SPEC §4 逐条计数，共 15 项。M 类 6 项、V 类 4 项、B 类 4 项、N 类 1 项。第二轮审核汇总已按此计数更正。

| # | 对应验收标准 | 操作 | 预期 | 实际 | 判定 | 产物 |
|---|---|---|---|---|---|---|
| M-1 | 57a69bf5 是祖先；57a69bf5..HEAD=66；HEAD..57a69bf5=0；c7f6026..HEAD=178（§9 勘误） | `git merge-base --is-ancestor 57a69bf5 HEAD`；`git rev-list --count 57a69bf5..HEAD`；`git rev-list --count HEAD..57a69bf5`；`git rev-list --count c7f6026..HEAD` | exit 0；66；0；178（§9 勘误，原文 177 系笔误） | exit 0；66；0；178（c7f6026..4e12123=176，4e12123..HEAD=2 → 176+2=178） | 通过 | `docs/upstream-0.40.0/logs/test-round-git-facts.txt` |
| M-2 | 两父 = 4e12123 + 57a69bf5；标题 merge: Sync upstream v0.40.0 | `git log -1 --format=%P`；`git log -1 --format=%s`（HEAD a2e26de） | `4e12123b68506a87a54545bdd49ff8c3f4538237 57a69bf543fb932e39d13d490ac969bee99765ec`；`merge: Sync upstream v0.40.0` | 同左，逐字一致 | 通过 | `docs/upstream-0.40.0/logs/test-round-git-facts.txt` |
| M-3 | diff --name-status 4e12123 HEAD 恰 3 行；shortstat 3 files changed, 39 insertions(+), 2 deletions(-) | `git diff --name-status 4e12123 HEAD`；`git diff --shortstat 4e12123 HEAD` | 恰 3 行（M/A/A）；3 files changed, 39 insertions(+), 2 deletions(-) | 3 行：M app/build.gradle.kts、A docs/release-notes/v0.40.0.md、A fastlane/metadata/android/en-US/changelogs/144.txt；3 files changed, 39 insertions(+), 2 deletions(-)（numstat 2/2、36/0、1/0） | 通过 | `docs/upstream-0.40.0/logs/test-round-git-facts.txt` |
| M-4 | 无冲突标记；status 仅原 5 个 untracked + docs/upstream-0.40.0/ | `git grep -nE '^(<<<<<<< \|=======$ \|>>>>>>> )' -- . ':!docs/upstream-0.40.0'`；`git status --porcelain` | 0 命中；原 5 个 untracked + docs/upstream-0.40.0/，无 tracked 改动 | exit 1（0 命中）；6 行 = .codex-attachments/、.dsh-vision-toolkit/、.pipeline/、docs/upstream-0.40.0/、docs/upstream-audiobook/、hack/reproducer/webdav-fixture.py，无 tracked 改动 | 通过 | `docs/upstream-0.40.0/logs/test-round-git-facts.txt` |
| M-5 | 未动 docs/upstream-audiobook | `git diff --name-only 4e12123 HEAD -- docs/upstream-audiobook` | 空 | 空（0 行） | 通过 | `docs/upstream-0.40.0/logs/test-round-git-facts.txt` |
| M-6 | 4e12123 是祖先；merge-base 4e12123 57a69bf5 = be66a450 | `git merge-base --is-ancestor 4e12123 HEAD`；`git merge-base 4e12123 57a69bf5` | exit 0；be66a450c0d1bd906bcf667ed8fd04f19e0e9a46 | exit 0；be66a450c0d1bd906bcf667ed8fd04f19e0e9a46 | 通过 | `docs/upstream-0.40.0/logs/test-round-git-facts.txt` |
| V-1 | app/build.gradle.kts:60 = versionCode = 144；:61 = versionName = "0.40.0"；:123 versionNameSuffix | `git grep -nE 'versionCode\|versionName' -- app/build.gradle.kts` | :60、:61、:123 三行如左 | :60 `versionCode = 144`、:61 `versionName = "0.40.0"`、:123 `versionNameSuffix = "-dev"` | 通过 | `docs/upstream-0.40.0/logs/test-round-git-facts.txt` |
| V-2 | app/build.gradle.kts diff 2 删 2 增；FORK 注释与 ndk 原样在 | `git diff 4e12123 HEAD -- app/build.gradle.kts`；`git diff --numstat` | 2 删 2 增（−133、−0.39.5 → +144、+0.40.0）；FORK 注释与 ndk 在 | numstat 2 2；−versionCode = 133 / −versionName = "0.39.5" → +144 / +0.40.0；FORK :55,62、applicationId :57、ndk { abiFilters += "arm64-v8a" } :65 在（diff 看不到它们） | 通过 | `docs/upstream-0.40.0/logs/test-round-git-facts.txt` |
| V-3 | 两新文件 blob 对；与 57a69bf5 无差 | `git rev-parse HEAD:docs/release-notes/v0.40.0.md`；`git rev-parse HEAD:fastlane/metadata/android/en-US/changelogs/144.txt`；`git diff 57a69bf5 HEAD -- <两文件>` | 618e1ab…；6c7045a…；空 | 618e1ab35f0833abc396d75cfdd98b0c220a59ed（4,972 B / 36 行）；6c7045a9751c80105f3285eba75ea7402f419a82（375 B / 1 行）；diff 空 | 通过 | `docs/upstream-0.40.0/logs/test-round-git-facts.txt` |
| V-4 | `git diff --name-only 4e12123 HEAD \| wc -l` = 3，无第 4 个文件 | `git diff --name-only 4e12123 HEAD \| wc -l` | 3 | 3（app/build.gradle.kts、docs/release-notes/v0.40.0.md、fastlane/metadata/android/en-US/changelogs/144.txt） | 通过 | `docs/upstream-0.40.0/logs/test-round-git-facts.txt` |
| B-1 | ./gradlew :app:assembleFossDebug --offline → BUILD SUCCESSFUL | `./gradlew :app:assembleFossDebug --offline` | BUILD SUCCESSFUL | BUILD SUCCESSFUL in 15s（42 actionable tasks: 42 up-to-date）；APK 57,311,114 B 存在 | 通过 | `docs/upstream-0.40.0/logs/test-round-assembleFossDebug.log` · `app/build/outputs/apk/foss/debug/app-foss-debug.apk` |
| B-2 | testFossDebugUnitTest --offline → BUILD SUCCESSFUL，0 failures 0 errors，≥6890 tests | `./gradlew :app:testFossDebugUnitTest --offline --rerun-tasks` + 聚合 TEST-*.xml | BUILD SUCCESSFUL；0 failures 0 errors；≥6890 | BUILD SUCCESSFUL in 7m 13s（36 actionable tasks: 36 executed）；579 XML / 6890 tests / 0 failures / 0 errors / 0 skipped | 通过 | `docs/upstream-0.40.0/logs/test-round-testFossDebugUnitTest.log` · `docs/upstream-0.40.0/logs/test-round-testFossDebugUnitTest-summary.txt` · `app/build/test-results/testFossDebugUnitTest/` |
| B-3 | lintFossDebug --offline → 0 errors | `./gradlew :app:lintFossDebug --offline`；读 `app/build/reports/lint-results-fossDebug.txt` | 0 errors | BUILD SUCCESSFUL in 16m 54s（32 actionable tasks: 8 executed, 24 up-to-date）；`0 errors, 841 warnings, 8 hints` | 通过 | `docs/upstream-0.40.0/logs/test-round-lintFossDebug.log` · `app/build/reports/lint-results-fossDebug.txt` |
| B-4 | compilePlayDebugKotlin --offline 通过 | `./gradlew :app:compilePlayDebugKotlin --offline` | 通过 | BUILD SUCCESSFUL in 3s（11 actionable tasks: 11 up-to-date） | 通过 | `docs/upstream-0.40.0/logs/test-round-compilePlayDebugKotlin.log` |
| N-1 | git tag --points-at HEAD 空；docs/upstream-audiobook diff 空 | `git tag --points-at HEAD`；`git diff --name-only 4e12123 HEAD -- docs/upstream-audiobook` | 空；空 | 空；空 | 通过 | `docs/upstream-0.40.0/logs/test-round-git-facts.txt` |

## 豁免项

无。

## 失败项

| # | 现象 | 复现步骤 | 日志定位 | 档位 |
|---|---|---|---|---|
| — | 无 | — | — | — |

失败项：0
