# OpenCode 交接提示词：按 home.html 重做通话统计 App 界面

> **已归档**：本文件属于早期 UI 重绘阶段，路径与项目状态已过期，仅作历史参考；当前规范见 `docs/DESIGN.md`。
>
> 使用方式：把本文件整段内容交给 OpenCode（或让它先读本文件）。本提示词只定义「做什么、以什么为准、不能动什么、怎么验收」，不替代代码实现。

## 1. 你的角色与任务

你是一名 Android 工程师。现有一个 Kotlin 通话统计 App，业务逻辑已经可用，现在需要**只重做界面层（XML 布局 + 颜色/字体/图标资源）**，使首屏视觉与信息层级对齐设计稿 `home.html`。

- 设计稿（历史归档）：`archive/redesign/.stitch/designs/home.html`
- 当前项目根目录：`E:\代码块\call-pulse`
- 本次范围：**View 层与资源层**；数据、统计口径、上报、权限、后台任务一律不改。

## 2. 项目现状（已核实，直接采用，不要重新调研）

### 技术栈
- Kotlin + Android Views / XML + ViewBinding（`buildFeatures.viewBinding = true`）。
- 依赖：appcompat、material、constraintlayout、activity-ktx、lifecycle runtime/viewmodel、work-runtime。**不要引入 Jetpack Compose**。
- `compileSdk = 34`，`minSdk = 26`，`targetSdk = 34`，JVM 17。
- 包名 / applicationId：`com.example.callcounter`，namespace 同名。

### 分层与关键文件
- 入口：`app/src/main/java/com/example/callcounter/MainActivity.kt`（纯视图层：操作转 ViewModel 调用、state 映射控件、权限与通知）。
- 状态：`ui/main/MainUiState.kt`、`ui/main/MainViewModel.kt`、`ui/main/MainUiEvent.kt`。
- 数据：`data/model/`、`data/repo/StatsRepository.kt`、`data/source/CallLogSource.kt`、`data/prefs/SettingsStore.kt`。
- 规则/周期：`domain/CallLogRules.kt`、`domain/StatsPeriods.kt`、`domain/StatsViewMode.kt`。
- 上报：`net/ReportClient.kt`、`work/ReportScheduler.kt`、`work/ReportWorker.kt`、`receiver/`。
- 资源：`res/layout/activity_main.xml`、`res/values/colors.xml`、`values/strings.xml`、`values-night/colors.xml`、`res/drawable/ic_*.xml`、`res/menu/menu_main.xml`。

### 现有 ViewModel 状态（渲染只消费这些字段，不要新增数据源）
```
MainUiState(
  mode: StatsViewMode,          // DAY / WEEK / MONTH
  loading: Boolean,
  summary: CallStats,           // total / incoming / outgoing
  daily: List<CallDayStats>,    // date / total / incoming / outgoing
  settings: UserSettings,        // targetCount / dedupMinutes / filterShortNumbers
  progressPercent: Int,
  updatedDate: String
)
```
事件：`MainUiEvent.TargetReached(total)`、`MainUiEvent.SettingsSaved`。

### 现有布局绑定 ID（改造时优先保留这些 id，避免改断 Activity 绑定）
- 周期切换：`viewModeGroup`、`btnDayView`、`btnWeekView`、`btnMonthView`
- 总量卡：`tvPeriodTitle`、`tvTotalCount`、`progressTarget`、`tvTargetInfo`
- 来去电卡：`tvIncomingCount`、`tvOutgoingCount`、`cardIncoming`、`cardOutgoing`
- 设置卡：`cardSettings`、`etTarget`、`etDedup`、`switchFilterShort`、`btnSave`
- 上报卡：`cardUpload`、`switchUpload`、`switchUseBot`、`etPersonName`、`etServerUrl`、`etReportToken`、`etBotWebhook`、`btnUploadNow`、`tvUploadStatus`
- 其他：`btnRefresh`、`tvStatus`、`layoutPeriodDetails`、`periodDetailsRows`、`scrollView`、`toolbar`

## 3. 设计基准（对齐 home.html）

先在浏览器或文本编辑器通读 `home.html`，以下是从其中抽取的规格。

### 3.1 配色（写入 `colors.xml`，夜间色在 `values-night/colors.xml` 同步适配）
| 语义 | 色值 | 用途 |
|---|---|---|
| primary | `#00685F` | 主色：选中态、主按钮、主数字强调 |
| primary_container | `#008378` | 主色容器、渐变中段 |
| on_primary | `#FFFFFF` | 主色上的文字/图标 |
| secondary | `#9D4300` | 去电强调色 |
| secondary_container | `#FD761A` | 去电浅底/渐变 |
| surface | `#FAF8FF` | 页面背景 |
| surface_container_lowest | `#FFFFFF` | 卡片底 |
| surface_container_low | `#F2F3FF` | 浅底、表头行 |
| surface_container | `#EAEDFF` | 切换条底 |
| surface_container_high | `#E2E7FF` | 次按钮底 |
| on_surface | `#131B2E` | 主文字 |
| on_surface_variant | `#3D4947` | 次要文字 |
| incoming_color | `#00685F` | 来电图标/数字 |
| outgoing_color | `#9D4300` | 去电图标/数字 |

### 3.2 页面结构（自上而下，与 home.html 一一对应）
1. **顶栏**：左侧应用名「今日通话统计」，右侧帮助图标 + 头像圆钮（仅视觉占位）。
2. **周期切换条**：日 / 周 / 月 圆角分段控件；右侧一个浅色小胶囊显示「更新于 HH:mm」。
3. **总量主卡**：
   - 上行：周期标题（今日/本周/本月总通话），右侧目标达成百分比小字。
   - 大数字：当前周期总通话量，后接「/ 目标 次」。
   - 一条细进度条（日视图显示；周/月视图隐藏，沿用现有逻辑）。
   - 卡内下方左右两格：来电（左下箭头图标）、去电（右上箭头图标），各显示标签 + 次数；**去掉占比徽章**。
4. **刷新操作**：主色实心按钮「刷新统计数据」；下方一行小字「数据来源：Android 本地通话记录」。
5. **通话明细卡**：表头 日期 / 总计 / 来电 / 去电；逐行数据；底部高亮「周期累计」行。日期列固定宽度、文本不换行，其余列居中。
6. **工作量上报卡**：标题「自动上报到飞书」+ 状态描述；开关；上次上报状态；主按钮「立即上报」；保留服务器 / 机器人两种配置输入区（现有逻辑不变）。
7. **统计设置卡**：过滤短号开关、去重时间步进器、今日目标（数字输入 + 步进）、保存按钮。
8. **底部导航**：视觉对齐 home.html（概览 / 通话记录 / 指标分析 / 我的）；未实现的项先做不可点占位，不要跳页面。

### 3.3 按钮层级
- **主行动**：实心主色、圆角 16–20dp（如主按钮、上报按钮）。
- **次行动**：浅灰底 / 描边按钮（如刷新记录）。
- **弱操作**：开关、加减步进器、保存按钮。
- 所有按钮保留现有 `onClick` 绑定；样式只改外观，不改回调。

## 4. 必须保持不变（禁止改动）

- 统计口径：周从周一开始、月从当月 1 日开始（`StatsPeriods`）；短号 <7 位过滤；同「类型+号码」在去重窗口内只计一次（`CallLogRules`）。
- 上报逻辑：默认关闭；定时 18:30；只发送姓名、日期、去电数量；服务器 / 机器人两种模式；失败重试队列、精确闹钟引导（`work/`、`net/`、`receiver/`）。
- 权限流程：通话记录权限、通知权限、引导弹窗、Onboarding 流程（`MainActivity` 中对应逻辑）。
- ViewModel / Repository / Processor 的数据处理与状态推导；UI 层只做绑定和展示。
- 现有字符串键名：新增文案先补 `values/strings.xml`，并同步 `values-en/strings.xml`；不要在代码里硬编码中文。

## 5. 改造要求

1. 重写 `activity_main.xml`：按 3.2 的顺序组织卡片，使用 Material 3 组件（`MaterialCardView`、`MaterialButtonToggleGroup`、`MaterialSwitch`、`TextInputLayout` 等），间距遵循 16dp 外边距、12–16dp 卡片内边距。
2. 更新 `colors.xml` 与 `values-night/colors.xml` 为 3.1 色板；文字颜色引用语义色，不要写死 hex。
3. 图标复用 `res/drawable/ic_*.xml`；缺的图标（如上报 send、明细 calendar）先复用现有近似图标或补 vector，不要引外网图片。
4. 目标次数输入沿用数字键盘；输入与步进器改动仍走 `saveSettings(...)` 既有校验（非法值回退默认值，范围钳制）。
5. 明细行继续用代码动态填充 `periodDetailsRows`；表头与合计行用 XML 静态布局。
6. 适配 360–412dp 宽度；卡片不被拉伸，长日期不换行、不溢出。

## 6. 验收标准

- `./gradlew assembleDebug` 编译通过，无 lint 报错（既有 warning 不新增）。
- 安装到设备/模拟器：
  - 日/周/月切换正确联动总量、来去电、明细表；
  - 日视图显示目标进度条与目标信息，周/月隐藏；
  - 刷新、立即上报、保存设置的现有回调正常触发；
  - 颜色、卡片圆角、间距、按钮层级与 `home.html` 一致；
  - 夜间模式下文字与卡片对比度可读。
- 不破坏：权限申请、定时上报、目标达成通知、设置持久化。

## 7. 禁止事项

- 不引入 Compose、不新增第三方 UI 库、不联网拉取设计资源。
- 不改 `domain/`、`data/`、`net/`、`work/`、`receiver/` 下的业务逻辑。
- 不在仓库源码或资源里写入任何接口密钥、webhook、令牌。
- 不把示例演示数据写死进界面；所有展示值来自 ViewModel state。
- 不删除既有字符串、菜单、drawable，避免断引用。

## 8. 交付物清单

- 更新后的 `activity_main.xml`（及必要的 item/row 布局，如拆分明细行布局）。
- `colors.xml`、`values-night/colors.xml`、`strings.xml`、`values-en/strings.xml` 的增量补充。
- 必要时新增/调整 `drawable` vector。
- 若界面需要新增 ViewModel 派生字段（仅展示用，如达成率文案），先在 `MainUiState` 说明用途，再在 Activity 绑定，不要绕过分层。
