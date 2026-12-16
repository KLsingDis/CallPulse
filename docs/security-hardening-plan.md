# CallPulse 安全加固计划（从第一性原理出发）

> 目标：即使 APK 被第三方拿到、反编译、抓包、重打包，攻击者也无法借此攻击服务器、伪造或覆盖数据、读取他人数据或拖垮服务。
> 前提：**APK 是公开可读的二进制**，不能把任何秘密的安全寄托在 APK 里。

## 1. 第一性原理：信任边界与不变量

### 1.1 信任边界

| 对象 | 信任级别 | 含义 |
| --- | --- | --- |
| 服务器、飞书应用凭证、数据库、.env | 可信 | 唯一执行认证/授权/限流/审计的地方 |
| APK 与客户端设备 | 不可信 | 可被逆向、改包、抓包、备份提取；客户端校验只能提高门槛 |
| 网络 | 不可信 | 必须 HTTPS；中间人可读可改明文请求 |
| 用户填写的配置/输入 | 不可信 | 服务端必须重新校验，不能信客户端字段 |

### 1.2 安全的根本目标不是“藏好 APK”，而是以下不变量

1. **无凭证不能写入或读取任何业务数据**；凭证只代表「一个设备 / 一个员工 / 一个公司」，可单独吊销，不能跨人越权。
2. **身份由服务端从凭证推导，而不是从请求体里的 `person` 字段相信**。客户端提交的姓名只能作为被校验的字段。
3. **请求可验证、不可重放、不可无限放大**：时间戳/nonce/幂等键/唯一约束/单调更新策略。
4. **资源消耗有上界**：单 IP、单设备、单接口的请求体积、频率、批量、日期窗口、超时都有上限；任一凭证被盗不能拖垮服务或刷爆飞书/腾讯文档配额。
5. **服务端不泄露超出身份所需的数据和内部细节**：错误不回显堆栈/SQL/路径，健康检查不暴露内部状态，日志脱敏。
6. **静态数据与备份最小化并受保护**：只上报聚合计数；设备端/服务端/日志/备份都不得多余保存或明文扩散敏感信息。
7. **密钥不进入 APK、仓库、公开文档、日志**，能够轮换；所有依赖密钥的接口 **fail-closed**（未配置就拒绝，而不是放行）。
8. **行为可检测、可追溯**：脱敏审计、异常告警，出现泄露有吊销与应急预案。

### 1.3 攻击面与典型攻击者

- 拿到 APK 的普通人 / 离职员工 / 竞争对手 / 自动化脚本
- 能反编译、改包、抓包、重放、扫描公网端口的攻击者
- 能拿到旧设备或旧配置（token/webhook）的人
- 网络中间人（明文 HTTP、弱 TLS 配置）
- 误配置与数据泄露：日志、备份、公开 Release、文档、Git 历史

## 2. 现状审计（基于当前代码）

### 2.1 已经做对的部分

- 飞书 App Secret 只在服务端 `.env`，未嵌入 APK；README 明确禁止嵌入。
- 上报内容主要是 `person / date / outgoing / incoming / device_id / app_version / reported_at`，**不上传号码与通话明细**。
- `server/` 支持 Bearer token + `secrets.compare_digest` 比较；`ReportIn` 有长度/范围/未来日期校验。
- `server/` API 只 `expose` 给容器网络，由 Caddy 暴露 80/443。
- Release 开启 R8 混淆与资源压缩；签名密码只从环境变量读取，keystore 不入仓。
- `server/team-upload/` 骨架已有「员工 + 设备绑定 + 签名 token + 设备校验」的方向。

### 2.2 关键缺口（按风险排序）

| 级别 | 位置 | 问题 | 后果 |
| --- | --- | --- | --- |
| 高 | `server/app/main.py`、`server/.env.example` | 所有设备共享单个静态 `REPORT_TOKEN`；服务端信任请求体 `person`，可直接覆盖任意人任意日期的记录；无设备/人员绑定、无幂等/防重放、无限流 | token 一旦泄露（APK 配置界面明文可见、设备丢失、抓包、备份提取），任何人都能批量伪造/覆盖全员报表、刷爆数据库与日志 |
| 高 | `server/app/bot_events.py`、`docs/feishu-automation.md` | 群机器人模式下服务端从文本消息的 `person` 字段认定身份；`FEISHU_VERIFICATION_TOKEN` 为空时直接放行；未验证飞书签名/Encrypt Key；chat_id 可留空；日志直接打印姓名/数量 | 知道群 webhook 或能向群发消息/伪造事件回调的人可伪造他人上报；攻击者也可刷事件接口 |
| 高 | `server/team-upload/app/routes/device.py` | 注册接口无认证；邀请码可选；「换机」只凭公司码 + 姓名 + 工号即可把旧设备顶掉并绑定新设备，无管理员/旧设备确认 | 知道公司码与同事姓名工号即可接管员工身份、拿到 token 与公司配置（含 `docUrl`）；也可批量注册制造垃圾数据 |
| 高 | `server/team-upload/app/routes/oauth.py`、`health.py` | `/oauth/callback` 公开展示授权 code；`/health` 暴露队列、token 剩余天数、腾讯配置状态；`device/register` 后可返回 `docUrl` | 侦察与授权码泄露风险；文档若公开可被直接查看 |
| 中 | `server/app/main.py`、`Caddyfile`、`docker-compose.yml` | 无请求体大小限制、无超时/限流、无限速注册；500 处理器直接返回 `str(exc)`；Caddy 无安全头/访问日志脱敏；admin 接口仅靠 token 无 IP 限制 | 信息泄露、慢速/大包/高频请求耗尽资源、admin token 泄露后无第二道防线 |
| 中 | `app/src/main/AndroidManifest.xml`、`PrefsHelper.kt`、`MainActivity.kt` | `android:allowBackup="true"`；token/webhook/待上报 payload 明文存 SharedPreferences；设置页直接回显 token 明文；Release 未显式 `dataExtractionRules` | adb 备份/云备份/root 可提取凭证与含姓名的统计数据；肩窥/截图泄露 token |
| 中 | `app/.../net/ReportClient.kt`、`app/src/debug/AndroidManifest.xml` | 客户端允许 `http://`（debug 清单放开明文，release 靠系统默认阻断）；未强制 HTTPS；无证书固定策略说明 | 误配置时降级到明文或指向恶意地址；设置项可被替换为攻击者服务器 |
| 中 | 文档 / Release / Git | docs 与 `.env.example` 含真实知识库/父节点等基础设施标识；Gitee Release 公开分发 APK；需确认历史 commit/Release 未带凭据 | 降低攻击者侦察成本；若曾把带 token 的配置随包分发则等于公开凭证 |
| 低 | `server/team-upload/app/routes/uploads.py`、`auth.py` | 设备 token 30 天固定有效期、仅靠 DB 状态/device_id 吊销；客户端自报 `deviceId` 可伪造；`clientId` 全局唯一性未绑定员工 | 凭证盗用窗口长；可抢注/碰撞 clientId 干扰幂等 |

## 3. 解决方案设计

### 3.1 身份与凭证：从「共享静态 token」升级为「每设备可吊销凭证」

**首选方案（推荐，team-upload 方向扩展）：**

1. 管理员按公司预建员工名册或签发**一次性、限时、限次邀请码**；App 首次绑定需同时提供邀请码 + 姓名/工号，服务端完成绑定或进入管理员待审批。
2. 设备首次在 **Android Keystore** 中生成不可导出的硬件支持密钥对（或生成 256-bit 随机设备密钥并用 Keystore 加密保存）；注册时上报公钥/设备标识，服务端签发短期 access token + 可轮换 refresh/device 凭证，服务端只存凭证的哈希（argon2/bcrypt/scrypt）。
3. 后续请求使用「设备私钥签名 + 时间戳 + nonce + 请求体摘要」（或短期 JWT 绑定设备公钥），服务端校验签名、nonce 窗口、设备状态，**从凭证推导 employee/company**。
4. 吊销粒度到设备：管理员可停用设备、员工、公司；换绑必须旧设备确认或管理员审批，不能仅凭姓名+工号覆盖 `device_id`。
5. 过渡简化版（可先上）：每个员工一枚独立随机 token（服务端哈希存储），服务端将 token 绑定到 person；禁止跨人写入；支持轮换、限流、吊销。仍比全局 token 安全得多，但无法防设备内提取后的重放，需配合限流与监控。

**原则：** 任何写接口都不再接受「请求体说了算」的 person；`person` 必须等于凭证绑定身份（或由服务端映射）。

### 3.2 传输与协议加固

- 客户端与反向代理只允许 HTTPS；`ReportClient` 拒绝非 `https://` 目标（除 debug 本地调试构建），设置页校验并提示。
- Caddy/Nginx：TLS 1.2+、HSTS、安全响应头、请求体大小上限（如 16 KB）、连接/读超时、访问日志脱敏与轮转、按接口限流。
- 客户端证书固定（pinning）可作为辅助威慑，但必须设计备用 pin 与灰度，不能作为唯一防线；默认系统 CA 校验必须保留。
- API 协议约定：JSON 严格 schema、Content-Type 限制、批量上限、字段长度/范围/日期上限（仅允许当前日与有限补传窗口）、统一错误码，不回显内部异常。

### 3.3 服务端防滥用与数据保护

- **认证/授权**：所有业务接口默认拒绝；admin 接口独立 token/内网/IP allowlist/可选 2FA，默认关闭或仅绑定管理网；生产环境不暴露 team-upload 的多余调试路由。
- **限流与配额**：按 IP、设备、员工、接口分层 token bucket；429 带 Retry-After；登录/注册/补传单独更低配额；拦截超长/超大/异常频率。
- **幂等与防篡改**：`clientId` 唯一约束并绑定 employee；同一人同日同 slot 只允许单调更新或按捕获时间比较；写库与飞书/腾讯文档调用解耦为队列，避免请求路径被当放大器；所有写入留审计（actor、来源、旧值→新值、时间、IP 哈希）。
- **数据最小化与静态保护**：`/api/v1/admin/status` 只返回必要字段；`device_id` 可哈希/截断存储；日志不打印明文姓名、设备 ID、token、请求头；SQLite 文件权限 600，部署在加密卷/加密备份，设保留清理；飞书/腾讯文档只授权最小范围并定期审计共享权限。
- **fail-closed**：`REPORT_TOKEN`/`ADMIN_TOKEN`/`FEISHU_VERIFICATION_TOKEN`/`SECRET_KEY` 为空时拒绝启动或关闭对应路由；不再出现「未配置就放行」。
- **错误处理**：统一 `{ok:false, error:{code,message}}`，500 只返回通用信息，细节仅进受控日志。
- **bot 事件回调**：要么下线数据写入用途（推荐，改为只通知），要么启用飞书 Encrypt Key + 签名校验、固定 chat_id、只接受机器人消息、对 verification token 做恒定时间比较且必须配置、限制频次与体积；**即便通过校验，也不把消息里的 person 当可信身份**。

### 3.4 客户端最小化与泄露面收敛

- `android:allowBackup="false"` + `dataExtractionRules`（Android 12+）排除预设计划；token/设备密钥不入可备份的 SharedPreferences。
- 凭证存 `EncryptedSharedPreferences` 或 Keystore 加密；设置页不再回显 token 明文（显示掩码，只允许覆盖输入）；待上报队列只保留必要字段并限制数量。
- 移除未使用的飞书 webhook 模式或将其降级为纯通知；下线后删除设置页 webhook 配置，不把群机器人 URL 当作上报通道。
- 继续使用 R8/资源压缩；Release 校验 `debuggable=false`、无测试入口、无日志打印敏感信息；签名校验/反调试仅作告警威慑，不承担安全职责。
- 不内置任何服务器地址/凭据；如果分发流程曾预置配置，改为安装后一次性手动/管理员配置，且按门店单独凭证。
- 可选降低 Android 恶意环境风险：检测 root/模拟器用于提示不影响功能；不过主要防线仍在服务端。

### 3.5 运维、发布与应急

- `.env` 权限 600、不入仓、不在聊天/文档粘贴真实值；定期轮换飞书/腾讯凭证、admin token、设备凭证；准备一键吊销脚本。
- 公网仅开放 80/443；SSH 限制来源/密钥登录；服务器与依赖补丁；定期依赖漏洞扫描与 SBOM。
- 监控告警：401/403/429 突增、单凭证多 IP、跨地高频、异常 person/日期覆盖、新设备注册、飞书写入失败/配额、DB 体积异常。
- 发布流程：Gitee Release 只放不含配置的 APK，附 SHA-256（已有）；keystore 离线备份；构建前自动化扫描 APK/仓库是否含硬编码 URL、token、secret、debug 包。
- 数据泄露/凭证泄露应急手册：立即吊销/轮换、保留日志、通告受影响门店、修复复核、复盘。
- 当前仓库同时存在 `server/`（飞书同步）与 `server/team-upload/`（团队上报骨架）：**确定唯一主路线，下线未使用的服务端**，避免两套攻击面和两套身份模型。

## 4. 分阶段实施计划

### P0：立即止血（先做小改动、高风险清零）

1. **清点与轮换密钥**：扫描仓库/历史/Release/文档确认无真实 secret；轮换现有 `REPORT_TOKEN`、`ADMIN_TOKEN`、飞书 App Secret、曾分发的群 webhook；脱敏 docs 中不必要的基础设施标识。
2. **服务端 fail-closed 与最小暴露**：未配置 token 时拒绝启动/503；admin 路由默认关闭或 IP allowlist；500 不回显异常；关闭/下线不用的服务与路由；`/healthz` 只返回极简存活；`team-upload` 的 `/oauth/callback`、`/health` 收紧或移除。
3. **立即收紧 bot 模式**：要求配置 `FEISHU_VERIFICATION_TOKEN` 与 chat_id 且恒定时间比较；短期内停止通过群消息写入数据（或至少只接受配置好的群且记录高危告警）；唯一可信写入改为带凭证的 server API。
4. **基础防滥用**：Caddy/Nginx 加请求体上限、超时、安全头、限流；FastAPI/Flask 增加全局请求大小与基础按 IP/token 频率限制；admin 与上报路径隔离。
5. **APK 止血**：`allowBackup=false` + `dataExtractionRules`；token 使用 Keystore 加密存储且设置页掩码显示；`ReportClient` 强制 HTTPS；确认 Release 无明文配置与调试开关。
6. **发布检查**：确认公开 APK 不含任何预置服务地址/凭据；配置由门店单独录入。

**P0 验收**：未配置密钥的攻击面全部拒绝；抓包/备份/设置页无法获取明文 token；`grep` 与反编译 APK 无任何 secret；超限请求返回 413/429；admin 从公网不可达。

### P1：结构性加固（身份模型与数据保护）

1. **统一身份模型**：按 3.1 落地每设备凭证/邀请码注册/审批/吊销/换绑确认；服务端从凭证推导身份；`person` 不再可任意指定；兼容期内旧全局 token 设只读或短期退场。
2. **API 契约与校验**：完善 `ReportIn`/注册/补传的严格 schema、日期窗口、批量与字段上限；幂等键绑定员工；单调覆盖/审计留痕；写库异步队列解耦外部文档调用。
3. **限流与审计**：分层限流、异常检测、脱敏审计表、日志轮转与集中查询；错误响应统一。
4. **数据保护**：DB/备份加密与权限、设备 ID 哈希化、日志去除姓名/设备 ID、文档分享权限最小化；`team-upload` 注册接口邀请码强制+一次性+限次、健康与回调收紧、token 存储哈希与吊销。
5. **客户端加固**：EncryptedSharedPreferences/Keystore、待上报数据最小化、移除 webhook 模式或仅通知、可选 pinning 方案评估、Release 构建校验脚本。

**P1 验收**：使用旧设备/被盗凭证无法覆盖他人数据且可被吊销；重放/跨人/超限/大包测试全部失败；日志和备份无明文敏感信息；注册无法凭姓名工号接管他人设备。

### P2：持续验证与运营

1. **攻击模拟回归**：把“拿到 APK”场景固化为测试用例——逆向查 secret、抓包重放、改包指向恶意服务器、备份提取、伪造 bot 事件、越权 admin、高频/大包/慢速、过期/吊销凭证、并发幂等冲突。
2. **监控与告警演练**：401/429/异常写入/新设备/同步失败告警；定期轮换密钥、备份恢复演练、依赖与容器扫描、SBOM。
3. **发布与文档治理**：发布前 secret/APK 扫描、签名与 keystore 管理、CI 权限最小化；文档不再放真实基础设施标识；明确主服务端并下线废弃服务。

## 5. 验证矩阵（完成定义）

| 场景 | 期望结果 |
| --- | --- |
| 反编译 Release APK / 搜索仓库 | 无服务器 secret、admin token、飞书/腾讯 secret、硬编码凭据 |
| 无凭证/错误凭证/过期凭证/已吊销凭证调用写接口 | 401/403，统一错误信息，不泄露内部细节 |
| 用 A 设备凭证提交 B 员工数据 | 拒绝；身份由服务端凭证决定 |
| 重放旧请求 / 重复 clientId / 并发同 slot | 幂等或拒绝，不重复写表、不覆盖为回退值 |
| 单 IP/单设备高频、超大 body、超长批量、慢请求 | 413/429/超时/连接上限，不影响其他正常设备 |
| 伪造飞书事件回调（未配置 token/错误 token/非目标群/伪造签名） | 拒绝或忽略，不写库 |
| 未配置关键环境变量启动 | 拒绝启动或对应路由关闭（fail-closed） |
| adb backup / 云备份 / 设置页截图 | 不含 token、设备密钥、待上报数据 |
| Release 包抓包 | 只允许 HTTPS，无明文回退 |
| 公网访问 admin、health、oauth/callback | admin 不可达或 IP 限制；health 无内部细节；callback 不公开 code |
| 服务端日志、备份 | 无明文姓名、设备 ID、token、请求体；权限与保留期受控 |
| 吊销某设备/员工 | 立即失效，无法再上报或读取配置 |

## 6. 取舍与不做的事

- **不把混淆、加壳、签名校验当成安全边界**：它们只增加逆向成本，APK 里的秘密最终可被提取。
- **不引入自研密码学**：使用 HTTPS、Keystore、成熟签名令牌/哈希（argon2/bcrypt/itsdangerous）、反向代理与成熟限流组件。
- **不建议一开始就上复杂 PKI/设备证明**：国内无 GMS 场景 Play Integrity 不可靠；先完成设备凭证 + 服务端零信任，再视风险加硬件密钥签名/证书固定。
- **优先做「服务端不信客户端 + 身份可吊销 + 资源有上限 + 数据最小化」**，这几项收益最大且能立刻落地。

## 7. 执行状态

- **P0/P1 代码层已完成**：客户端备份/明文/Token 加密与掩码、HTTPS 强制、服务端按人/设备令牌绑定、共享令牌默认拒绝、请求体与限流、防重放、日志与错误脱敏、群机器人默认关闭与验签/fail-closed、team-upload 邀请码/换绑/健康/回调/限流收紧、nginx/Caddy 安全配置。
- **P2 已落地**：
  - 攻击回归测试：`server/tests/test_endpoint_security.py`、`server/tests/test_security.py`、`scripts/tests/`、`ReportClientTest`、`ReportPayloadSecurityTest`。
  - 安全事件计数/告警日志 + `GET /api/v1/admin/security`（受保护）；运行手册见 `docs/security-runbook.md`。
  - 发布/CI 门禁：`scripts/security_scan.py`（仓库 + Release 清单 + APK）、`scripts/generate_sbom.py`、`scripts/release.ps1`、`.github/workflows/security-ci.yml` 与现有 Android CI。
- **仍需运维侧执行**：按 `docs/security-runbook.md` 轮换真实凭证、配置监控告警、执行备份恢复演练与依赖/镜像漏洞扫描；`server/team-upload/` 作为未完成骨架不要与 `server/` 同时暴露公网。
