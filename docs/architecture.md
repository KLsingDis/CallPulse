# 架构说明（MVVM 分层）

> 目标：功能行为不变的前提下，把「Activity 里写全部逻辑」拆成可测试、可替换的层次。
> 适用版本：1.2.x 及之后。

## 1. 分层与依赖规则

```
┌──────────────────────────────────────────────┐
│ Activity / XML（ui、res）                     │  只做渲染、权限、通知、导航
└───────────────┬──────────────────────────────┘
                │ StateFlow<MainUiState> / 事件 / 用户操作
┌───────────────▼──────────────────────────────┐
│ MainViewModel（ui/main）                      │  状态编排、输入校验、一次性事件
└───────────────┬──────────────────────────────┘
                │ suspend loadReport(mode, rules)
┌───────────────▼──────────────────────────────┐
│ Repository（data/repo）                       │  周期起点、线程切换、组装结果
└───────┬───────────────────────┬──────────────┘
        │                       │
┌───────▼────────────┐  ┌───────▼──────────────┐
│ CallLogSource      │  │ Domain（纯函数）      │
│ data/source        │  │ 过滤 / 去重 / 聚合    │
└────────────────────┘  └──────────────────────┘
```

依赖方向只能自上而下：

- `ui` → `data`、`domain`
- `data` → `domain`、`data/model`
- `domain` 不依赖 Android、不依赖存储（JVM 单测直接覆盖）
- `data/source` 是唯一接触 `ContentResolver` 的地方

## 2. 目录

```text
app/src/main/java/com/example/callcounter/
├── CallPulseApp.kt              # Application，持有 AppContainer
├── MainActivity.kt              # 视图层：渲染 state、权限、通知、更新检查、角色电话量卡片
├── SetupGuideActivity.kt        # 安装/更新引导：手机号绑定 + 权限检查
├── ScopeVolumeActivity.kt       # 二级页：门店 / 小组电话量与阿姨分享量成员明细
├── di/AppContainer.kt           # 手写依赖容器（无 DI 框架）
├── domain/
│   ├── AppUpdatePolicy.kt       # 服务端驱动更新决策（NONE / OPTIONAL / FORCE）
│   ├── CallLogRules.kt          # 统计口径：去重窗口、短号开关与阈值
│   ├── CallLogProcessor.kt      # 纯函数：过滤 → 排序 → 去重 → 汇总/按天
│   ├── ReportConfig.kt          # 手机号/上报配置校验辅助
│   ├── ReportSlots.kt           # 上报时隙解析（默认 11:00,15:00,18:00）
│   ├── ScopeVolumePolicy.kt     # 角色电话量卡片模式 / 服务端 notice_code 映射
│   ├── SetupGuidePolicy.kt      # 首次安装/更新引导分流 + 手机号校验
│   ├── TodayOnlyPolicy.kt       # 仅今日上传判定 + 今日缺失节点自愈
│   ├── StatsPeriods.kt          # 周从周一、月从 1 日
│   └── StatsViewMode.kt         # DAY / WEEK / MONTH
├── data/
│   ├── model/                   # UI 与领域共享的不可变数据（含 ScopeOverview）
│   ├── prefs/SettingsStore.kt   # 设置抽象 + SharedPreferences 实现
│   ├── repo/StatsRepository.kt  # 统计仓库接口与默认实现
│   ├── repo/ScopeOverviewRepository.kt # 角色概览今日缓存 + 设备态 /overview
│   └── source/CallLogSource.kt  # CallLog Provider 查询
├── net/ReportClient.kt          # SaaS bind / 配置刷新 / 今日上报 / 角色概览 / 旧版兼容客户端
├── work/                        # ReportScheduler（WorkManager+闹钟）、ReportWorker（今日上报）
├── receiver/                    # 开机/时间变更/闹钟广播接收器
├── ui/main/
│   ├── MainUiState.kt           # 单一状态源
│   ├── MainUiEvent.kt           # 通知达成、设置已保存
│   └── MainViewModel.kt         # 状态编排 + Factory
└── util/
    ├── NotificationHelper.kt
    └── PrefsHelper.kt           # 仅作为 SettingsStore 与上报配置的存储实现
```

## 3. 状态与事件

- 所有可渲染数据放在 `MainUiState`，由 `StateFlow` 暴露；旋转屏幕不会丢。
- 一次性行为（目标达成通知、应用内礼花庆祝浮层、Toast）走 `Channel` + `MainUiEvent`，避免重放。
- Activity 用 `repeatOnLifecycle(STARTED)` 收集，后台时自动停止。
- 切周期/刷新会取消上一次 `refreshJob`，慢查询不会覆盖新结果。

## 4. 统计口径（不可随意改）

| 规则 | 位置 | 说明 |
| --- | --- | --- |
| 只统计呼入/呼出 | `CallLogProcessor` | 未接、拒接、语音信箱等类型排除 |
| 短号过滤 | `CallLogRules.filterShortNumbers` | 号码数字位数 `< 7` 视为短号 |
| 去重 | `CallLogProcessor` | 键为 `type_number`，窗口内（默认 5 分钟）只计一次 |
| 周起点 | `StatsPeriods` | 周一 |
| 月起点 | `StatsPeriods` | 当月 1 日 |
| 明细补零 | `CallLogProcessor.buildDaily` | 周期内没有通话的日期也输出一行 |
| 时区 | `DefaultStatsRepository` | 以设备本地时区分日 |

修改口径必须同时更新 `CallLogProcessorTest`、`StatsPeriodsTest` 与本文档。

> 角色电话量与阿姨分享量卡片（2026-12-19）只读服务端 `GET /api/v1/callpulse/overview` 的聚合结果，不在 APK 本地重算；门店 / 小组范围、`call_pulse_outgoing` 跨时隙 max 与 `wechat_share_reports` 归人口径以 SaaS 为准（见 `docs/spec.md` 第 7 节）。本机 Hero 与周/月统计口径不变。

## 5. 测试策略

| 层 | 方式 | 位置 |
| --- | --- | --- |
| 领域逻辑 | 纯 JVM 单测，无 Android 依赖 | `app/src/test/.../domain` |
| Repository | 注入假 `CallLogSource` + 固定 `Clock` + 测试调度器 | `.../data/repo` |
| ViewModel | 假 Repository / 假 SettingsStore + `Dispatchers.setMain` | `.../ui/main` |
| 上报配置/时隙 | 纯 JVM 单测 | `ReportConfigTest.kt`、`ReportSlotsTest.kt` |
| 引导策略/仅今日策略 | 纯 JVM 单测 | `SetupGuidePolicyTest.kt`、`TodayOnlyPolicyTest.kt` |
| 网络解析 | JVM 单测（JSON 解析） | `ReportClientTest.kt` |
| UI | 人工验收（权限、旋转、深浅色、中英文、引导/更新流程） | 真机 |

执行：

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:ktlintCheck :app:lintDebug
```

> Windows 下如果工程路径包含中文，Gradle 8.4 的测试 worker 可能报 `ClassNotFoundException`；
> 用 `subst X: <仓库所在盘>` 映射成纯 ASCII 路径后再执行即可（CI 的 Linux 环境不受影响）。

## 6. 扩展指引

- **新增统计字段**（如通话时长/接通数）：先改 `CallStats` → `CallLogProcessor` → 加单测 → 最后改 UI，禁止在 Activity 里计算。
- **新数据来源**（Room、服务端）：实现 `StatsRepository`，在 `AppContainer` 替换即可，ViewModel 与 UI 不动。
- **新增页面**：沿用 `ui/<feature>` + `MainViewModel` 的 State/Event 模式；跨页面共享逻辑放 `domain`，不要互相引用 ViewModel。
- **修改上报/绑定流程**：手机号校验与账号绑定在 `SetupGuideActivity.kt` + `net/ReportClient.bind()`；引导触发策略在 `domain/SetupGuidePolicy.kt`；仅今日判定/自愈在 `domain/TodayOnlyPolicy.kt`；时隙解析在 `domain/ReportSlots.kt`；调度与执行在 `work/`、`receiver/`；数据写入配单 SaaS（`aunties-ordering-saas-wt-license` 的 `/api/v1/callpulse/*`）。旧版 Feishu 服务仍在 `server/`，仅作历史兼容；`archive/` 下内容不要照搬。
- **测试**：Android 单测 `gradlew.bat :app:testDebugUnitTest`；旧版服务端在 `server/` 下 `python -m unittest discover -s tests -t . -v`；配单 SaaS 测试在 `E:\代码块\阿姨匹配\aunties-ordering-saas-wt-license` 下 `python -m pytest tests/test_callpulse_integration.py tests/test_activity_report.py -q`。
- **构建注入**：`SAAS_BASE_URL` / `SAAS_API_KEY` 从环境变量或 Gradle 属性注入 `BuildConfig`；禁止写入仓库。

## 7. 权限与通知

权限是 Android 平台关注点，全部留在 `MainActivity`；ViewModel 不接受也不返回权限状态。

| 权限 | 请求时机 | 拒绝后的处理 |
| --- | --- | --- |
| `READ_CALL_LOG` | 首次引导后、进入应用时 | 先弹说明二次请求；永久拒绝时跳转应用详情设置页 |
| `POST_NOTIFICATIONS`（API 33+） | 通话记录权限授予后，仅请求一次；设置引导可选区可再次授权/去设置 | 不阻塞统计；达到目标时弹「去设置」跳转通知设置 |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 设置引导可选区按需申请 | 未允许时提示并回退到电池优化列表/厂商省电页；不影响必需步骤 |
| 国内 ROM 自启动/后台运行 | 设置引导按厂商显示路径并跳转（`DeviceSettingsHelper`） | 无法读取状态时明确提示需手动确认；页面不存在时回退应用详情 |

- 是否请求过记录在 `SettingsStore.callLogPermissionAsked` / `notificationPermissionAsked`，避免每次启动重复弹窗。
- 通知发送失败（系统级关闭）时 `NotificationHelper.sendTargetReachedNotification` 返回 `false`，由 Activity 引导用户。
- 目标达成事件由 ViewModel 通过 `MainUiEvent.TargetReached` 发出，每天只发一次（`remindedToday`）。

## 8. 工程设施

| 项 | 位置 | 说明 |
| --- | --- | --- |
| 依赖版本 | `gradle/libs.versions.toml` | 新增依赖先登记版本目录 |
| 代码风格 | `:app:ktlintCheck` | ktlint 11.6.1，CI 与本地同一套规则 |
| 静态检查 | `:app:lintDebug` | lint 错误会阻断 CI |
| Release 构建 | `app/proguard-rules.pro` | 已开启 R8 + 资源压缩，保留行号 |
| CI | `.workflow/android-ci.yml`、`.github/workflows/android-ci.yml` | Gitee Go 与 GitHub Actions 二选一或同时使用 |
| 真机回归 | `docs/manual-test-checklist.md` | 权限、旋转、深浅色、中英文、Release 包 |

## 9. 当前取舍

- 使用手写 `AppContainer` 而非 Hilt：依赖只有一个仓库和一个设置存储，引入 DI 框架收益不足。
- 未引入 Room/协程 Flow 数据流：CallLog 是系统只读数据，每次刷新重新查询即可，避免缓存一致性问题。
- 领域模型仍放在 `data/model`，避免一次性大迁移；因此 `domain/CallLogProcessor.kt` 目前会引用 `data/model` 下的不可变模型，这是已知的过渡形态；后续新增纯领域模型可放到 `domain/model`。
- 早期 `team-upload` 服务端与 UI 原型已冻结在 `archive/`，不参与构建与测试。
