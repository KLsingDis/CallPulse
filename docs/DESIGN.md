# CallPulse 设计标准（DESIGN.md）

> 本文件是本项目 UI 的唯一视觉基准。后续开发、改稿、新增页面都以此为准；与旧文档冲突时，以本文件为准。
>
> - 设计基准稿：`archive/redesign/.stitch/designs/home.html`（归档原型）
> - 已实现资源：`app/src/main/res/values/colors.xml`、`values-night/colors.xml`、`values/themes.xml`、`res/drawable/`
> - 适用范围：Android 单页 Views/XML + Material 3；HTML 原型（`archive/redesign/`）仅作历史预览参考。
> - 不约束：业务口径、数据层、上报逻辑、权限策略（见 `docs/architecture.md`）。

## 1. 设计原则

1. **任务优先**：首屏 3 秒内回答「今天多少、传了没、下次几点」。
2. **状态可见**：所有异步动作（刷新、上报、保存）都有明确状态，不静默失败。
3. **层级克制**：用字号、字重、留白和 1px 分隔线建立层级，不靠重阴影和大圆角堆装饰。
4. **复用优先**：颜色、字号、间距、圆角必须走资源令牌；禁止在布局或代码里写死色值/尺寸。
5. **可回归**：改动只动视图层；既有控件 id、回调、业务口径不得破坏。

## 2. 色彩令牌

### 2.1 品牌与功能色

| 令牌 | 白天 | 夜间 | 用途 |
| --- | --- | --- | --- |
| `primary` | `#00685F` | `#6BD8CB` | 主按钮、选中态、主指标强调 |
| `on_primary` | `#FFFFFF` | `#003731` | 主色上的文字/图标 |
| `primary_container` | `#008378` | `#005049` | 渐变中段、容器底色 |
| `on_primary_container` | `#F4FFFC` | `#89F5E7` | 容器上的文字 |
| `secondary` | `#9D4300` | `#FFB690` | 去电/辅助强调 |
| `on_secondary` | `#FFFFFF` | `#542100` | 辅助色上的文字 |
| `secondary_container` | `#FD761A` | `#783200` | 辅助容器底色 |
| `on_secondary_container` | `#5C2400` | `#FFDBCA` | 辅助容器文字 |
| `error` | `#BA1A1A` | `#FFB4AB` | 失败、阻断性提示 |
| `on_error` | `#FFFFFF` | `#690005` | 错误色上的文字 |
| `error_container` | `#FFDAD6` | `#93000A` | 错误背景 |
| `on_error_container` | `#93000A` | `#FFDAD6` | 错误背景上的文字 |

### 2.2 表面与文字层级

| 令牌 | 白天 | 夜间 | 用途 |
| --- | --- | --- | --- |
| `background` / `surface` | `#FAF8FF` | `#0E1626` | 页面底色 |
| `on_background` / `on_surface` | `#131B2E` | `#DFE3F4` | 标题、主要数字 |
| `surface_variant` | `#DAE2FD` | `#3D4947` | 表面变体 |
| `on_surface_variant` | `#3D4947` | `#BEC9C6` | 说明、次要文字 |
| `outline` | `#6D7A77` | `#879391` | 描边、图标轮廓 |
| `outline_variant` | `#BCC9C6` | `#3D4947` | 弱分隔线 |

### 2.3 Surface 容器层级（由浅到深）

| 令牌 | 白天 | 夜间 |
| --- | --- | --- |
| `surface_container_lowest` | `#FFFFFF` | `#0A1220` |
| `surface_container_low` | `#F2F3FF` | `#141E31` |
| `surface_container` | `#EAEDFF` | `#18233A` |
| `surface_container_high` | `#E2E7FF` | `#1E2A44` |
| `surface_container_highest` | `#DAE2FD` | `#243050` |

### 2.4 统计语义色与明细色

| 令牌 | 白天 | 夜间 | 用途 |
| --- | --- | --- | --- |
| `incoming_color` | `#00685F` | `#6BD8CB` | 来电数字 |
| `outgoing_color` | `#9D4300` | `#FFB690` | 去电数字 |
| `total_color` | `#00685F` | `#6BD8CB` | 总计数字 |
| `incoming_chip_bg` | `#E0F2F0` | `#123B37` | 来电图标浅底 |
| `outgoing_chip_bg` | `#FDE8D9` | `#3A2200` | 去电图标浅底 |
| `hero_gradient_end` | `#005049` | `#00201D` | 主卡渐变末端 |
| `hero_progress_track` | `#33FFFFFF` | （沿用轨道） | 进度条轨道 |
| `detail_header_background` | `#F2F3FF` | `#18233A` | 明细表头底 |
| `detail_header_text` | `#3D4947` | `#BEC9C6` | 明细表头文字 |
| `detail_divider` | `#E2E7FF` | `#243050` | 明细行分隔 |
| `detail_footer_background` | `#0D00685F` | `#146BD8CB` | 累计行底色 |

> 规则：语义数字色只用于统计指标；品牌色用于操作与选中态；不要把 `secondary` 当普通链接色滥用。

## 3. 字号与字重

字号继承 Material 3 默认档位，仓库在 `themes.xml` 中只覆盖颜色。新增文字必须选用下列已有 `TextAppearance`，不要新建零散样式。

| 文本令牌（TextAppearance） | 角色 | 典型用途 |
| --- | --- | --- |
| `DisplayLarge` | 主数字 | 今日/周期总量大数字 |
| `HeadlineMedium` | 次级数字 | 来电/去电双卡数字 |
| `TitleLarge` | 页面标题 | 顶栏标题 |
| `TitleMedium` | 分组标题 | 卡片标题、副标题 |
| `BodyMedium` | 正文 | 列表行、说明正文 |
| `LabelLarge` | 按钮文案 | 主/次按钮 |
| `LabelMedium` | 标注 | 单位、时间、标签、表头 |

## 4. 间距与形状

### 4.1 间距

| 场景 | 值 |
| --- | --- |
| 页面左右边距 | 16dp |
| 页面底部留白 | 24dp |
| 区块纵向间距 | 16dp |
| 卡片内边距 | 16dp（主指标卡 20dp） |
| 行内上下间距 | 12dp |
| 行内左右间距 | 6–10dp |

### 4.2 圆角与尺寸

| 元素 | 圆角 / 高度 |
| --- | --- |
| 胶囊（状态条、分段容器） | 999dp |
| Hero 主卡 | 24dp |
| 普通卡片 | 16dp |
| 按钮 / 输入框 | 12dp |
| 主按钮高度 | 48dp |
| 分段控件高度 | 36dp |
| 列表行高 | ≥48dp |
| 进度条厚度 | 8dp，轨道圆角 4dp |

### 4.3 阴影与分隔

- 卡片阴影控制在 0–2dp；层级优先靠 `surface_container` 底色区分。
- 长列表/分组之间用 1px `detail_divider`，不用重边框。
- 不在浅色背景上使用高饱和大色块铺满整屏。

## 5. 组件规范

### 5.1 顶栏
- 左侧应用图标 + 应用名；右侧帮助入口与头像占位。
- 标题用 `TitleLarge`，背景取 `colorSurface`；不使用悬浮大标题。

### 5.2 周期分段切换（日 / 周 / 月）
- 容器为胶囊底色，选中项 `primary` 底 + `on_primary` 字，未选中透明底 + `on_surface_variant`。
- 三组等宽，`singleSelection` + `selectionRequired`。

### 5.3 总量主卡（Hero）
- 渐变背景 `primary → primary_container → hero_gradient_end`，圆角 24dp。
- 顶部周期标签 + 目标达成徽标；下方大数字 + `/ N 次` 单位；进度条轨道 `hero_progress_track`。
- 主卡内再来电/去电两个子格，用 `bg_hero_cell` 区分。

### 5.4 来去电双卡
- 图标浅底（`incoming_chip_bg` / `outgoing_chip_bg`）+ 18dp 图标；标签 `LabelMedium`，数字 `HeadlineMedium`。
- 来电数字用 `incoming_color`，去电用 `outgoing_color`；不显示占比徽章。

### 5.5 明细表（周 / 月视图）
- 四列：日期（左对齐）、总计 / 来电 / 去电（居中）。列宽比例 `1.5 : 1 : 1 : 1`。
- **防重叠硬性规则**：
  - 日期单元格必须可收缩，超长省略号截断（`ellipsize=END`，`maxLines=1`）；
  - 数字单元格单行、不换行；
  - 网格/行容器子项 `min-width: 0`，日期文字不得挤压后续列；
  - 表头、数据行、累计行的列宽比例必须一致。
- 表头底 `detail_header_background`，表头文字 `detail_header_text`；行间 `detail_divider`；末行为周期累计。

### 5.6 上报卡
- 标题 + 状态描述在上，右侧开关；下方状态行 + 「立即上报工作量」全宽主按钮。
- 上传中：按钮禁用 + 进度反馈；成功/失败 2 秒内恢复，提示用顶部 Snackbar，不遮挡大数字。

### 5.7 设置行
- 左 label（`BodyMedium`/`on_surface`），右值或开关；说明文字 `LabelMedium`/`on_surface_variant`，紧贴控件。
- 开关用 `MaterialSwitch`；步进器用于去重窗口、目标值；危险操作（换身份、清数据）用错误色并二次确认。

### 5.8 底部导航
- 当前为不可点占位项（概览 / 通话 / 分析 / 我的）；新增真实页面时再补跳转。

### 5.9 空态 / 错误态

| 场景 | 文案方向 | 动作 |
| --- | --- | --- |
| 未授权通话记录 | 需要通话记录权限才能统计 | 去授权 |
| 未绑定身份 | 先填写姓名与上报信息 | 去填写 |
| 无网络 | 已保存，联网后自动上传 | 重试 |
| 上报失败 | 数据已保存，正在重试（第 N 次） | 查看日志 |

## 6. 文案规范

- 统一用「上报 / 上传」，不混用「同步 / 提交 / 推送」。
- 时间用 24 小时制（如 `17:50`）；数字带单位（`52 次`、`1h32m`）。
- 失败文案必须包含「数据已保存」，降低焦虑。
- 不向用户暴露实现词：不写 Token、API、Webhook、字段名。
- 新增文案必须同时补 `values/strings.xml` 与 `values-en/strings.xml`；源码与布局内禁止硬编码中文。

## 7. Android 资源映射

| 设计令牌 | 落地位置 |
| --- | --- | 颜色（白天/夜间） | `res/values/colors.xml`、`res/values-night/colors.xml` |
| 控件默认样式 | `res/values/themes.xml` → `Widget.CallCounter.*` |
| 文本样式 | `res/values/themes.xml` → `TextAppearance.CallCounter.*` |
| 形状/渐变/图标 | `res/drawable/bg_*.xml`、`res/drawable/ic_*.xml` |
| 文案 | `res/values/strings.xml`、`res/values-en/strings.xml` |

### 7.1 控件 id 保留规则
改造界面时，下列既有绑定 id 与对应回调必须保留，避免改断 ViewBinding：

`toolbar`、`scrollView`、`viewModeGroup`、`btnDayView`、`btnWeekView`、`btnMonthView`、`tvPeriodTitle`、`tvTotalCount`、`progressTarget`、`tvTargetInfo`、`tvIncomingCount`、`tvOutgoingCount`、`cardIncoming`、`cardOutgoing`、`cardSettings`、`etTarget`、`etDedup`、`switchFilterShort`、`btnSave`、`cardUpload`、`switchUpload`、`switchUseBot`、`etPersonName`、`etServerUrl`、`etReportToken`、`etBotWebhook`、`btnUploadNow`、`tvUploadStatus`、`btnRefresh`、`tvStatus`、`layoutPeriodDetails`、`periodDetailsRows`。

## 8. 红线（禁止项）

- 不引入 Jetpack Compose 或任何第三方 UI 库；不联网拉取设计资源。
- 不修改 `domain/`、`data/`、`net/`、`work/`、`receiver/` 业务逻辑。
- 不在代码、布局、资源里写入密钥、Webhook、令牌等敏感信息。
- 不写死演示数据；不删除既有字符串、菜单、drawable，避免断引用。
- 夜间模式必须同步适配，不允许出现白底黑字突变；1.3 倍系统字号下文字不得截断。
- 新增颜色必须先入 `colors.xml`（含夜间覆盖），新增字号先复用既有 `TextAppearance`。

## 9. 与旧文档的关系

- `archive/team-upload-docs/04-UI重绘规范.md` 中基于蓝色 `#1565C0` 的控制台配色已被本规范的青绿/珊瑚方案取代；其「信息顺序、行式设置、日志面板、状态可见」等结构原则仍可参考。
- 原型目录 `archive/redesign/.stitch/designs/` 中的 HTML 仅为历史视觉预览，最终以本规范 + Android 资源为准。

## 10. M3E 视觉升级（1.6.0）

采用 Material 3 Expressive 视觉语言（保持现有 Material 1.11 工具链，不升级 AGP/compileSdk）：

- **形状**：Hero 卡 28dp 大圆角，普通卡片 24dp，按钮全圆角胶囊（28dp），状态/节点使用 tonal 色块。
- **主页面**：单页聚焦「今日外呼累计」+ 呼入/合计 + 每日目标进度/编辑 + 今日自动上报状态卡（3 节点时间轴 + 重新上报按钮）；删除刷新大按钮、设置卡、底部占位导航和旧工具栏菜单。
- **每日目标与达成反馈**：Hero 卡内保留「目标: x / y」进度条与编辑入口（点铅笔弹窗修改，进度即时更新）；首次达标触发系统通知 + 应用内「目标达成！」礼花庆祝浮层（弹入/礼花 ≤3s/4s 自动退出；系统移除动画或省电模式只显示静态卡片）。
- **二级本机统计**：`LocalStatsActivity` 承载周/月汇总与按天明细，不参与后台上报。
- **设置引导**：手机号绑定 → 必需权限（通话记录）→ 可选折叠区「提高准时率」（通知权限/精确闹钟/自启动/后台运行，未开启时自动展开）；国内 ROM 按品牌（小米/红米、华为、荣耀、OPPO/一加/realme、vivo/iQOO、魅族、三星）显示专属设置路径并适配跳转，失败回退应用详情；电池优化支持系统忽略优化请求。
- 关键 id 补充：`tvNotificationStatus`、`btnNotification`、`tvExactAlarmStatus`、`btnExactAlarm`、`tvBatteryStatus`、`btnBattery`、`tvAutostartStatus`、`btnAutostart`、`tvAutostartGuide`。
- **固定规则**：短号 <7 位过滤、5 分钟去重、工作时段 09:30–18:30 不再暴露为用户设置。
- 关键 id：`toolbar`、`scrollView`、`tvOutgoingCount`、`tvIncomingCount`、`tvTotalCount`、`progressTarget`、`tvTargetInfo`、`btnEditTarget`、`tvStatus`、`reportCard`、`slotTimeline`、`tvReportAccount`、`tvUploadStatus`、`btnSetup`、`btnLocalStats`、`localModeGroup`、`localDetailRows`、`btnFinish`、`etPhone`、`btnBind`、`btnCallLog`。
