# 03 Android 端设计

> 目标：在现有 1.2.0 代码上增量改造，不推倒重来。
> 约束：minSdk 26、targetSdk 34、Kotlin 1.9.20、AGP 8.1.4、ViewBinding、无 DI。

## 1. 模块划分

```
app/src/main/java/com/example/callcounter/
├── MainActivity.kt                 # 改为容器：底部导航 + 3 个 Fragment
├── ui/
│   ├── home/HomeFragment.kt        # 今日概览 + 上报状态
│   ├── report/ReportFragment.kt    # 身份 + 时段 + 立即上报 + 记录
│   └── settings/SettingsFragment.kt# 目标/去重/短号/日志/关于
├── data/
│   ├── local/AppDatabase.kt        # Room
│   ├── local/entity/UploadTask.kt
│   ├── local/entity/DailySnapshot.kt
│   ├── local/entity/Identity.kt
│   ├── prefs/SecurePrefs.kt        # EncryptedSharedPreferences（token）
│   ├── remote/ApiClient.kt         # OkHttp + JSON
│   ├── remote/dto/*.kt
│   └── repo/UploadRepository.kt
├── work/
│   ├── UploadWorker.kt             # 真正执行上传
│   ├── UploadScheduler.kt          # 精确闹钟 + WorkManager 兜底
│   ├── BootReceiver.kt             # 开机/换时区重排
│   └── CatchUpWorker.kt            # 每 6 小时补传检查
├── domain/
│   ├── IdentityManager.kt          # 注册/换公司/改名
│   └── StatsSnapshotBuilder.kt     # CallLog → 快照
├── util/
│   ├── CallLogHelper.kt            # 扩展：时长、接通
│   ├── PrefsHelper.kt              # 保留兼容
│   └── NotificationHelper.kt       # 增加上传渠道
└── res/
    ├── layout/activity_main.xml    # 改为 FragmentContainer + BottomNav
    ├── layout/fragment_*.xml
    ├── navigation/nav_main.xml     # 可选
    └── values/…
```

> 保留 `CallLogHelper` 的过滤/去重逻辑，**不要重写**，只扩展返回值；否则历史口径对不上。

## 2. 数据模型

### 2.1 领域模型

```kotlin
data class DailySnapshot(
    val date: String,             // yyyy-MM-dd，本地时区
    val slot: String,             // "12:00" / "17:50" / "manual" / "补传"
    val capturedAt: Long,         // epoch millis
    val outgoing: Int,
    val incoming: Int,
    val durationSec: Long,
    val connected: Int,           // duration > 0
    val dedupMinutes: Int,
    val filterShortNumber: Boolean
)

data class Identity(
    val companyId: String,
    val companyName: String,
    val employeeId: String,
    val name: String,
    val employeeNo: String?,
    val deviceId: String
)
```

### 2.2 Room 表

```kotlin
@Entity(
    tableName = "upload_task",
    indices = [Index(value = ["date", "slot"], unique = true)]
)
data class UploadTask(
    @PrimaryKey val clientId: String,   // UUID，幂等键
    val date: String,
    val slot: String,
    val payloadJson: String,
    val status: String,                 // PENDING / SENDING / ACCEPTED / WRITTEN / FAILED
    val attempts: Int = 0,
    val nextRetryAt: Long = 0,
    val serverMessage: String? = null,
    val createdAt: Long
)

@Entity(tableName = "daily_snapshot")
data class DailySnapshotEntity(
    @PrimaryKey val date: String,
    val outgoing: Int, val incoming: Int,
    val durationSec: Long, val connected: Int,
    val lastCapturedAt: Long,
    val lastSlot: String
)
```

唯一索引 `(date, slot)` 保证一天两次不会重复入队；补传复用同一行，只改 `slot=补传` 需要额外字段时改为 `(date, slot, kind)`。

### 2.3 设备 ID

- 首次安装生成 UUID，存 `SecurePrefs`；
- 同时取 `Settings.Secure.ANDROID_ID` 的 SHA-256 前 16 位作为辅助；
- `deviceId = uuid`（重装会变，属于预期，服务端允许换绑）；
- **不要**把 IMEI/序列号等不可获取或敏感标识作为主键。

## 3. 定时上传设计

### 3.1 为什么不能只用 WorkManager

`PeriodicWorkRequest` 最小间隔 15 分钟，且**不保证准点**；Doze 下可能延迟数小时。业务要求「12:00 和 17:50」，需要精确触发。

### 3.2 推荐组合

| 机制 | 作用 | 备注 |
| --- | --- | --- |
| `AlarmManager.setExactAndAllowWhileIdle` | 准点拉起 `UploadWorker` | Android 12+ 需 `SCHEDULE_EXACT_ALARM` 用户授权 |
| `WorkManager` `OneTimeWorkRequest` | 无精确闹钟权限时的兜底（±15 分钟） | 每次成功后重排下一次 |
| 前台服务 `dataSync` | 上传窗口内保证不被杀（可选） | Android 14 需声明 `foregroundServiceType` |
| `CatchUpWorker`（每 6 小时） | 补传漏掉的时段 | 幂等，重复执行安全 |
| `BOOT_COMPLETED` / `TIME_SET` / `TIMEZONE_CHANGED` | 重排闹钟 | 换时区、手动改时间后必须重排 |
| 打开 App 时检查 | 最后一道补传 | 低于 1 秒完成检查 |

### 3.3 调度算法

```
scheduleNext(now):
  slots = prefs.slots (默认 ["12:00","17:50"])，按时间排序
  next = 今天第一个 now < slot 的时间点
  若没有，则取明天第一个
  alarmManager.setExactAndAllowWhileIdle(RTC_WAKEUP, next, pendingIntent)
  workManager.enqueueUniqueWork("upload_at_$next", REPLACE, OneTimeWork(next))

onAlarm():
  enqueue UploadWorker(slot = 当前时段)  // 前台服务可选
  scheduleNext(now + 1min)
```

关键点：

- 时段标签由**触发时的配置**决定，不按「第几次」推断；
- 若用户 17:00 才打开 App，`CatchUpWorker` 应补 `12:00` 的时段（`slot=12:00`，`capturedAt=now`），日汇总取最大值，不会重复计数；
- 跨天：`date` 取 `capturedAt` 的本地日期；23:59 的补传属于当天；
- 用户修改时段后立即重排，并取消旧闹钟（`PendingIntent` 用固定 requestCode + `FLAG_UPDATE_CURRENT`）。

### 3.4 权限

| 权限 | 用途 | 适配 |
| --- | --- | --- |
| `INTERNET` / `ACCESS_NETWORK_STATE` | 上传 | 普通权限 |
| `READ_CALL_LOG` | 读统计 | 运行时授权，已有 |
| `POST_NOTIFICATIONS` | 上报结果通知 | Android 13+ 运行时 |
| `SCHEDULE_EXACT_ALARM` | 准点 | Android 12+，需引导用户到系统设置开启 |
| `RECEIVE_BOOT_COMPLETED` | 开机重排 | 普通权限 |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` | 上传窗口 | Android 14 必须声明类型 |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 引导白名单 | 仅跳转设置，不强制 |

> 国内厂商（小米/红米/HyperOS）还需要：自启动、后台弹出界面、省电策略「无限制」。在「设置 → 可靠性」里放一键引导，参考 `shu-dm-bot` 的做法（`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` + 文案提示）。

### 3.5 状态机

```
PENDING ──(网络可用)──> SENDING ──2xx──> ACCEPTED ──(轮询/推送)──> WRITTEN
   ↑                        │
   └──(失败, attempts<5)────┘
                            └──(attempts>=5)──> FAILED（需手动重试）
```

- 退避：1min → 5min → 15min → 1h → 6h；
- 每次重试复用同一 `clientId`，服务端幂等；
- `FAILED` 在 UI 上显示「重试」按钮，不静默吞掉；
- `WRITTEN` 才在首页显示「已上报」，`ACCEPTED` 显示「已提交，写入中」。

## 4. 统计口径扩展

现有 `CallLogHelper` 只返回呼入/呼出计数。需要新增：

```kotlin
data class CallStats(
    val incoming: Int,
    val outgoing: Int,
    val durationSec: Long = 0,
    val connected: Int = 0      // duration > 0 的呼入+呼出
)
```

实现要点：

1. `queryCallLog` 已经取了 `DURATION`，只是没累加；
2. `applyFilter`（短号）与 `applyDedup`（窗口去重）顺序不变；
3. `connected` 统计在去重之后，避免同一号码重复通话被算多次；
4. 周/月汇总同样补充时长与接通，保证 App 内数字与看板一致；
5. **上传的永远是「当日累计快照」**，不是增量；服务端负责取末次/最大值。

> 口径必须写死在代码注释与文档里：短号过滤阈值 7 位、去重键 `type_number`、窗口默认 5 分钟。

## 5. 网络层

### 5.1 依赖（建议）

```kotlin
// app/build.gradle.kts
plugins {
    id("com.google.devtools.ksp") version "1.9.20-1.0.14"
    id("org.jetbrains.kotlin.plugin.serialization") version "1.9.20"
}

dependencies {
    implementation("androidx.work:work-runtime-ktx:2.9.0")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.7.0")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    implementation("androidx.navigation:navigation-fragment-ktx:2.7.7")
    implementation("androidx.navigation:navigation-ui-ktx:2.7.7")
}
```

> 如果不想引入 KSP，可先用 `SharedPreferences + JSON` 存队列（MVP），但补传/重试逻辑会难写，不建议长期。

### 5.2 请求约定

- Base URL 放 `BuildConfig`（debug/release 不同），**必须 HTTPS**；
- 超时：连接 10s、读 20s；
- Header：`Authorization: Bearer <token>`、`X-Device-Id`、`X-App-Version`；
- 失败分类：网络错误 → 重试；401 → 清 token 并提示重新绑定；4xx → 标记 FAILED 并展示原因；5xx → 重试。

服务端骨架已实现（`server/team-upload/app/routes`）：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/v1/device/register` | 公司码 + 姓名 + 工号 + deviceId → token |
| GET | `/api/v1/config` | 时段、目标、口径、文档链接 |
| POST | `/api/v1/uploads` | 批量上报（≤10 条），返回 `202` |
| GET | `/api/v1/uploads?date=` | 当日上报状态 |
| GET | `/api/v1/health` | 监控，无需鉴权 |

客户端需要处理的业务码：

| code | 场景 | 处理 |
| --- | --- | --- |
| `TOKEN_INVALID` / `TOKEN_MISSING` | token 过期/缺失 | 清本地 token，重新绑定 |
| `DEVICE_MISMATCH` | 设备换了 | 重新注册 |
| `DEVICE_BOUND_OTHER_COMPANY` | 设备绑了别的公司 | 提示联系管理员 |
| `NAME_TAKEN` | 公司内同名 | 引导填工号 |
| `DATE_MISMATCH` / `CAPTURED_AT_*` | 时间异常 | 校正系统时间后重试 |
| `CLIENT_ID_INVALID` | 重试时 UUID 丢失 | 重新生成并记日志 |

`202` 响应里每条上传有 `status`：`queued`（已入队）、`updated`（覆盖同段旧快照）、`duplicate`（已存在，忽略）。**只有 `queued/updated` 才显示「已提交」**。

## 6. 身份与多公司

| 场景 | 处理 |
| --- | --- |
| 首次使用 | 三步引导：公司（邀请码/下拉）→ 姓名（必填，2–20 字）→ 权限与可靠性设置 |
| 改名 | 设置页可改，提交服务端；历史数据仍归 `employeeId` |
| 换公司 | 二次确认 + 说明「之后的数据进入新公司文档」；服务端重新签发绑定 |
| 换手机 | 新设备注册，旧设备在管理端失效（P1） |
| 姓名重复 | 服务端返回「已存在同名，请填写工号」；不做静默覆盖 |

## 7. 隐私

1. 只上传 §2.1 的聚合字段，不上传号码、联系人、录音；
2. 首次开启上报前展示说明页（可复用 onboarding 弹窗），勾选同意后才允许上报；
3. 日志与本地数据库不记录号码全文（`CallLogHelper` 内部使用，不落库）；
4. 卸载 App 即清除本地 token 与队列；服务端保留 90 天。

## 8. 改动清单（按文件）

| 文件 | 改动 | 预估 |
| --- | --- | --- |
| `CallLogHelper.kt` | 增加 duration/connected；抽出 `buildSnapshot()` | 0.5 天 |
| `util/PrefsHelper.kt` | 增加 slots/identity 字段（或迁移到 Room） | 0.5 天 |
| `work/*` | 新建调度 + Worker + Receiver | 2 天 |
| `data/*` | Room + ApiClient + Repository | 2 天 |
| `ui/*` | 3 个 Fragment + 导航 + 状态展示 | 3 天 |
| `AndroidManifest.xml` | 新权限/组件/前台服务 | 0.5 天 |
| `res/*` | 新布局、字符串、图标、主题微调 | 2 天 |
| 测试 | 单测（去重/快照/调度计算）+ 真机 | 2 天 |

## 9. 测试要点

| 用例 | 预期 |
| --- | --- |
| 12:00 息屏 | 准点触发（±2 分钟），通知「已上报」 |
| 无精确闹钟权限 | 降级 WorkManager，±15 分钟内完成，UI 提示 |
| 飞行模式 12:00 | 入队 PENDING，恢复网络后自动发送 |
| 连续点击「立即上报」3 次 | 只产生 1 条记录（幂等） |
| 12:00 后改时间到 13:00 | 旧闹钟取消，新闹钟生效 |
| 跨天 00:05 补传 | 日期仍为前一天 |
| 换时区 | 闹钟重排，日期按本地 |
| 杀进程/重启 | 开机后自动重排，未发送任务仍在队列 |
| token 过期 | 提示重新绑定，不丢队列 |
| 统计口径 | App 内数字 = 上传快照 = 表格明细行 |
