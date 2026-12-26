# 02-IMPACT · upstream-0.40.0

档位：P2
契约命中：无

**为什么是 P2。** 方案只有上游 v0.40.0 的一个 release commit（57a69bf5）对已合入的 be66a450 的 3 个文件改动：`app/build.gradle.kts` 的 2 行版本号（versionCode 133→144、versionName 0.39.5→0.40.0，1 文件 1 块冲突）+ 2 个新增 release 文档，`git diff --shortstat be66a450 57a69bf5` → 3 files changed, 39 insertions(+), 2 deletions(-)，0 个代码/schema 文件。五类共享契约（数据库字段 / 接口路由 / 序列化字段名 / 事件名 / 技能或 preset 的输出格式）逐类扫过全部 0 命中 → 不触发「命中任何一行，档位就是 P0，没有例外」；无代码改动的纯版本号 + 文档面判 P2。硬候选 4 条（§2 表）。

**基准：01-SPEC §1/§2 方案模块 —— 第 3 级降级。** 第 1 级空：`git status --porcelain` → 6 个 untracked（.codex-attachments/、.dsh-vision-toolkit/、.pipeline/、docs/upstream-0.40.0/、docs/upstream-audiobook/、hack/reproducer/webdav-fixture.py），`git diff --name-only` → 空，无 tracked 改动。第 2 级空：`git log -1 --name-only` → 只有 4e12123 的 merge 提交说明、无路径（merge commit，`git log -1 --name-only --format=` → 0 行）。第 3 级：按 01-SPEC §1/§2 的文件路径，用只读 git 在 /tmp/liseur-upstream-probe 复核（本地 shallow：`git rev-parse --is-shallow-repository` → true，`git cat-file -t 57a69bf5` → fatal；`git ls-remote origin refs/tags/v0.40.0 refs/heads/main` → 两行都是 57a69bf543fb932e39d13d490ac969bee99765ec；`git rev-parse origin/main` → be66a450… 陈旧）。

> 行号是 2026-12-25 本轮 `git show <rev>:<path>` 的观察值；`57a69bf5:` 前缀 = 上游 v0.40.0 的 blob，不标前缀 = 当前 HEAD 4e12123 工作树。下文的 `.../` 省略 `app/src/main/kotlin/com/chmouel/liseur/`。

## 1 改动清单

`git rev-list --count be66a450..57a69bf5` → 1；`git log --oneline be66a450..57a69bf5` → `57a69bf5 chore: release v0.40.0`；`git show -s --format='%H %P %s' 57a69bf5` → `57a69bf5… be66a450… chore: release v0.40.0`。`git diff --name-status be66a450 57a69bf5` → 3 行（1 M / 2 A）；`git diff --numstat be66a450 57a69bf5` → `2 2 app/build.gradle.kts` / `36 0 docs/release-notes/v0.40.0.md` / `1 0 fastlane/metadata/android/en-US/changelogs/144.txt`；`git diff --name-only be66a450 57a69bf5 | grep -E '\.(kt|java|json|xml)$' | wc -l` → 0（无代码/schema 文件）。合并后 `git diff --name-status 4e12123 HEAD` 预期同样是下面 3 行（01-SPEC §4 M-3）。

| 文件 | 性质（新增/修改/删除） |
|---|---|
| `app/build.gradle.kts` | 修改：2 删 2 增（−`versionCode = 128` → +`144`；−`versionName = "0.39.0"` → +`"0.40.0"`；`git diff be66a450 57a69bf5 -- app/build.gradle.kts`）。HEAD `app/build.gradle.kts:60` = `versionCode = 133`、`:61` = `versionName = "0.39.5"` → 57a69bf5 的 `:58` = 144、`:59` = "0.40.0"；冲突块在 60–70 行 |
| `docs/release-notes/v0.40.0.md` | 新增：36 行 / 4,972 B / blob 618e1ab35f0833abc396d75cfdd98b0c220a59ed（`git rev-parse 57a69bf5:docs/release-notes/v0.40.0.md`、`git cat-file -s` → 4972、36 个换行）；4e12123 里不存在 |
| `fastlane/metadata/android/en-US/changelogs/144.txt` | 新增：1 行 / 375 B / blob 6c7045a9751c80105f3285eba75ea7402f419a82；4e12123 里不存在 |

### 1.1 冲突文件 —— 1 文件 / 1 块（merge-tree 预演，只读）

`git merge-base refs/remotes/fork/main 57a69bf5` → be66a450c0d1bd906bcf667ed8fd04f19e0e9a46。`git merge-tree --write-tree --name-only --messages refs/remotes/fork/main 57a69bf5` → exit 1，树 ac46b93df9a19dbe67828552adc891e8fc910864，唯一一个 `app/build.gradle.kts`，`CONFLICT (content): Merge conflict in app/build.gradle.kts`（只有这 1 个文件 1 块）。`git rev-list --count 57a69bf5..refs/remotes/fork/main` → 65（合并后 66）。

冲突块（merge-tree 写出的树 `ac46b93d:app/build.gradle.kts` 第 60–70 行）：60 `<<<<<<< refs/remotes/fork/main` → 61 `versionCode = 133`、62 `versionName = "0.39.5"`、63–66 FORK 注释 + `ndk { abiFilters += "arm64-v8a" }` → 67 `=======` → 68 `versionCode = 144`、69 `versionName = "0.40.0"` → 70 `>>>>>>> 57a69bf5`。解法（01-SPEC §2.1）：取上游 144 / 0.40.0，保留 fork 的 FORK 注释与 ndk 两行。

### 1.2 auto-merge 无其它文件

`git diff --name-status be66a450 57a69bf5` 的 3 行之外没有第 4 个文件（01-SPEC §4 M-3/V-4）。本 merge 无其它 auto-merged 共享文件。

## 2 符号候选

硬候选 = 下表 4 行。改动面只有版本号符号及它的 BuildConfig 读点，无新增/改签名的 Kotlin 类或函数。

| 符号 | 调用点（文件:行） | 备注 |
|---|---|---|
| `versionCode` | 定义 `app/build.gradle.kts:60`（HEAD `133`）→ `57a69bf5:app/build.gradle.kts:58` = `144`；读点 `.github/workflows/release.yml:74`、`fastlane/Fastfile:41`、`hack/release:221`、`hack/prepare-ci-release:65`、`hack/generate-release-notes:130` | 全仓 `git grep -n versionCode` → 77 行 / 14 文件（截断，只列关键读点）；冲突块 60–70 取上游 144 |
| `versionName` | 定义 `app/build.gradle.kts:61`（HEAD `"0.39.5"`）→ `57a69bf5:app/build.gradle.kts:59` = `"0.40.0"`；`app/build.gradle.kts:123` 的 `versionNameSuffix = "-dev"` 不动 | 全仓 `git grep -n versionName` → 24 行 / 11 文件（截断） |
| `BuildConfig.VERSION_NAME` | `.../ui/settings/SettingsScreen.kt:490`、`.../ui/settings/AboutScreen.kt:224`、`.../translate/OpenAiChatClient.kt:304`、`.../tts/OpenAiTtsClient.kt:792`、`.../reader/dictionary/WiktionaryClient.kt:381`、`app/src/foss/kotlin/com/chmouel/liseur/insights/LocalCrashReport.kt:58`、`app/src/play/kotlin/com/chmouel/liseur/insights/PostHogUsageReporting.kt:211,249`、`app/src/play/kotlin/com/chmouel/liseur/translate/GeminiTranslationClient.kt:235`、`app/src/play/kotlin/com/chmouel/liseur/tts/GeminiTtsClient.kt:249` | 10 命中 / 9 文件；SettingsScreen:490 / AboutScreen:224 显示 0.40.0（01-SPEC §3 U-1） |
| `BuildConfig.VERSION_CODE` | `.../ui/settings/AboutScreen.kt:225`、`.../ui/settings/SettingsScreen.kt:491`、`app/src/foss/kotlin/com/chmouel/liseur/insights/LocalCrashReport.kt:59` | 3 命中 / 3 文件 |

**弱相关（不进硬候选，留一行给管家去问）：** `fastlane/metadata/android/en-US/changelogs/144.txt` 的文件名按 `versionCode` 命名（`DEVELOPER.md:795` `<versionCode>.txt`，`.github/workflows/release.yml:87` `test -s .../changelogs/$version_code.txt`）——这是仓库内文件名约定，不属五类共享契约；若 Q1 不取 144 则要改名。

## 3 共享契约命中

五类逐类扫过，全 0 命中：

| 契约类型 | 命中位置 | 内容 |
|---|---|---|
| 数据库字段 | — | 无。`git diff --name-status be66a450 57a69bf5` 只 3 文件（.kts/.md/.txt），`git diff --name-only be66a450 57a69bf5 | grep -E '\.(kt|java|json|xml)$' | wc -l` → 0；无 schema / `@ColumnInfo` 改动 |
| 接口路由 | — | 无。无 .kt 改动，无 `LiseurSyncApi` / route 改动（`git diff --stat be66a450 57a69bf5` 的 3 文件无 API 面） |
| 序列化字段名 | — | 无。无 JSON / `@SerialName` / `@SerializedName` 改动 |
| 事件名 | — | 无。无 Intent action / 事件常量改动 |
| 技能或 preset 的输出格式 | — | 无。本仓库无 skill/preset 输出面；diff 无相关文件 |

逐类扫描：数据库字段 无 · 接口路由 无 · 序列化字段名 无 · 事件名 无 · 技能或 preset 的输出格式 无。

**不是五类共享契约、但必须守的 AGENTS.md / DEVELOPER.md 不变量（边界，不是命中项）**：版本号唯一来源 `app/build.gradle.kts:60-61`，`versionCode` 只能 == `fastlane/.../<versionCode>.txt` 的号（DEVELOPER.md:795），`versionCode`/`versionName` 只在 `chore: release vX.Y.Z` 提交改（DEVELOPER.md:2782-2784），merge 后 `docs/UPSTREAM_EDITS.md` 33 条逐条 re-check（AGENTS.md:189-190），`FORK(gjianbo/liseur)` 28 文件 / 81 行基线不丢。

## 4 结论

硬候选：4 条
契约命中：无
档位：P2

**依据**：§1 改动面 = `git rev-list --count be66a450..57a69bf5` = 1 的 release commit，`git diff --shortstat be66a450 57a69bf5` = 3 files changed, 39 insertions(+), 2 deletions(-)：1 个 `app/build.gradle.kts` 的 2 行版本号（1 文件 1 块冲突 60–70）+ 2 个新 release 文档（36 行 / 4,972 B + 1 行 / 375 B），0 个 .kt/.java/.json/.xml 文件。§3 五类共享契约逐类 0 命中 → 不按「命中任何一行，档位就是 P0，没有例外」判 P0；改动面是纯版本号 + 文档，判 P2。硬候选 = §2 表 4 行。01-SPEC §5 的 Q1–Q5 未决照旧，不改变本档位。

---

**复核命令（只读，本轮实际跑过）**：`git status --porcelain` → 6 个 untracked（.codex-attachments/、.dsh-vision-toolkit/、.pipeline/、docs/upstream-0.40.0/、docs/upstream-audiobook/、hack/reproducer/webdav-fixture.py）、无 tracked 改动；`git diff --name-only` → 空；`git log -1 --name-only` → 无路径（merge commit）；`git rev-parse HEAD` → 4e12123b68506a87a54545bdd49ff8c3f4538237；`git log -1 --format=%P` → 1b47570d3e85631962a511c797f1ce088d415ba0 be66a450c0d1bd906bcf667ed8fd04f19e0e9a46；`git rev-list --count c7f6026..HEAD` → 176；`git rev-parse --is-shallow-repository` → true；`git cat-file -t 57a69bf5` → fatal；`git ls-remote origin refs/tags/v0.40.0 refs/heads/main` → 57a69bf543fb932e39d13d490ac969bee99765ec（两行）；`git rev-parse origin/main` → be66a450…（陈旧）；`git rev-list --count origin/main..HEAD` → 65。probe（/tmp/liseur-upstream-probe）：`git rev-list --count be66a450..57a69bf5` → 1；`git rev-list --count c7f6026..57a69bf5` → 112；`git diff --stat be66a450 57a69bf5` → 3 files changed, 39 insertions(+), 2 deletions(-)；`git diff --numstat` → 2 2 / 36 0 / 1 0；`git merge-base refs/remotes/fork/main 57a69bf5` → be66a450；`git merge-tree --write-tree --name-only --messages refs/remotes/fork/main 57a69bf5` → exit 1、ac46b93…、app/build.gradle.kts、1 块（60/67/70 标记）；`git rev-list --count 57a69bf5..refs/remotes/fork/main` → 65。

**能力目录核对**：available_skills 里没有与「上游 release commit merge 影响面评估」精确匹配的 skill；无 MCP 代码库工具。全部事实用 git 只读命令（merge-tree、rev-list、diff、grep、show）与文件读取。
