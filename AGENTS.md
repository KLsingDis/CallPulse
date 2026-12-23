# AGENTS.md

## Project Overview

小米外呼统计（CallPulse）：原生 Android 通话统计 App，读取本地 Call Log，支持日、周、月汇总及周/月按天明细，并可选地把当日通话统计上报到服务器。

- 谁在用：门店一线人员按天看自己的外呼量；主管/总部通过配单 SaaS「运营概览 → 今日数据」或飞书月度文档看汇总。
- 交付形态：用户只输入工作手机号绑定系统账号，不再配置服务器/令牌/时隙；`SAAS_BASE_URL` 与 `device_token（绑定接口下发）` 通过构建期环境变量注入 BuildConfig，APK 不内置密钥。
- 当前状态：版本以根目录 `gradle.properties` 为准（当前 2.1.1 / 16）；已实现工作手机号 + 密码绑定下发设备令牌、每日 11:00/15:00/18:00 仅今日上传、WorkManager 主引擎 + 精确闹钟加速 + 安装/更新引导；**店长（本店）/ 主管（自己+直属小组）绑定后首页展示今日电话量与阿姨分享量汇总卡片 + 成员明细二级页（2026-12-19，设备态 `/api/v1/callpulse/overview`）**；主页面 M3E 风格化（含每日目标进度/编辑与目标达成通知 + 礼花庆祝浮层）；引导页权限与自动化支持国内主流 ROM（小米/红米、华为、荣耀、OPPO/一加/realme、vivo/iQOO、魅族、三星）的自启动/省电页跳转与回退；周/月本机统计改为二级入口；旧版飞书模式保留兼容。
- 本期不做：桌面 Widget、CSV/Excel 导出、自定义黑名单、权限与旋转的 instrumented UI 测试（见 `docs/prd.md` 第 5 节）。
- 需求与范围见 `docs/prd.md`，实现细节见 `docs/spec.md`，架构规则见 `docs/architecture.md`。

## Stack

- Kotlin 1.9.20 + Android Views/XML + ViewBinding；AGP 8.1.4，compileSdk 34 / targetSdk 34 / minSdk 26，Java 17。
- AndroidX + Material 1.11.0 + ConstraintLayout 2.1.4 + WorkManager 2.9.0；JVM 单测 JUnit 4.13.2 + coroutines-test 1.7.3。
- 唯一在用的服务端：`server/`（FastAPI 0.115.6 + SQLite + 飞书同步，Python 依赖见 `server/requirements.txt`）。
- 依赖版本统一登记在 `gradle/libs.versions.toml`，不要在模块里写死版本。
- 不引入：DI 框架（用手写 `AppContainer`）、Room/Flow 数据流（CallLog 是系统只读数据，每次刷新重查）——理由见 `docs/decisions/0002-手写依赖容器不引入DI框架.md`。

## Commands

| 目的 | 命令 |
|---|---|
| 构建 Debug APK | `.\gradlew.bat :app:assembleDebug`（产物 `app/build/outputs/apk/debug/app-debug.apk`） |
| 跑全部单测 | `.\gradlew.bat :app:testDebugUnitTest`（报告 `app/build/reports/tests/testDebugUnitTest/index.html`） |
| 只跑一个测试类 | `.\gradlew.bat :app:testDebugUnitTest --tests "com.example.callcounter.domain.CallLogProcessorTest"` |
| 静态检查 | `.\gradlew.bat :app:ktlintCheck :app:lintDebug` |
| 构建签名 Release | `.\gradlew.bat :app:assembleRelease`（需 `SAAS_BASE_URL` 与 `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD`） |
| 一键发版 | `.\scripts\release.ps1 -VersionName <x.y.z> -VersionCode <n> -ReleaseNotes "<说明>"` |
| 配置签名环境变量 | `.\scripts\set-release-env.ps1` |
| 服务端测试 | `cd server; python -m unittest discover -s tests -t . -v` |
| 服务端运维 CLI | `cd server; python -m app.cli`（discover / inspect / sync） |

- 可用本地 Gradle 兜底：`.\tools\gradle-8.4\bin\gradle.bat :app:assembleDebug`（`tools/` 不入库）。
- Windows 路径含中文时，Gradle 8.4 测试 worker 可能报 `ClassNotFoundException`：先用 `subst X: "E:\代码块"` 映射，再从 `X:\call-pulse` 执行；不要为此改代码。
- CI：`.workflow/android-ci.yml`（Gitee Go）、`.github/workflows/android-ci.yml`（GitHub 安卓）、`.github/workflows/server-ci.yml`（服务端）。

## Repo Map

```
app/src/main/java/com/example/callcounter/
├── CallPulseApp.kt / MainActivity.kt   # Application + 今日外呼/上报状态主页面
├── LocalStatsActivity.kt               # 二级本机统计（周/月 + 按天明细）
├── SetupGuideActivity.kt               # 安装/更新引导：手机号绑定 + 权限检查
├── di/AppContainer.kt                  # 手写依赖容器
├── domain/                             # 纯逻辑：AppUpdatePolicy、CallLogRules、CallLogProcessor、StatsPeriods、ReportSlots、ReportConfig、SetupGuidePolicy、TodayOnlyPolicy
├── data/                               # model/、prefs/、repo/、source/（CallLog 查询）
├── net/ReportClient.kt                 # SaaS /api/v1/callpulse/bind 与 reports
├── work/、receiver/                    # ReportScheduler（WorkManager+闹钟）、ReportWorker（仅今日）、接收器
├── ui/main/                            # MainUiState / MainUiEvent / MainViewModel
└── util/                               # NotificationHelper、PrefsHelper（仅存储实现）
app/src/test/java/com/example/callcounter/   # JVM 单测（domain / data / ui / net）
server/                                 # FastAPI + SQLite + 飞书同步（app/、tests/）
scripts/                                # release.ps1、set-release-env.ps1
docs/                                   # 需求、规格、架构、飞书自动化、真机清单、图标概念
archive/                                # 已冻结的早期方案与设计原型，见 Guardrails
```

## Conventions

- 架构为 MVVM 分层，依赖方向只能 `ui → data/domain`，`domain` 不依赖 Android；详见 `docs/architecture.md`。
- 禁止在 Activity/布局层计算统计；统计口径只改 `domain/`。
- 改统计口径必须同步更新 `CallLogProcessorTest`、`StatsPeriodsTest` 和 `docs/architecture.md`。
- 手机号校验统一走 `domain/PhoneNumber`；仅今日上传判定统一走 `domain/TodayOnlyPolicy`；不要在 Activity/Worker 里重复实现。
- 所有可渲染数据放 `MainUiState`（`StateFlow`），一次性行为走 `Channel` + `MainUiEvent`。
- 新增依赖先在 `gradle/libs.versions.toml` 登记；新数据源实现 `StatsRepository` 并在 `AppContainer` 替换。
- 版本号只在根目录 `gradle.properties` 的 `app.versionCode` / `app.versionName` 维护。
- 文案放 `res/values`（中文默认）与 `res/values-en`；不要硬编码字符串。

## Guardrails

- 签名密钥严禁重新生成：主密钥与备份在 `~/.callpulse/release-callpulse.keystore`（与 `app/keystore/release.keystore` 同一份，SHA-256 指纹前缀 `a694d9a6`）；口令只走环境变量 `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD`（查找顺序 `RELEASE_KEYSTORE_PATH` → `app/keystore/release.keystore` → `~/.callpulse/...`）。
- 不得把口令、令牌、keystore 写入 Gradle 文件或提交到远端；`PrefsHelper` 不内置任何服务器地址与令牌。
- 不把 APK 提交到源码仓库；新版本作为 Gitee Release asset 上传，发布前必须递增版本号。
- 飞书 app secret 不得嵌入 APK；服务端凭证只放 `server/.env`（不入库）。
- `archive/` 是冻结的早期方案，不是当前实现依据，不要在其中开发；其中 `team-upload-server` 不可运行。
- 不要修改 `app/build/`、`.gradle/` 等构建产物；不要为绕过中文路径问题改代码，用 `subst` 映射盘符。

## Done When

- [ ] `.\gradlew.bat :app:testDebugUnitTest` 通过
- [ ] `.\gradlew.bat :app:ktlintCheck :app:lintDebug` 无错误
- [ ] `.\gradlew.bat :app:assembleDebug` 产出 `app-debug.apk`
- [ ] 改了统计口径：`CallLogProcessorTest` / `StatsPeriodsTest` 已补用例
- [ ] 改了权限、旋转、深浅色、中英文：按 `docs/manual-test-checklist.md` 在真机走一遍
- [ ] 改了上报链路：服务端用例通过，并在真机完成一次实际上报
- [ ] 文档与实现一致：`docs/spec.md` 的字段/接口、`docs/prd.md` 的范围、本文件的 Repo Map 均已同步

## Docs

| 文件 | 内容 |
|---|---|
| `docs/prd.md` | 做什么、为什么、范围与指标口径 |
| `docs/spec.md` | 数据模型、设置字段、接口、状态机、权限、验证命令 |
| `docs/tasks.md` | 下一步任务与验收判据 |
| `docs/decisions/` | 关键决策记录（ADR） |
| `docs/architecture.md` | MVVM 分层、统计口径表、测试策略、扩展指引 |
| `docs/feishu-automation.md` | 飞书侧自动化部署与权限步骤 |
| `docs/manual-test-checklist.md` | 真机回归清单 |
| `docs/DESIGN.md` | 界面与视觉设计说明 |