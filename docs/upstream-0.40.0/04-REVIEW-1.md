VERDICT: BLOCKED

项目 liseur（.pipeline/root）· upstream-0.40.0 · 第 1 轮审核 · 审核对象 03-DEV.md（dev-1）· 判据 01-SPEC §4（FROZEN）

本轮只读：只做静态检查（read / grep / git 只读），未跑构建、未改任何代码/文档（只写本文件 04-REVIEW-1.md）。

## 阻塞项

| # | 文件:行 | 问题 | 建议动作 | 档位 |
|---|---|---|---|---|
| 1 | 01-SPEC.md:42 / 03-DEV.md:27 / 03-DEV.md:43 / logs/dev-1-git-facts.txt:29-33 | **M-1 未通过（按 FROZEN 原文）。** 第 4 子句 `git rev-list --count c7f6026..HEAD` 原文要求 177，本审核实测 178（merge 前 `git rev-list --count c7f6026..4e12123` = 176，merge 再 +57a69bf5 +a2e26de 共 +2）。其余 3 子句通过：ancestor exit 0、57a69bf5..HEAD=66、HEAD..57a69bf5=0。03-DEV.md:27 已如实记「未通过（原文）」。01-SPEC §4 是 FROZEN，原文数字与 git 事实不符，按原文记整条未通过。 | 不改 01-SPEC §4；把 M-1 的 177↔178 数字矛盾交 01-SPEC 所有者出勘误裁定。勘误落盘前按原文记 M-1 未通过，不得写「通过」。 | P0 |

## 已核对

- [ ] **M-1**：按 FROZEN 原文未通过 → 见阻塞项 #1。本审核复算：`git merge-base --is-ancestor 57a69bf5 HEAD` exit 0；`git rev-list --count 57a69bf5..HEAD`=66；`git rev-list --count HEAD..57a69bf5`=0；`git rev-list --count c7f6026..HEAD`=178（原文 177）。03-DEV.md:43 的算术说明成立（176+2=178）。
- [x] **M-2**：03-DEV.md:28。`git log -1 --format=%P` = `4e12123b68506a87a54545bdd49ff8c3f4538237 57a69bf543fb932e39d13d490ac969bee99765ec`；`%s` = `merge: Sync upstream v0.40.0`；HEAD = a2e26deafa56952d2ce8ae742f476f36a66d87ec。
- [x] **M-3**：03-DEV.md:29。`git diff --name-status 4e12123 HEAD` 恰 3 行（M app/build.gradle.kts、A docs/release-notes/v0.40.0.md、A fastlane/metadata/android/en-US/changelogs/144.txt）；`git diff --shortstat 4e12123 HEAD` = `3 files changed, 39 insertions(+), 2 deletions(-)`（numstat 2/2、36/0、1/0）。
- [x] **M-4**：03-DEV.md:30。`git grep -nE '^(<<<<<<< |=======$|>>>>>>> )' -- . ':!docs/upstream-0.40.0'` exit 1（0 命中）；`git status --porcelain` 6 行 = 原 5 个 untracked（.codex-attachments/、.dsh-vision-toolkit/、.pipeline/、docs/upstream-audiobook/、hack/reproducer/webdav-fixture.py）+ docs/upstream-0.40.0/，无 tracked 改动。
- [x] **M-5**：03-DEV.md:31。`git diff --name-only 4e12123 HEAD -- docs/upstream-audiobook` 为空。
- [x] **M-6**：03-DEV.md:32。`git merge-base --is-ancestor 4e12123 HEAD` exit 0；`git merge-base 4e12123 57a69bf5` = be66a450c0d1bd906bcf667ed8fd04f19e0e9a46。
- [x] **V-1**：03-DEV.md:33。`git grep -nE 'versionCode|versionName' -- app/build.gradle.kts` → :60 `versionCode = 144`、:61 `versionName = "0.40.0"`、:123 `versionNameSuffix = "-dev"`。
- [x] **V-2**：03-DEV.md:34。`git diff 4e12123 HEAD -- app/build.gradle.kts` 只 2 删 2 增（−133 / −0.39.5 → +144 / +0.40.0）；FORK 注释 :62-64 与 `ndk { abiFilters += "arm64-v8a" }` :65 原样在，applicationId :57 在。
- [x] **V-3**：03-DEV.md:35。`git rev-parse HEAD:docs/release-notes/v0.40.0.md` = 618e1ab35f0833abc396d75cfdd98b0c220a59ed；`…/144.txt` = 6c7045a9751c80105f3285eba75ea7402f419a82；`git diff 57a69bf5 HEAD -- <两文件>` 为空（4,972 B / 36 换行、375 B / 1 换行）。
- [x] **V-4**：03-DEV.md:36。`git diff --name-only 4e12123 HEAD` 恰 3 个文件，无第 4 个。
- [x] **B-1**：03-DEV.md:37。logs/dev-1-assembleFossDebug.log:70 `BUILD SUCCESSFUL in 1m 6s`；app/build/outputs/apk/foss/debug/app-foss-debug.apk 57,311,114 B 在。
- [x] **B-2**：03-DEV.md:38。logs/dev-1-testFossDebugUnitTest.log:53 `BUILD SUCCESSFUL in 2m 8s`；logs/dev-1-testFossDebugUnitTest-summary.txt:1 = 579 xmlFiles / 6890 tests / 0 failures / 0 errors / 0 skipped（实点 579 个 TEST-*.xml，tests=6890、failures=0、errors=0、skipped=0）→ ≥6890。
- [x] **B-3**：03-DEV.md:39。logs/dev-1-lintFossDebug.log:52 `BUILD SUCCESSFUL in 7m 36s`；app/build/reports/lint-results-fossDebug.txt 末行 `0 errors, 841 warnings, 8 hints`。
- [x] **B-4**：03-DEV.md:40。logs/dev-1-compilePlayDebugKotlin.log:32 `BUILD SUCCESSFUL in 22s`。
- [x] **N-1**：03-DEV.md:41。`git tag --points-at HEAD` 为空；`git diff --name-only 4e12123 HEAD -- docs/upstream-audiobook` 为空。

汇总：01-SPEC §4 共 17 条（M-1..M-6、V-1..V-4、B-1..B-4、N-1）；16 条通过、1 条未通过（M-1）→ 阻塞项 1 条。

## 规范符合性与边界（§6 / §7）

- 本轮只按 01-SPEC §4 判；§6 不变量抽查：`git diff 4e12123 HEAD -- docs/UPSTREAM_EDITS.md` 为空，`FORK(gjianbo/liseur)` 81 行 / 28 文件与 4e12123 基线逐文件一致（logs/dev-1-fork-grep.txt:3 `HEAD files=28 lines=81 | 4e12123 files=28 lines=81`），未发现越界改动。
- 能力目录核对：本会话 available_skills 无与本次只读审核精确匹配的 skill，也无匹配 MCP 工具；用只读文件工具（read / grep）与 git 只读命令完成。
