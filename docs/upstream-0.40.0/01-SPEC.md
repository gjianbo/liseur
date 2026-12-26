# 01-SPEC · upstream-0.40.0
状态：FROZEN
项目类型：老项目
界面：无

## 1 目标

把上游 chmouel/liseur 的 v0.40.0 发布（tag v0.40.0 → 57a69bf543fb932e39d13d490ac969bee99765ec，`chore: release v0.40.0`，父 be66a450c0d1bd906bcf667ed8fd04f19e0e9a46）跟进到 gjianbo/liseur fork 的 main（HEAD 4e12123b68506a87a54545bdd49ff8c3f4538237）：相对已合入的 be66a450，上游只多这 1 个 commit、3 个文件（`git diff --stat be66a450 57a69bf5` → 3 files changed, 39 insertions(+), 2 deletions(-)：app/build.gradle.kts 的 versionCode 128→144、versionName 0.39.0→0.40.0，新增 docs/release-notes/v0.40.0.md 36 行、fastlane/metadata/android/en-US/changelogs/144.txt 1 行）。0.40.0 的代码已在上轮 4e12123（111 提交 merge）里，本轮不再重做——只在 main 上 `git merge v0.40.0` 这一个 release commit，并解 app/build.gradle.kts 的唯一 1 块冲突（fork 133 / 0.39.5 对上游 144 / 0.40.0，见 §5 Q1）。

## 2 范围

### 2.1 做

- **合并**：在 main 的 4e12123 上 `git merge v0.40.0`（57a69bf5）→ 一个 merge commit：第一父 4e12123b68506a87a54545bdd49ff8c3f4538237、第二父 57a69bf543fb932e39d13d490ac969bee99765ec。不 rebase。先例：fed6a74 `merge: Sync upstream v0.39.0`（`git show -s --format=%P fed6a74` → 6703971 c7f6026）。提交标题沿先例：`merge: Sync upstream v0.40.0`。
- **取对象**：本地是 shallow（`git rev-parse --is-shallow-repository` = true，`.git/shallow` = 4fd56be31c90610617b1b4892ebf008a562673f6），本地没有 57a69bf5（`git cat-file -t 57a69bf5` → fatal）；`git ls-remote origin refs/tags/v0.40.0` → 57a69bf5…，`refs/heads/main` → 57a69bf5…，而本地 `git rev-parse origin/main` = be66a450（陈旧）。先 `git fetch origin tag v0.40.0`，再 merge。**别 `git fetch origin --tags`**：本地 v0.39.0 tag 指 fork 的 8e840a3，上游 v0.39.0 指 c7f6026（`git ls-remote origin refs/tags/v0.39.0`），同名不同点会撞；别 force 本地 tag。
- **解唯一冲突**：`git merge-tree --write-tree --name-only --messages` 预演（fork main 4e12123 vs 57a69bf5）→ 1 个文件 1 块：`app/build.gradle.kts`，冲突标记在第 60–70 行。fork 侧（:60-66）= `versionCode = 133` / `versionName = "0.39.5"` + `FORK(gjianbo/liseur)` 注释 + `ndk { abiFilters += "arm64-v8a" }`；上游侧（:68-69）= `versionCode = 144` / `versionName = "0.40.0"`。解法：**取上游 144 / 0.40.0，保留 fork 的 FORK 注释与 ndk 两行**。
- **带入 2 个新文件**（auto-merge，无冲突）：`docs/release-notes/v0.40.0.md`（36 行 / 4,972 B / blob 618e1ab35f0833abc396d75cfdd98b0c220a59ed）、`fastlane/metadata/android/en-US/changelogs/144.txt`（1 行 / 375 B / blob 6c7045a9751c80105f3285eba75ea7402f419a82）。原样取上游。
- **merge 后 re-check**：`docs/UPSTREAM_EDITS.md` 33 条（`grep -c '^### '` = 33，847 行）逐条过（AGENTS.md:189-190）；重点第 2 条（:66-74，`app/build.gradle.kts` 的 applicationId `com.hnwd.liseur`）——本 merge 碰同一文件，确认 FORK 标记没丢。merge 前基线：`FORK(gjianbo/liseur)` 81 行 / 28 文件。
- **验证**：`./gradlew :app:assembleFossDebug --offline`、`./gradlew :app:testFossDebugUnitTest --offline`（上轮基线 6890 tests）、`./gradlew :app:lintFossDebug --offline`、`./gradlew :app:compilePlayDebugKotlin --offline`。本单无 Kotlin 改动。
- **用户可见的版本号入口**：`app/src/main/kotlin/com/chmouel/liseur/ui/settings/SettingsScreen.kt:490` 与 `app/src/main/kotlin/com/chmouel/liseur/ui/settings/AboutScreen.kt:224` 读 `BuildConfig.VERSION_NAME` → 显示 0.40.0。

### 2.2 不做

- 不重做 111 提交 merge（已在 4e12123：`git rev-list --count c7f6026..HEAD` = 176）；不 cherry-pick、不 rebase、不 reset、不改写 fork 的 64 个提交。
- 不改上游 release notes 的字，不删不改那 2 个新文件。
- 不改任何 Kotlin 代码、strings / 翻译、依赖、schema。
- 不动 `docs/upstream-audiobook/` 下任何文件。
- 不打 tag、不 push、不发 release（§5 Q3）。
- 不 force 改本地同名 tag；不用 `git fetch origin --tags`。
- 本 analysis 轮只写 `docs/upstream-0.40.0/01-SPEC.md` 与 `docs/upstream-0.40.0/STATE.md` 两个文件。

## 3 用户可见行为

- **U-1 版本号**：设置页 / 关于页的版本号从 0.39.5 变 0.40.0（`SettingsScreen.kt:490`、`AboutScreen.kt:224` 读 `BuildConfig.VERSION_NAME`）；Android 应用信息里的版本同。
- **U-2 无功能变化**：0.40.0 的功能面全部已在上轮 4e12123（111 个 audiobook 提交）里；本单只落 release commit（versionCode / versionName + 2 个 release 文档）。
- **U-3 新增 release 文档**：`docs/release-notes/v0.40.0.md`（36 行，仓库文本，不进 APK）、`fastlane/metadata/android/en-US/changelogs/144.txt`（375 B，F-Droid changelog，≤500 字符，DEVELOPER.md:795）。

## 4 验收标准

**M — merge 事实（git 命令判定）**

- [ ] **M-1** `git merge-base --is-ancestor 57a69bf543fb932e39d13d490ac969bee99765ec HEAD` 退出 0；`git rev-list --count 57a69bf5..HEAD` = 66；`git rev-list --count HEAD..57a69bf5` = 0；`git rev-list --count c7f6026..HEAD` = 177。
- [ ] **M-2** 新 HEAD 的 `git log -1 --format=%P` = `4e12123b68506a87a54545bdd49ff8c3f4538237 57a69bf543fb932e39d13d490ac969bee99765ec`（第一父 4e12123、第二父 57a69bf5）；`git log -1 --format=%s` = `merge: Sync upstream v0.40.0`。
- [ ] **M-3** `git diff --name-status 4e12123 HEAD` 恰 3 行：M app/build.gradle.kts、A docs/release-notes/v0.40.0.md、A fastlane/metadata/android/en-US/changelogs/144.txt；`git diff --shortstat 4e12123 HEAD` = `3 files changed, 39 insertions(+), 2 deletions(-)`。
- [ ] **M-4** `git grep -nE '^(<<<<<<< |=======$|>>>>>>> )' -- . ':!docs/upstream-0.40.0'` 0 命中；`git status --porcelain` 仍只有原 5 个 untracked（.codex-attachments/、.dsh-vision-toolkit/、.pipeline/、docs/upstream-audiobook/、hack/reproducer/webdav-fixture.py）+ `docs/upstream-0.40.0/`，无 tracked 改动。
- [ ] **M-5** `git diff --name-only 4e12123 HEAD -- docs/upstream-audiobook` 为空。
- [ ] **M-6** `git merge-base --is-ancestor 4e12123 HEAD` 退出 0；`git merge-base 4e12123 57a69bf5` = `be66a450c0d1bd906bcf667ed8fd04f19e0e9a46`。

**V — 版本号**

- [ ] **V-1** `app/build.gradle.kts:60` = `versionCode = 144`，`:61` = `versionName = "0.40.0"`（`git grep -nE 'versionCode|versionName' -- app/build.gradle.kts` → :60、:61、:123 versionNameSuffix）。
- [ ] **V-2** `git diff 4e12123 HEAD -- app/build.gradle.kts` 只有 2 删 2 增（−versionCode = 133、−versionName = "0.39.5" → +versionCode = 144、+versionName = "0.40.0"）；FORK(gjianbo/liseur) 的 applicationId 注释与 `ndk { abiFilters += "arm64-v8a" }` 原样在（diff 看不到它们）。
- [ ] **V-3** `git rev-parse HEAD:docs/release-notes/v0.40.0.md` = 618e1ab35f0833abc396d75cfdd98b0c220a59ed；`git rev-parse HEAD:fastlane/metadata/android/en-US/changelogs/144.txt` = 6c7045a9751c80105f3285eba75ea7402f419a82；`git diff 57a69bf5 HEAD -- docs/release-notes/v0.40.0.md fastlane/metadata/android/en-US/changelogs/144.txt` 为空。
- [ ] **V-4** `git diff --name-only 4e12123 HEAD | wc -l` = 3，无第 4 个文件。

**B — 构建与测试**

- [ ] **B-1** `./gradlew :app:assembleFossDebug --offline` → BUILD SUCCESSFUL。
- [ ] **B-2** `./gradlew :app:testFossDebugUnitTest --offline` → BUILD SUCCESSFUL，0 failures 0 errors，用例数 ≥ 6890。
- [ ] **B-3** `./gradlew :app:lintFossDebug --offline` → 0 errors。
- [ ] **B-4** `./gradlew :app:compilePlayDebugKotlin --offline` 通过。

**N — 边界**

- [ ] **N-1** `git tag --points-at HEAD` 为空（新 merge commit 上没有 tag）；`git diff --name-only 4e12123 HEAD -- docs/upstream-audiobook` 为空（未动上轮文档）。

## 5 未决问题（需用户拍板；未定则本 SPEC 保持 OPEN）

- **Q1 · fork 的 versionCode / versionName 取哪组（= 冲突解法）**：fork 现为 `app/build.gradle.kts:60-61` → `versionCode = 133` / `versionName = "0.39.5"`；上游 57a69bf5 的 `app/build.gradle.kts:58-59` → `versionCode = 144` / `versionName = "0.40.0"`。
  - **A（建议）取上游：144 / 0.40.0。** 先例 fed6a74：merge v0.39.0 时 fork 从 123 / 0.38.0 直接取上游的 128 / 0.39.0，之后 fork 自己 0.39.1→0.39.5 才把 129→133 一路 +1。144 > 133 单调；`fastlane/.../<versionCode>.txt` 的命名（DEVELOPER.md:795）也正好是 144.txt。副作用：133→144 跳 10 个号（上游 nightly 用掉 code/129..144）。
  - B：保 fork 自增 `versionCode = 134` + `versionName = "0.40.0"` → 144.txt 要改名 134.txt（否则 changelog 不挂）。
  - C：留 0.39.x 序列（0.39.6 / 134）—— 不符合「更新到这个版本」，不推荐。
- **Q2 · 用 merge commit 还是 cherry-pick**：`git merge v0.40.0` 会生成 merge commit（第一父 4e12123、第二父 57a69bf5，代价 1 文件 1 块冲突），与 fed6a74 体例一致，`git merge-base --is-ancestor v0.40.0 HEAD` 成立；cherry-pick 57a69bf5 是普通 commit 无第二父。**建议 merge commit。**
- **Q3 · 是否打 tag / push / 发 release**：fork 最近 4 个 tag 无 v 前缀（0.39.1、0.39.2、0.39.4、0.39.5），而本地 `v0.39.0` 指针是 fork 的 8e840a3 ≠ 上游 v0.39.0 的 c7f6026；另起 `v0.40.0` 又与上游 tag 重名（上游那个指 57a69bf5，不指新 merge commit）。**建议本轮只做本地 merge commit，不打 tag、不 push、不发 release**（AGENTS.md:69-70 要先问）。
- **Q4 · 上游的两个 release 文件照单全收吗**：`docs/release-notes/v0.40.0.md`（36 行 / 4,972 B，带 github user-attachments 图片链接）与 `fastlane/.../144.txt`（375 B 英文 changelog）写的是整包 audiobook 的功能（确实都在 4e12123 里）。**建议原样收下**（不改、不译）。不收则只有手改版本号一条路（见 Q2）。
- **Q5 · 要不要把 `docs/UPSTREAM_EDITS.md` 的 33 条 re-check 留档**：建议按 AGENTS.md:189-190 全过一遍并留档（预计无新增 edit，只是确认 33 条没被这次 merge 弄丢）。不是阻塞项。

## 6 技术约束与不变量

- **只 merge 不改写历史**：`git merge` 生成 merge commit；不 rebase / reset / force-push（AGENTS.md:69-70 要先问）。
- **Markdown 隔离**：对上游文件的改动只能是登记点并登记 `docs/UPSTREAM_EDITS.md`；merge 后 33 条逐条 re-check（AGENTS.md:189-190）。本次只碰 `app/build.gradle.kts` 的版本号，FORK 注释 + applicationId 不能丢。
- **版本号唯一来源** `app/build.gradle.kts:60-61`；`BuildConfig.VERSION_NAME` 的读点 `SettingsScreen.kt:490`、`AboutScreen.kt:224`；`versionCode` 只能 ==`fastlane/.../144.txt` 的号（DEVELOPER.md:795）；`versionCode`/`versionName` 只在 `chore: release vX.Y.Z` 提交里改（DEVELOPER.md:2782-2784）。
- **不改上游行为**；不 vendor / 改 Readium 类；FOSS 依赖不变（本次 0 依赖改动）。
- **构建**：Gradle wrapper、JDK 17（AGENTS.md:16-33）。
- **工作树**：只允许原 5 个 untracked + 本任务 `docs/upstream-0.40.0/`；不动 `docs/upstream-audiobook/`。
- **本 analysis 轮只写 docs/upstream-0.40.0/ 的两个文件**，不改代码/配置。

## 7 事实依据

> 观察时间 2026-12-25。57a69bf5 只在 /tmp/liseur-upstream-probe 的临时克隆里（本地 shallow 没有该对象）；refs/remotes/fork/main 是往该临时克隆里 fetch 的 fork 4e12123，只用于 merge-tree 预演。全部数字 git 实测。

### 7.1 当前 fork main 与上游 v0.40.0

| 事实 | 证据 → 结论 |
|---|---|
| 当前 HEAD | `git rev-parse HEAD` = 4e12123b68506a87a54545bdd49ff8c3f4538237；`git log -1 --format=%P` = 1b47570d3e85631962a511c797f1ce088d415ba0 be66a450c0d1bd906bcf667ed8fd04f19e0e9a46；`%s` = `Merge remote-tracking branch 'origin/main'` |
| fork main 计数 | `git rev-list --count c7f6026..HEAD` = 176；`git branch -vv` → `main 4e12123 [gjianbo/main: ahead 114]`；`git status --porcelain` → 5 个 untracked：.codex-attachments/、.dsh-vision-toolkit/、.pipeline/、docs/upstream-audiobook/、hack/reproducer/webdav-fixture.py |
| 本地 origin/main 陈旧 | `git rev-parse origin/main` = be66a450…；`git ls-remote origin refs/heads/main` = 57a69bf5…；`git ls-remote origin refs/tags/v0.40.0` = 57a69bf5…（code/144 同）|
| shallow | `git rev-parse --is-shallow-repository` = true；`.git/shallow` = 4fd56be31c90610617b1b4892ebf008a562673f6；`git cat-file -t 57a69bf5` → fatal（本地没有该对象）|
| v0.40.0 tag | 57a69bf543fb932e39d13d490ac969bee99765ec；`git show -s --format='%an / %ad / %s'` = Chmouel Boudjnah / Fri Dec 25 14:11:36 2026 +0100 / `chore: release v0.40.0`；父 be66a450；`git tag --points-at 57a69bf5` = code/144、v0.40.0（两 tag 都是轻量 tag，cat-file -t = commit）|
| 只多 1 commit | `git rev-list --count be66a450..57a69bf5` = 1；`git log --oneline be66a450..57a69bf5` → `57a69bf5 chore: release v0.40.0`；`git rev-list --count c7f6026..57a69bf5` = 112 |
| `git diff --stat be66a450 57a69bf5` | 3 files changed, 39 insertions(+), 2 deletions(-)；numstat：2 2 app/build.gradle.kts、36 0 docs/release-notes/v0.40.0.md、1 0 fastlane/metadata/android/en-US/changelogs/144.txt |
| 版本值 | 57a69bf5:app/build.gradle.kts:58 `versionCode = 144`、:59 `versionName = "0.40.0"`（be66a450 为 128 / "0.39.0"）；fork HEAD:app/build.gradle.kts:60 `versionCode = 133`、:61 `versionName = "0.39.5"`；blob：be66a450 da84d0d808ffe4a42115cbeac0b277055eef5718 → fork 9d687561727aaaef544927029b90351b62f41f05 → 57a69bf5 502316b59a8bf308ac5a54272711215ac473a0eb |
| 新文件 blob | docs/release-notes/v0.40.0.md = 618e1ab35f0833abc396d75cfdd98b0c220a59ed（36 行 / 4,972 B）；144.txt = 6c7045a9751c80105f3285eba75ea7402f419a82（1 行 / 375 B）；fork main 4e12123 里都不存在 |
| 已合过的代码 | `git rev-list --count c7f6026..HEAD` 176 = fork 64 + 上游 111 + merge 4e12123 1——0.40.0 的代码面（be66a450）已在 HEAD 的祖先里 |

### 7.2 合并预演（只读，在 /tmp/liseur-upstream-probe）

- `git merge-base refs/remotes/fork/main 57a69bf5` = be66a450c0d1bd906bcf667ed8fd04f19e0e9a46。
- `git merge-tree --write-tree --name-only --messages refs/remotes/fork/main 57a69bf5` → exit 1，树 ac46b93df9a19dbe67828552adc891e8fc910864；三条 stage 项（1 da84d0d8…、2 9d687561…、3 502316b5… 都是 app/build.gradle.kts），`CONFLICT (content): Merge conflict in app/build.gradle.kts`。**只有这 1 个文件 1 块**。
- 冲突块（merge-tree 的冲突文件）第 60–70 行：`<<<<<<< refs/remotes/fork/main`（60）→ 61 `versionCode = 133`、62 `versionName = "0.39.5"`、63-66 FORK 注释 + ndk → `=======`（67）→ 68 `versionCode = 144`、69 `versionName = "0.40.0"` → `>>>>>>> 57a69bf5`（70）。
- `git rev-list --count 57a69bf5..refs/remotes/fork/main` = 65（当前），合并后应 +1 = 66。

### 7.3 规范与先例（读过）

- `AGENTS.md:69-70` 提交 / 改基 / 打 tag 要先问；`:189-190` 每次 upstream merge 后逐条 re-check `docs/UPSTREAM_EDITS.md`；`:185-190` 对上游文件的改动只能是登记点。
- `DEVELOPER.md:795` F-Droid changelog 文件名按 `<versionCode>.txt`；`:2782-2784` versionCode / versionName 只在 `chore: release vX.Y.Z` 提交里改、每个 release 都打 tag。
- `docs/UPSTREAM_EDITS.md`：847 行，`grep -c '^### '` = 33 条；第 2 条 :66-74 是 `app/build.gradle.kts` 的 applicationId。
- 先例 fed6a74 `merge: Sync upstream v0.39.0`（`git show -s --format='%H %P'` → fed6a74df6dfc2d92f6c418eca78ba5a49d0bd52，父 6703971996d08af0e566fb72cc61aec93469224a c7f6026d8b33ee904928d8deef1a9e4a9602c2e3）：merge 后 128 / "0.39.0"（前一站 6703971 = 123 / "0.38.0"）；之后 fork 自己 0.39.1→0.39.5 依次 129→133。
- `FORK(gjianbo/liseur)` 基线：81 行 / 28 文件（`git grep -c` 求和）。
- 版本号显示：`SettingsScreen.kt:490`、`AboutScreen.kt:224`（`BuildConfig.VERSION_NAME`）。
- 本会话 available_skills 目录没有与本任务（上游版本跟进方案写作）精确匹配的 skill；无 MCP 代码库工具。事实全部来自 git 只读命令 + 文件读取。
- 本地 tag 坑：本地 v0.39.0 → 8e840a3（fork），上游 v0.39.0 → c7f6026（`ls-remote`）；本地还有 v0.39.1 → 74e8a1e、v0.39.3 → 5321997 等 fork 自己的同名 tag。

## 8 原型

无界面，无原型

## 9 勘误（2026-12-26 用户裁定）

用户对 04-REVIEW-1 阻塞项 #1 的 M-1 数字矛盾作出裁定，原话：「继续完成」（即采纳上一轮报告的建议：以实测为准，出勘误）。含义：01-SPEC §4 M-1 第 4 子句 `git rev-list --count c7f6026..HEAD` 的 177 是算术笔误，以实测 178 为准（176 基线 + 57a69bf5 + merge commit a2e26de 两个新可达提交 = 178）；其余 3 子句通过（`git merge-base --is-ancestor 57a69bf5 HEAD` exit 0、`git rev-list --count 57a69bf5..HEAD` = 66、`git rev-list --count HEAD..57a69bf5` = 0）。本节只追加，01-SPEC 原有行未改。
