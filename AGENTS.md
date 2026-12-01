# 小米外呼统计

## 项目定位

原生 Android 通话统计 App，读取本地 Call Log，支持日、周、月汇总及周/月按天明细。

## 如何运行

- 使用 JDK 17、Android SDK API 34；Gradle 通过仓库自带 wrapper（8.4）或本地 `tools/gradle-8.4`（`tools/` 不提交到远端）。
- 构建 Debug APK：`gradlew.bat :app:assembleDebug`。
- 单元测试：`gradlew.bat :app:testDebugUnitTest`；静态检查：`gradlew.bat :app:lintDebug :app:ktlintCheck`。
- APK 输出在 `app/build/outputs/apk/debug/app-debug.apk`。
- Windows 路径含中文时，测试 worker 可能报 `ClassNotFoundException`，先用 `subst X: <仓库盘符>` 映射再用 `X:\call-pulse` 执行。
- CI：`.workflow/android-ci.yml`（Gitee Go，需在仓库流水线页启用）与 `.github/workflows/android-ci.yml`（GitHub 镜像）；两者都跑单测 + lint + assembleDebug。
- 依赖版本统一在 `gradle/libs.versions.toml`；Release 已开启 R8 与资源压缩，规则在 `app/proguard-rules.pro`。
- 真机回归清单：`docs/manual-test-checklist.md`。

## 技术栈

- Kotlin + Android Views/XML + ViewBinding
- AndroidX、Material 3、ConstraintLayout
- 最低 Android API 26，目标 API 34

## 目录与约定

架构为 MVVM 分层，依赖只能 `ui → data/domain`，`domain` 不依赖 Android。详见 `docs/architecture.md`。

- 页面入口（只做渲染/权限/通知）：`app/src/main/java/com/example/callcounter/MainActivity.kt`
- 状态与事件：`ui/main/MainViewModel.kt`、`MainUiState.kt`、`MainUiEvent.kt`
- 统计口径与纯函数：`domain/CallLogRules.kt`、`domain/CallLogProcessor.kt`、`domain/StatsPeriods.kt`
- 通话查询：`data/source/CallLogSource.kt`；统计聚合：`data/repo/StatsRepository.kt`
- 设置抽象：`data/prefs/SettingsStore.kt`（`util/PrefsHelper.kt` 仅作存储实现）
- 依赖装配：`di/AppContainer.kt` + `CallPulseApp.kt`
- 飞书上报功能：`work/ReportWorker.kt`（WorkManager 任务）、`receiver/`（开机/闹钟重排）、`net/ReportClient.kt`；服务端为 `server/`（FastAPI）。
- 团队上报服务端骨架：`server/team-upload/`（Flask + SQLite，独立要求与测试，与飞书服务互不依赖）。
- 统计模型：`data/model/`；单元测试：`app/src/test/java/com/example/callcounter/`
- 布局与字符串资源：`app/src/main/res/`
- 版本号只在根目录 `gradle.properties` 的 `app.versionCode` 和 `app.versionName` 中维护。
- Release 签名密码只通过环境变量提供，不得写入 Gradle 文件或提交到远端。
- 统一签名密钥（严禁重新生成新密钥）：主密钥与备份位于 `~/.callpulse/release-callpulse.keystore`（与 `app/keystore/release.keystore` 为同一份文件，SHA-256 指纹前缀 `a694d9a6`）；口令通过用户级环境变量 `RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD` 提供（缺省时可用 `scripts/set-release-env.ps1` 配置）。`app/build.gradle.kts` 与 `scripts/release.ps1` 会按 `RELEASE_KEYSTORE_PATH` → `app/keystore/release.keystore` → `~/.callpulse/release-callpulse.keystore` 自动查找；当本机环境变量完整时，`debug` 与 `release` 构建自动复用同一套签名，方便直接覆盖安装。
- 新版本安装包作为 Gitee Release asset 上传，不提交 APK 到源码仓库；发布前必须同步递增版本号并构建签名 Release APK。
- 自动发版入口：`scripts/release.ps1`；要求显式传入 `-VersionName` 和 `-VersionCode`，并使用 `GITEE_TOKEN` 与 Release 签名环境变量。
- 统计必须沿用短号过滤和去重配置；周从周一开始，月从当月 1 日开始。
- 禁止在 Activity/布局层计算统计；改口径必须同步更新 `CallLogProcessorTest`、`StatsPeriodsTest` 和 `docs/architecture.md`。

## 当前状态与下一步

- 当前版本：`1.3.0`，`versionCode=4`。
- 已实现日/周/月切换、周/月按天明细、每日目标和通话记录权限处理。
- 已完成 MVVM 分层重构：ViewModel + Repository + 纯领域逻辑 + 手写依赖容器，JVM 单元测试覆盖过滤、去重、周期边界与状态事件。
- 已补齐 Android 13+ 通知权限、永久拒绝权限后的系统设置引导，以及 lint/ktlint 与 R8 Release 构建。
- 已实现可选的每日 18:30 飞书自动上报：支持“App → 群机器人 webhook → 自建机器人事件订阅”和“App → 服务器 API”两种方式；服务端按“人员 + 日期”写入月度日报，并自动发现每月新文档。
- 构建验证：`assembleDebug`、`assembleRelease`（R8）、`testDebugUnitTest`、`lintDebug`、`ktlintCheck` 均通过。
- 自动化部署与飞书权限步骤见 `docs/feishu-automation.md`；团队上报方案调研见 `docs/team-upload/`。
- 后续可选：桌面 Widget、CSV/Excel 导出、自定义黑名单。
