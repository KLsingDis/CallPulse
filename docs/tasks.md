# Tasks · CallPulse × 配单 SaaS 联动上报

> 对应 PRD：`docs/prd.md`；Spec：`docs/spec.md`
> 状态：T1–T6 已实施并通过单测，待真机联调与发布

## 依赖顺序

```text
T1 SaaS 绑定/配置接口
 └─ T2 SaaS 今日上报接口（依赖 T1 账号解析/配置）
     └─ T4 CallPulse 今日上报开关与队列清理
T3 CallPulse 构建配置与网络客户端（可与 T1 并行准备）
 ├─ T5 CallPulse 引导策略与页面/设置简化（依赖 T1/T3）
 └─ T6 CallPulse 三节点调度与自动化（依赖 T5）
                         └─ T7 双端联调验收
T8 文档与发布（依赖 T7）
```

## 任务清单

### T1 SaaS：手机号绑定与配置下发

- 范围：`core/activity_service.py` 新增 `resolve_callpulse_user`；`routes/activity.py` 新增 `POST /api/v1/callpulse/bind`；`core/constants.py` 增加默认 `CALLPULSE_UPLOAD_CONFIG`（slots=`11:00,15:00,18:00`、工作时段 `09:30–18:30`）。
- 验证：`pytest tests/test_callpulse_integration.py -q` 覆盖成功、未关联、停用、非法手机号、限流。

### T2 SaaS：仅今日上报接口

- 范围：新增 `POST /api/v1/callpulse/reports`；严格 `date == 服务端今天`，校验 `slot` 属于配置；复用 `sync_call_pulse` 最大聚合语义；旧 `/api/v1/reports` 保持兼容。
- 验证：新增用例覆盖今天成功、昨天/未来 400 `DATE_NOT_TODAY`、非法 slot、重复 slot 不累加、多 slot 取最大值、API Key 401/403；原 `tests/test_activity_report.py` 全过。

### T3 CallPulse：构建期配置与网络客户端

- 范围：`app/build.gradle.kts` 注入 `SAAS_BASE_URL` / `SAAS_API_KEY`（环境变量/属性，不入库）；`ReportClient` 新增 `bind` / `sendTodayReport` 及错误码映射；`scripts/release.ps1` 增加密钥缺失阻断。
- 验证：`.\gradlew.bat :app:testDebugUnitTest` 新增 `ReportClientTest` 用例；无密钥时 Release 脚本明确失败。

### T4 CallPulse：仅今日上传与队列清理

- 范围：新增 `domain/TodayOnlyPolicy.kt`；`ReportWorker` 删除历史补发循环；`PrefsHelper` 清理旧 pending、跨日丢弃；服务端 `DATE_NOT_TODAY` 不重试。
- 验证：单测覆盖跨日丢弃、旧队列清理；旧版本升级模拟不发送昨天数据。

### T5 CallPulse：安装/更新自动引导与设置页简化

- 范围：新增 `SetupGuidePolicy` + `SetupGuideActivity`；`MainActivity` 按版本号自动触发首次安装/更新引导；首页上报卡片改只读状态；删除设置页服务器/令牌/模式/群机器人/时段配置，旧账号像手机号时预填。
- 验证：`SetupGuidePolicyTest` 覆盖首次安装/更新缺权限/更新齐全/已绑定；`.\gradlew.bat :app:testDebugUnitTest :app:ktlintCheck :app:lintDebug :app:assembleDebug` 通过。

### T6 CallPulse：三节点自动化调度（WorkManager 主引擎 + 精确闹钟加速 + 自愈）

- 范围：
  - 每个节点一个 24h `PeriodicWorkRequest`（唯一名 `callpulse_periodic:<slot>`、UPDATE、网络约束、退避、slot inputData）
  - 有精确闹钟权限时加 `setExactAndAllowWhileIdle`，无权限降级 `setAndAllowWhileIdle`，不强制弹授权
  - `BootReceiver` 覆盖开机/更新/时间/时区重排；`MainActivity.onResume` 检查今日缺失节点并按今日累计补报
  - `ReportWorker` 记录每 slot 今日成功状态，同 slot 不重复、跨日丢弃
  - 引导页精确闹钟与小米自启动/省电作为「可选提高准时率」项
- 验证：单测覆盖 3 节点解析、旧节点取消、今日缺失节点判定；真机（小米）验证杀进程/重启/更新后下一节点能触发且不会跨日补传。

### T7 双端联调验收

- 范围：配置测试环境 API Key，安装 Debug APK 绑定测试账号，手动触发 3 个节点（或改系统时间），确认 SaaS「运营概览 → 今日数据」展示今日电话量与三节点留痕；验证历史日期被拒。
- 验证：按 PRD 第 8 节 Given-When-Then 逐条走查；服务端与 App 测试命令全绿。

### T8 文档与发布

- 范围：同步 `AGENTS.md`、`docs/architecture.md`、`docs/feishu-automation.md`（移除旧模式说明或标为历史）、`docs/manual-test-checklist.md`；升级版本号并走 `scripts/release.ps1`（注入新 `SAAS_API_KEY`，旧令牌在 SaaS 侧轮换）。
- 验证：文档中无旧地址/旧密钥/错误默认模式；Release APK 可完成一次真实绑定与今日上报。
