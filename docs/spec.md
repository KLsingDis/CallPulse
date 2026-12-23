# Spec · CallPulse × 配单 SaaS 联动上报

> 对应 PRD：`docs/prd.md`
> 状态：初始实施于 App 1.5.0 / versionCode 8；当前版本以根目录 `gradle.properties` 为准（1.9.0 / 13）

## 1. 系统拓扑

```text
CallPulse (Android)
  SetupGuideActivity（手机号绑定/权限检查/更新检查）
        │  POST /api/v1/callpulse/bind（Bearer 应用级 key）
        ▼
配单 SaaS（Flask, aunties-ordering-saas-wt-license）
  routes/activity.py ─ core/activity_service.py ─ daily_activity_reports
        ▲                                              │
        │  POST /api/v1/callpulse/reports（仅今日）      ▼
  ReportScheduler/ReportWorker                  frontend ActivityPanel「今日数据」
```

复用现有表与现有面板，不需要数据库迁移；新增绑定/配置下发与今日上报接口。

## 2. SaaS 端改动

### 2.1 账号解析

- 在 `core/activity_service.py` 新增纯查询函数：`resolve_callpulse_user(session, phone: str) -> User | None`。
- 归一化：去首尾空格、去内部空格/连字符；只匹配 `User.is_active == True` 且 `User.username == phone`。
- 不再用 `display_name` 兜底匹配手机号（避免同名/姓名误绑）；旧 `/api/v1/reports` 的既有匹配逻辑保持不变。
- 查不到返回 `PHONE_UNBOUND`；账号停用返回 `ACCOUNT_DISABLED`。

### 2.2 绑定接口

`POST /api/v1/callpulse/bind`，鉴权 `@require_api_key("activity:call_write")`。

请求字段：

| 字段 | 类型 | 必填 | 校验 |
| --- | --- | --- | --- |
| `phone` | string | 是 | 去空格后 11 位数字（或按系统实际工作手机号规则） |
| `device_id` | string | 是 | 8–64 位稳定设备标识 |
| `app_version` | string | 是 | `versionName`，长度 ≤ 20 |

成功响应：

```json
{
  "success": true,
  "account": {
    "username": "13800138000",
    "display_name": "张三",
    "store_id": 1,
    "store_name": "A店"
  },
  "config": {
    "slots": ["11:00", "15:00", "18:00"],
    "work_start": "09:30",
    "work_end": "18:30",
    "only_work_hours": true
  }
}
```

错误响应统一 `{ "success": false, "code": "...", "error": "..." }`：

| HTTP | code | 触发 |
| --- | --- | --- |
| 400 | `PHONE_INVALID` | 手机号格式不合法 |
| 403 | `ACCOUNT_DISABLED` | 账号已停用 |
| 404 | `PHONE_UNBOUND` | 无匹配在职账号 |
| 429 | `RATE_LIMITED` | 同 IP/手机号短时间请求过多 |

配置来源：优先 `SystemConfig(key="callpulse_upload_config")`，缺省使用常量 `CALLPULSE_UPLOAD_CONFIG`（`slots=["11:00","15:00","18:00"]`、`work_start="09:30"`、`work_end="18:30"`、`only_work_hours=false`）。仅服务端可改，用户不可见。

#### 2.2.1 版本更新策略与旧版治理（2026-12-23）

- `CallPulseDevice` 新增可空字段 `app_version`、`app_version_code`（启动期幂等 `ALTER TABLE` 兼容旧库），在 `/bind`、`/config`、`/reports` 中自动记录（支持请求体或 `X-App-Version` / `X-App-Version-Code` 请求头）。
- 新增配置键 `SystemConfig(key="callpulse_app_update")`（默认常量 `CALLPULSE_APP_UPDATE_CONFIG`）：`latest_version`、`latest_version_code`、`min_version`、`min_version_code`、`block_below_min_on_report`（默认 `false`）、`download_url`（仅允许 `https://`）、`release_notes`、`block_message`。
- `/bind`、`/config`、`/reports` 响应体增量返回 `app_update`（旧版 APK 自动忽略）。
- `POST /api/v1/callpulse/reports`：当 `block_below_min_on_report=true` 且设备版本低于最低版本（优先 `app_version_code < min_version_code`，旧版无 `versionCode` 时按语义化版本号比较）时返回 HTTP `426 APP_UPDATE_REQUIRED`。
- 新增管理员接口：`GET /api/v1/callpulse/devices`（活跃设备版本分布与待升级名单）、`GET/PUT /api/v1/callpulse/app-update-config`（在线读写更新策略）。

### 2.3 今日上报接口

`POST /api/v1/callpulse/reports`，鉴权同上。只接受单条记录（请求体是对象，不是数组）。

请求字段：

| 字段 | 类型 | 必填 | 规则 |
| --- | --- | --- | --- |
| `phone` | string | 是 | 同绑定接口；服务端重新解析在职账号，不信任客户端传来的 username |
| `date` | string | 是 | `YYYY-MM-DD`，必须等于服务端 `date.today()`（时区按服务端本地日期） |
| `outgoing` | int | 是 | 0–100000，今日累计呼出 |
| `incoming` | int | 否 | 0–100000，默认 0 |
| `slot` | string | 是 | `HH:MM`，必须在配置的 `slots` 内 |
| `window_start` | string | 否 | `HH:MM`，仅作审计留痕 |
| `window_end` | string | 否 | `HH:MM`，仅作审计留痕 |
| `device_id` | string | 否 | 审计字段 |
| `app_version` | string | 否 | 审计字段 |
| `reported_at` | string | 否 | ISO8601，审计字段 |

处理规则：

1. `date != 服务端今天` → 400 `DATE_NOT_TODAY`，不写任何记录。
2. `slot` 不在服务端配置的 slots 内，或时隙尚未到点（允许 60 秒时钟容差）→ 400 `SLOT_INVALID`；防止旧版调度把未来时隙提前写入并标记完成。
3. 复用 `sync_call_pulse` 的写入语义：按 `(username, biz_date)` upsert；`call_pulse_slots[slot] = {outgoing, incoming}`；`call_pulse_outgoing/incoming` 取所有 slot 的最大值（禁止相加）。
4. 不修改 `self_wechat_*` 等自报字段。
5. 记 `log_usage("call_pulse_sync", ...)` 审计日志；不返回其他用户数据。
6. `POST /api/v1/callpulse/bind` 校验 `device_id` 非全零/占位值；同一 `device_id` 换绑任意账号时吊销该设备上所有旧活跃令牌，保证一台手机只对应一个活跃上报账号。

成功响应：

```json
{
  "success": true,
  "synced": 1,
  "stored": "upsert",
  "account": { "username": "13800138000", "display_name": "张三" },
  "date": "2026-12-15",
  "slot": "15:00",
  "call_outgoing": 43,
  "call_incoming": 7
}
```

兼容性：保留既有 `POST /api/v1/reports` 与既有测试不动；待所有 App 升级到 1.5.0 后再评估是否收紧/下线旧接口。

### 2.4 涉及文件

- `routes/activity.py`：新增两条路由。
- `core/activity_service.py`：新增账号解析、配置读取、今日校验与单条写入入口。
- `core/constants.py`：新增 `CALLPULSE_UPLOAD_CONFIG` 默认值。
- `tests/test_callpulse_integration.py`：新增接口/单元测试。
- 前端 `frontend/src/components/dashboard/ActivityPanel.vue` 无需改字段；回归确认今日数据与三节点留痕展示正常。

## 3. CallPulse 端改动

### 3.1 构建配置与固定服务地址

- 在 `app/build.gradle.kts` 开启 `buildFeatures.buildConfig = true`（如未开启），从 Gradle 属性/环境变量注入：
  - `SAAS_BASE_URL`（公开地址，如线上 SaaS 域名）
  - `device_token（绑定接口下发）`（仅 `activity:call_write` 权限，**不入库、不进 Gradle 文件**）
- 发布脚本 `scripts/release.ps1` 增加缺失检查：无 `device_token（绑定接口下发）` 时拒绝构建 Release。
- 代码中不再提供用户可编辑的 serverUrl/token/bot webhook。

### 3.2 本地存储与状态

`PrefsHelper` 新增/保留键：

| 键 | 说明 |
| --- | --- |
| `bound_phone` / `bound_username` / `bound_display_name` / `bound_store_name` | 绑定结果 |
| `report_slots` / `work_start` / `work_end` / `only_work_hours` | 服务端下发的上报配置（复用现有 reportTimes/workStart/workEnd/onlyWorkHours） |
| `report_enabled` | 绑定成功后为 true |
| `last_seen_version_code` | 安装/更新引导触发依据 |
| `last_report_*` | 沿用上次上报状态/时间 |
| `pending_reports` | 仅允许今日记录；升级和跨日时清理 |
| 旧 `report_server_url` / `report_token` / `report_mode` / `bot_webhook_url` | 不再读取配置；可保留键用于迁移后清理 |

### 3.3 引导触发策略（纯逻辑可测）

新增 `domain/SetupGuidePolicy.kt`：

- 输入：`lastSeenVersionCode`、`currentVersionCode`、`isBound`、`hasCallLogPermission`、`hasNotificationPermission`、`isExactAlarmAllowed`、`isScheduled`。
- 输出：
  - 首次安装（`lastSeenVersionCode == 0`）→ `FULL_GUIDE`（步骤 1 手机号 → 步骤 2 权限 → 步骤 3 完成）。
  - 版本变化（`lastSeenVersionCode != currentVersionCode`）→
    - 未绑定 → `FULL_GUIDE` 从手机号开始；
    - 已绑定但缺必需权限/排程失效 → `UPDATE_GUIDE` 直接定位到缺失步骤；
    - 已绑定且齐全 → `UPDATE_SUMMARY`（确认账号/节点/下次时间，重排闹钟）。
  - 版本未变且未完成设置 → 首页横幅「继续设置」，不反复强制弹窗。
- `MainActivity` 在 `onCreate` 读取版本号；引导完成或关闭时写回 `currentVersionCode`。

### 3.4 引导页面

- 新增 `SetupGuideActivity` + `activity_setup_guide.xml`（或分步布局）：
  - Step 1 手机号：输入框 + 绑定按钮；成功展示账号/门店；失败展示错误。
  - Step 2 权限：通话记录、通知、精确闹钟、小米自启动/省电；`onResume` 刷新；必需项未齐时按钮提示。
  - Step 3 完成：3 节点 + 下次触发时间；确认后排程。
- 首页上报卡片改为只读状态卡：显示手机号/账号、3 节点、上次结果、下次上报；提供「重新设置」入口。
- 设置页移除上报配置表单字段（服务端地址、令牌、模式、群机器人、上报节点、工作时段、仅工作时段）。

### 3.5 网络接口

`net/ReportClient.kt` 新增/调整：

- `bind(phone, deviceId, appVersion): BindResult` → `POST {SAAS_BASE_URL}/api/v1/callpulse/bind`，Bearer `device_token（绑定接口下发）`；解析 `account/config` 与错误码。
- `sendTodayReport(phone, payload): SendResult` → `POST {SAAS_BASE_URL}/api/v1/callpulse/reports`，Bearer `device_token（绑定接口下发）`；保留现有 `send` 逻辑用于兼容/单元测试或后续清理。
- 统一读取错误体和 `code`，把 `PHONE_UNBOUND` / `ACCOUNT_DISABLED` / `DATE_NOT_TODAY` / `SLOT_INVALID` 映射为可展示状态。

### 3.6 仅今日数据策略

新增 `domain/TodayOnlyPolicy.kt`（纯函数）并测试：

- `isUploadable(date: String, today: String): Boolean` 仅允许相等。
- `ReportWorker.runReport()`：
  - 删除 `takePending(3).filter { it.date != date }` 的历史补发循环。
  - 每次先 `prefs.purgePendingExcept(today)`；`enqueuePending` 拒绝非今日；`takePending` 只返回今日。
  - 网络失败只在今日入队；重试最多 3 次且退避；下一次执行若日期已变则清空队列并返回成功/停止重试。
  - 服务端返回 `DATE_NOT_TODAY` 时丢弃该 payload，不重试。
- 升级迁移：`PrefsHelper` 初始化/Worker 运行前清理旧版本遗留的非今日 `pending_reports`（不发送）。

### 3.7 定时调度（WorkManager 主引擎 + 精确闹钟加速 + 多级自愈）

设计依据：Android 官方建议定时上传/同步类后台工作优先用 WorkManager；精确闹钟仅用于必须准点的场景，Android 14 默认不授予 `SCHEDULE_EXACT_ALARM`，且国产 ROM 有额外省电/自启动限制。开源项目（Nextcloud Android、SyncVault 等）普遍采用 WorkManager PeriodicWork + Constraints + 单 Worker 编排，OEM 省电限制只能靠提示用户放开自启动/省电策略缓解。因此采用分层方案：

| 层级 | 实现 | 失败时行为 |
| --- | --- | --- |
| L1 主引擎 | 每个节点一个 24h `PeriodicWorkRequest`：唯一名 `callpulse_periodic:<slot>`、`ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE`、`NetworkType.CONNECTED`、指数退避、inputData 带 slot、初始延迟到下一节点 | 系统重启/App 更新后由 WorkManager 持久恢复；弱网按退避重试 |
| L2 准时加速 | 已授予精确闹钟权限时，为每个节点注册 `setExactAndAllowWhileIdle`；未授权时降级为 `setAndAllowWhileIdle`（不再强制弹授权） | 未授权不阻塞绑定/完成，上传交给 L1/W3 自愈 |
| L3 系统事件自愈 | `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` / `TIME_SET` / `TIMEZONE_CHANGED` 调 `ReportScheduler.schedule()` 重排；App `onResume` 检查今日已过节点与本地成功记录，缺哪个节点就立即补报哪个（只用今日累计，按最近未完成节点 slot） | 重启/更新/被清理/用户打开 App 后自动恢复 |
| L4 容错 | 仅当日 pending；同日最多 3 次指数退避重试；跨零点丢弃；同 slot 重复上报服务端覆盖（幂等），服务端各 slot 取最大值 | 不补历史，不重复累加 |
| L5 可选提示 | 首页只读状态卡显示绑定手机号/账号、3 节点、上次结果；精确闹钟与小米自启动/省电作为引导页「可选提高准时率」项 | 不常驻通知；失败信息可在 App 内看到 |

实现细则：

- `ReportSlots.DEFAULT_SLOTS = "11:00,15:00,18:00"`；真实节点来自绑定接口 `config.slots`（最多 3 个，服务端可调整）。
- `ReportScheduler.schedule()`：
  1. 取消旧节点闹钟与旧 `callpulse_periodic:*` Work；取消遗留 `callpulse_daily_fallback`。
  2. 为每个 slot 入队 24h PeriodicWork（初始延迟到下一个该时刻，`ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE`；不能用 UPDATE，WorkManager 2.9 会保留旧 `lastEnqueueTime`/`periodCount`，导致“旧入队时间 + 新延迟”立即触发未来时隙并逐日漂移）。
  3. `canScheduleExactAlarms()` 为 true 时用 `setExactAndAllowWhileIdle`，否则用 `setAndAllowWhileIdle`。
  4. 记录 `scheduledSlots` 供下次取消。
- `ReportAlarmReceiver` 收到 slot 后调用 `ReportWorker.enqueueAutomatic(context, slot)`（一次性任务，唯一名 `callpulse_daily_report:<slot>`，`REPLACE`），同时重排次日闹钟。
- `ReportWorker` 内记录每个 slot 成功日期/时间（`<date>|<epochMillis>` 新格式；旧版仅存日期的标记升级后自动作废并按最新已到点节点补报一次），供前台自愈判断今日缺失节点；同一 slot 重复触发直接跳过或幂等覆盖，不重复计数。
- 任何自动请求时隙都必须先通过 `ReportRunPolicy.eligibleRequestedSlot`（在配置内且 `<= 当前时刻`）；未到点的时隙不得发送，也不得写入今日完成标记。`latestMissingSlot` 只补“当前最新已到点节点”，较晚节点已完成时不回头补更早节点。
- 首页「重新上报」走手动一次性任务（唯一名 `callpulse_daily_report`，`manual=true`）：`slot` 不能为空，由 `TodayOnlyPolicy.slotForManualReport` 取当前时刻之前最近的已到点节点；尚未到任何节点时返回空并提示等待，不发送未来时隙。手动上报即使该节点今日已完成也要真正发送，但未到点的节点不记为今日已完成。
- 设备标识统一走 `DeviceIdentity.resolve()`：`ANDROID_ID` 为空/全零/长度异常时回退为本地持久化随机 UUID，避免多台设备共用 `0000000000000000` 触发串号或令牌互相吊销。
- 首页观察上报进度只订阅一次性任务 tag `callpulse_report_oneshot`，不把长期 `ENQUEUED` 的周期任务当成正在上报（否则按钮会一直置灰、状态卡在「正在上报」）。
- 精确闹钟缺失时不阻止引导完成；小米自启动/省电无法程序检测，提供「去系统设置」按钮与文案提示。
- 绑定成功后立即 `schedule()`；未绑定或 `reportEnabled=false` 时 `cancel()`。
- 不使用前台服务常驻（会产生持续通知）；不使用深层 Worker 链（避免 Nextcloud #15214 类断链问题）。

### 3.8 涉及文件

- `app/build.gradle.kts`、`scripts/release.ps1`
- `app/src/main/java/com/example/callcounter/MainActivity.kt`
- 新增 `SetupGuideActivity.kt`、`domain/SetupGuidePolicy.kt`、`domain/TodayOnlyPolicy.kt`
- `util/PrefsHelper.kt`、`net/ReportClient.kt`、`work/ReportWorker.kt`、`work/ReportScheduler.kt`
- `receiver/BootReceiver.kt`、`AndroidManifest.xml`
- `res/layout/activity_main.xml`、`view_report_card.xml`、新增引导布局、`res/values/strings.xml`、`values-en/strings.xml`
- 单测：`domain/SetupGuidePolicyTest.kt`、`domain/TodayOnlyPolicyTest.kt`、`net/ReportClientTest.kt` 扩充、`domain/ReportConfigTest.kt` 调整

## 4. 状态机

```text
UNBOUND ──绑定成功──▶ BOUND
BOUND ──排程成功──▶ ACTIVE ──失败/跨日──▶ 保持 ACTIVE（记录 lastStatus）
ACTIVE ──缺权限/更新──▶ NEEDS_ATTENTION ──补齐──▶ ACTIVE
任一步 ──手机号未匹配/账号停用──▶ 保持 UNBOUND/提示联系管理员
```

## 5. 非功能与安全

- 时区：App 用设备本地日期，SaaS 用服务器本地日期；默认均在中国时区。跨时区或设备时间异常会导致 `DATE_NOT_TODAY`，App 展示提示并在下个节点重试。
- 密钥：`device_token（绑定接口下发）` 不写入仓库、日志、崩溃信息；只注入 Release 构建；权限仅 `activity:call_write`；建议服务端做每手机号/IP 频率限制。
- 隐私：仅上传手机号、日期、呼入/呼出累计数、slot、设备 ID、App 版本；不上传号码明细或联系人姓名。
- 日志：服务端记录绑定与上报 usage_logs，便于排查未匹配手机号与异常设备。

## 6. 验证命令

```powershell
# CallPulse
.\gradlew.bat :app:testDebugUnitTest :app:ktlintCheck :app:lintDebug :app:assembleDebug

# SaaS 服务端
cd E:\代码块\阿姨匹配\aunties-ordering-saas-wt-license
python -m pytest tests/test_callpulse_integration.py tests/test_activity_report.py -q
```

新增用例必须覆盖：

- 绑定：正常手机号、未关联、停用账号、格式非法、手机号在 `username` 精确匹配。
- 今日上报：今天成功；昨天/未来 400 `DATE_NOT_TODAY`；非法 slot 400；重复 slot 覆盖不累加；多 slot 取最大值；API Key 缺失/错误 scope 401/403。
- App：`SetupGuidePolicy` 首次安装/更新/已配置分流；`TodayOnlyPolicy` 跨日丢弃；旧 pending 清理；`ReportClient` 错误码映射；闹钟取消旧节点。

## 7. 角色电话量 / 阿姨分享量（APK 设备态概览，2026-12-19）

### 7.1 目标与角色范围

- 店长 `operations`：本店（`user_stores` 并集、回落 `users.store_id`；多店显示「N 个门店」）；未分配门店降级 `scope.kind=self` + `notice_code=NO_STORE`，不返回门店数据。
- 主管 `supervisor`：自己 + 直属主管是自己的启用成员（`users.supervisor_id`）；没有直属成员时 `scope.kind=team`、`member_count=1`、`notice_code=NO_TEAM_MEMBERS`，只返回本人。
- 个人 `sales` / 管理员 `admin` / 运营 `ops_staff`：`scope.kind=self`，`summary` 全 0、`members=[]`，APK 不显示汇总卡。
- 身份只由设备令牌解析的绑定账号决定，`/overview` 不接受客户端传 `phone / role / scope`。

### 7.2 SaaS 接口

- `POST /api/v1/callpulse/bind`、`GET /api/v1/callpulse/config` 的 `account` 增加 `role`、`role_label`（增量字段，旧 APK 忽略）。
- 新增 `GET /api/v1/callpulse/overview`（设备令牌：`Authorization: Bearer` 或 `X-Device-Token`）；无 `date` 参数取服务端 `date.today()`；可选 `date=YYYY-MM-DD` 非法时 400 `DATE_INVALID`。
- 成功响应：

```json
{
  "success": true,
  "date": "2026-12-19",
  "role": "operations",
  "role_label": "店长",
  "scope": {"kind": "store", "label": "人民路店", "member_count": 9, "notice_code": ""},
  "summary": {
    "total_call_outgoing": 373,
    "total_call_incoming": 37,
    "total_aunt_share": 13,
    "staff_total": 9,
    "reported_total": 7,
    "missing_total": 2
  },
  "members": [
    {
      "display_name": "王芳", "is_me": false,
      "call_outgoing": 86, "call_incoming": 9,
      "reported": true, "updated_at": "2026-12-19 18:05",
      "aunt_share_count": 4
    }
  ],
  "missing_names": ["吴桐", "孙悦"],
  "server_time": "2026-12-19 18:06:12"
}
```

- 口径：电话量/来电 = 范围内启用成员 `daily_activity_reports.call_pulse_outgoing/incoming` 求和（同成员跨时隙已取 max，不相加）；`reported=true` 判定 = `call_pulse_slots` 非空（仅微信自报不算已报电话）。阿姨分享量 = `wechat_share_reports.share_count` 按 `operator_username` → `operator` username → 唯一 `display_name` 归人（`core/metric_stats.share_counts_for_day`）：门店视图按分享记录 `store_id` 过滤（本店 ids），主管组传 `store_ids=None` 后只取范围内成员 username；未归人记录不摊给个人不计入合计；成员无电话行但有分享仍展示。
- 只返回 `display_name`、`is_me`、计数与时间，不返回 username / 手机号；错误：401 `DEVICE_TOKEN_MISSING` / `DEVICE_TOKEN_INVALID`、403 `ACCOUNT_DISABLED`、400 `DATE_INVALID`。
- SaaS 代码：`core/callpulse_overview.py`、`routes/activity.py`、`core/permissions.py`（新增 `activity.view_team` = admin/主管，`activity.view_store` 语义不变）；测试 `tests/test_callpulse_overview.py`。不改数据库表、无迁移。

### 7.3 APK 实现

- 网络/模型：`net/ReportClient.kt` 的 `BindResult` 增加 `role/roleLabel`；新增 `fetchScopeOverview(deviceToken)` 与 `parseScopeOverviewResponse`、`ScopeOverviewResult`；`data/model/ScopeOverview.kt` 保存 `totalAuntShare`、`auntShareCount` 等（新增字段默认 0，兼容旧服务端）。
- 存储与仓库：`PrefsHelper` 增加 `boundRole / boundRoleLabel` 与当日概览缓存（`overviewCacheDate/Json/FetchedAt`）；`resetUploadStateAfterBind()` 清空角色与缓存；`ScopeOverviewRepository`（接口 + `DefaultScopeOverviewRepository`）先读今日缓存再调 `/overview` 回写；`AppContainer` 注入。
- 状态：`MainUiState.scopeOverview: ScopeOverviewUiState(visible, loading, data, stale, error, errorCode)`；`MainViewModel.refreshScopeOverview(force)` 对个人/管理账号不发请求、旧绑定设备 `boundRole` 为空时请求一次由服务端返回角色、前台 60 秒冷却、手动刷新 `force=true`、无缓存失败显示错误、有今日缓存失败保留并标 `stale=true`、换绑清缓存后丢弃内存旧数据。`domain/ScopeVolumePolicy.kt` 判定卡片角色、`notice_code` 与店长未分配门店降级。
- 首页：`activity_main.xml` 在 Hero 主卡与上报卡之间 `<include>` `view_scope_volume_card.xml`（默认 gone）；店长/主管显示「门店电话量 / 小组电话量」卡片：今日电话量合计、来电合计、已上报 x/y、阿姨分享量合计、漏报名单、更新时间、刷新、查看成员明细；个人保持 gone。
- 二级页：`ScopeVolumeActivity` + `activity_scope_volume.xml` + `item_scope_member.xml`：摘要卡（电话量、来电、已上报、阿姨分享量、提示、更新时间、刷新）+ 逐人列表（姓名/我、电话量、来电与更新/未上报、阿姨分享 N 个）；状态覆盖加载/空/错（重试+重新绑定）/离线/降级/无权限；`AndroidManifest.xml` 注册非导出 Activity。
- 其他接线：`SetupGuideActivity` 绑定成功保存角色；`ReportWorker.refreshConfigIfNeeded` 同步最新角色；`MainActivity.onResume` 调 `refreshScopeOverview()`；`LocalStatsActivity` / `ScopeVolumeActivity` 共用 factory 注入的 `scopeOverviewRepository`。
- 测试：`ReportClientTest`（角色字段、overview 解析含阿姨分享、旧服务端缺字段默认 0、错误码）、`domain/ScopeVolumePolicyTest`、`ui/main/MainViewModelOverviewTest`（店长加载、个人不发请求、旧绑定发现角色、缓存失败 stale、无缓存错误、60 秒冷却、换绑丢弃旧数据、未绑定清空）。
- 验证命令：`.\gradlew.bat :app:testDebugUnitTest :app:ktlintCheck :app:lintDebug :app:assembleDebug`；SaaS `python -m pytest tests/test_callpulse_overview.py tests/test_callpulse_integration.py tests/test_activity_report.py tests/test_user_capabilities.py -q` 及全量 `python -m pytest tests/ -q`。
