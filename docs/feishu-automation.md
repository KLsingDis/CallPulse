# 每日外呼量自动写入飞书

目标：每台手机在每天 18:30 把当天去电数量写入飞书月度日报，并在每月 25 日新表生成后自动切换。支持两种上报方式：

- **方案 A（兼容旧版，服务端默认关闭）**：App → 飞书群自定义机器人 webhook → 自建应用机器人事件订阅 → 云服务器写表。群消息无法证明发送者身份，不建议把群机器人作为数据写入通道；如需启用，必须配置 `FEISHU_BOT_INGEST_ENABLED=true`、`FEISHU_VERIFICATION_TOKEN` 与 `FEISHU_BOT_CHAT_ID`。
- **方案 B（推荐默认）**：App → 云服务器 API（HTTPS + 按人/设备独立令牌）→ 写表。

两种方式最终都落到同一张月度日报，服务端逻辑和“每月自动切表”完全一致。

## 1. 数据流

方案 A（群机器人）：

```text
Android App（谢志成/吴海娟手机）
   │  18:30 读取本机通话记录，按现有短号过滤 + 去重规则统计去电数
   │  HTTPS POST 自定义机器人 webhook
   │  text: [callpulse] {"person":"谢志成","date":"2026-11-04","outgoing":57,...}
   ▼
飞书群“外呼数据同步”（只放两个机器人）
   │  自定义机器人把消息发到群里
   │  自建应用机器人通过 im.message.receive_v1 收到这条机器人消息
   ▼
云服务器（server/，FastAPI + SQLite）
   │  校验消息、幂等 upsert (person, date)，失败自动退避重试
   │  按“上报日期所在月份”查找飞书文档
   ▼
飞书知识库：2026年11月日报
   ├─ 谢志成  → 第 5 行（11-04），AG 列“电话量”
   └─ 吴海娟  → 第 5 行（11-04），AG 列“外呼量”
```

方案 B（服务器 API）：

```text
Android App → HTTPS POST /api/v1/reports → 云服务器 → 飞书月度日报
```

“总表”里的外呼量本来就是用公式引用各人工作表的 `AG` 列，所以只写个人表，总表会自动更新。

## 2. 飞书开放平台

现有自建应用已经能读写这张表，可以直接复用 `E:\代码块\claw\config\feishu.json` 里的 `app_id`、`app_secret`。

如果以后重新建应用，需要：

1. 在 [飞书开放平台](https://open.feishu.cn/app) 创建企业自建应用。
2. 开通权限：
   - `wiki:wiki:readonly`（或 `wiki:node:retrieve`）：列出知识库节点。
   - `sheets:spreadsheet`：读写电子表格。
3. 发布应用版本，并让管理员审核通过。
4. 把应用加入该知识库：知识库 → 更多 → 成员管理 → 添加应用 → 给予可编辑/可管理权限。
5. 确认应用能读到“2026年11月日报”，并能写入个人工作表。

文档链接里的知识库节点 token 只在本地部署时填写到 `.env`；服务端会先调用 `wiki/v2/spaces/get_node` 换成真正的 `spreadsheet_token`，所以配置里填 wiki token 或表格 token 都可以。仓库与文档不再保存真实知识库标识。

### 群机器人模式额外配置

如果走“App → 群机器人 → 事件订阅”方案，还需要：

1. 在应用能力里开启“机器人”。
2. 权限管理里开通 `im:message.group_msg.include_bot:read`（接收群内用户和其他机器人发送的消息）。这是敏感权限，仅用于内部应用。
3. 事件与回调 → 订阅方式选择“将事件发送至开发者服务器”：
   - 请求地址：`https://你的域名/api/v1/feishu/events`
   - 订阅事件：`im.message.receive_v1`（接收消息）
   - Verification Token：填到服务器 `.env` 的 `FEISHU_VERIFICATION_TOKEN`
   - Encrypt Key：留空
4. 发布应用版本，并把应用机器人拉进“外呼数据同步”群。
5. 在群里添加一个自定义机器人，复制 webhook 地址填到 App。

## 3. 部署服务端

### 3.1 准备

云服务器需要：

- 一个域名（推荐），DNS A 记录指向服务器公网 IP。
- 开放 80/443 端口。
- 安装 Docker 和 Docker Compose；或者 Python 3.12。

没有域名时，测试阶段可以用 `你的公网IP.sslip.io`，Caddy 也能自动签发证书。

### 3.2 上传并配置

```bash
scp -r server root@你的服务器:/opt/callpulse
cd /opt/callpulse
cp .env.example .env
nano .env
```

`.env` 至少修改：

```dotenv
DOMAIN=call.example.com
# 推荐按人/门店独立签发，例如：token1:谢志成,token2:吴海娟
REPORT_TOKENS=用 openssl rand -hex 32 生成:姓名
REPORT_TOKEN=                      # 旧共享令牌仅在未配置 REPORT_TOKENS 时生效
ALLOW_SHARED_REPORT_TOKEN=false
ADMIN_TOKEN=用 openssl rand -hex 32 生成    # 查状态/重试/审计
ADMIN_IP_ALLOWLIST=                # 可选：限制管理接口来源 IP
FEISHU_APP_ID=cli_xxx
FEISHU_APP_SECRET=xxx
FEISHU_WIKI_SPACE_ID=<你的知识库 space_id>
FEISHU_WIKI_PARENT_NODE_TOKEN=<月度日报父节点 node_token>
```

如果只走群机器人模式，`REPORT_TOKEN` 可以随便填一个占位值；还需要在后面的“群机器人模式额外配置”里填 `FEISHU_VERIFICATION_TOKEN`。

知识库和父节点需要在服务器 `.env` 里按实际文档填写（不在仓库保存真实值）：

```dotenv
FEISHU_WIKI_SPACE_ID=<你的知识库 space_id>
FEISHU_WIKI_PARENT_NODE_TOKEN=<月度日报父节点 node_token>
FEISHU_DOC_TITLE_REGEX=(?P<year>[0-9]{4})年(?P<month>[0-9]{1,2})月
```

如果希望复用 `claw` 项目的月度登记表，可以再填：

```dotenv
FEISHU_TARGETS_FILE=/opt/claw/config/feishu_targets.json
```

### 3.3 启动

```bash
docker compose up -d --build
docker compose logs -f api
```

验证：

```bash
curl https://call.example.com/healthz
# {"ok":true,...}
```

### 3.4 检查飞书文档和单元格

```bash
docker compose exec api python -m app.cli discover --date 2026-11-03
docker compose exec api python -m app.cli inspect --date 2026-11-03 \
  --person 谢志成 --person 吴海娟
```

正常输出类似：

```text
[OK] 谢志成: 工作表=谢志成 单元格=AG5 布局=long 当前值=57
[OK] 吴海娟: 工作表=吴海娟 单元格=AG5 布局=long 当前值=50
```

看到 `[OK]` 就说明文档发现、工作表匹配、日期行匹配都正确。

### 3.5 不使用 Docker

```bash
cd /opt/callpulse
python3.12 -m venv .venv
. .venv/bin/activate
pip install -r requirements.txt
cp .env.example .env
# 编辑 .env，DATABASE_PATH 改成绝对路径
uvicorn app.main:app --host 127.0.0.1 --port 8000
```

前面用 Nginx 或 Caddy 做 HTTPS 反向代理到 `127.0.0.1:8000`。生产环境建议用 systemd 托管：

```ini
[Unit]
Description=CallPulse Feishu Sync
After=network.target

[Service]
WorkingDirectory=/opt/callpulse
EnvironmentFile=/opt/callpulse/.env
ExecStart=/opt/callpulse/.venv/bin/uvicorn app.main:app --host 127.0.0.1 --port 8000
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
```

```bash
systemctl daemon-reload
systemctl enable --now callpulse-sync
```

## 4. 手机 App 配置

1. 构建并安装新版 APK：

   ```powershell
   .\tools\gradle-8.4\bin\gradle.bat :app:assembleDebug
   ```

   输出：`app/build/outputs/apk/debug/app-debug.apk`

2. 打开 App，进入“统计设置”下方的“自动上报到飞书”：

   - 姓名：必须和工作表名完全一致，例如 `谢志成`、`吴海娟`。
   - 打开“每天 18:30 自动上报”，点“保存”。
   - 按提示授予“精确闹钟”权限。

3. 小米手机额外设置：

   - 设置 → 应用设置 → 应用管理 → 今日通话统计 → 自启动：允许。
   - 省电策略：无限制。
   - 最近任务里给 App 加锁（可选，但更稳）。

### 4.1 方案 A：飞书群机器人（兼容旧版，服务端默认关闭）

App 默认改为服务器 API 模式；群机器人模式仅作为兼容能力保留，服务端默认拒绝该入口（`FEISHU_BOT_INGEST_ENABLED=false`）。如确需临时启用，按下面步骤配置，并确保群里只放机器人。

1. 在飞书里新建一个群，例如“外呼数据同步”。**只放两个机器人，不拉人**，这样不会有人收到消息打扰。
2. 群设置 → 群机器人 → 添加机器人 → **自定义机器人**，复制它的 webhook 地址。安全设置建议选“自定义关键词”，关键词填 `[callpulse]`；不要选“签名校验”（App 没有实现签名）。
3. 把自建应用机器人也拉进这个群（应用需要先开启“机器人”能力）。
4. 飞书开放平台 → 该应用 → 权限管理，开通：
   - `im:message.group_msg.include_bot:read`：接收群内用户和其他机器人发送的消息。
   - 这是敏感权限，仅用于内部应用；如果只想接收 @ 机器人的消息，可改用 `im:message.group_at_msg.include_bot:readonly`，但自定义机器人 webhook 需要能 @ 到它。
5. 飞书开放平台 → 事件与回调：
   - 订阅方式：将事件发送至开发者服务器。
   - 请求地址：`https://你的域名/api/v1/feishu/events`
   - 订阅事件：`im.message.receive_v1`（接收消息）。
   - Verification Token：复制到服务器 `.env` 的 `FEISHU_VERIFICATION_TOKEN`。
   - Encrypt Key：**留空**（当前服务不解密加密事件）。
6. 服务器 `.env` 增加：

   ```dotenv
   FEISHU_BOT_INGEST_ENABLED=true
   FEISHU_VERIFICATION_TOKEN=飞书事件订阅里的 Verification Token（必填）
   # 必填
   FEISHU_BOT_PREFIX=[callpulse]
   # 必填：只接受这个群：chat_id 为 oc_ 开头
   FEISHU_BOT_CHAT_ID=oc_xxx
   # 可选：配置后校验飞书请求签名
   FEISHU_ENCRYPT_KEY=
   FEISHU_BOT_ALLOW_USER=false
   ```

7. 重启服务：

   ```bash
   docker compose up -d --build
   ```

8. App 里保持“通过飞书群机器人发送”打开，填入自定义机器人的 webhook 地址，保存并点“立即上报”。

9. 验证：

   ```bash
   docker compose logs -f api
   ```

   应看到 `飞书机器人收到上报 ...`，随后飞书对应单元格更新。

> App 里的“已提交”只代表消息已经发到飞书群，不代表已经写进表格；最终以服务器日志和表格为准。如果群里有消息但日志没有“飞书机器人收到上报”，检查事件订阅、权限和机器人是否在群里。

> 为什么不是“直接让 bot 写表”：自定义群机器人 webhook 只能发消息，不能接收 App 的 POST。这里是由**同一个群里的自建应用机器人**通过 `im.message.receive_v1` 事件收到那条消息，再由服务器写表。自定义机器人是“发送方”，自建机器人是“接收方”。

### 4.2 方案 B：服务器 API（保留的直连方式）

如果不想经过群消息，可以关掉“通过飞书群机器人发送”，改填：

- 服务器地址：`https://你的域名`（Release 只允许 HTTPS）
- 上报令牌：服务器 `.env` 里 `REPORT_TOKENS` 分配给该员工的令牌；使用旧 `REPORT_TOKEN` 时服务端仍兼容（未配置 `REPORT_TOKENS` 或显式 `ALLOW_SHARED_REPORT_TOKEN=true`）
- 姓名必须与令牌绑定的姓名一致，否则服务端会拒绝

然后点“立即上报”，检查：

```bash
curl -H "X-Admin-Token: 你的ADMIN_TOKEN" \
  "https://你的域名/api/v1/admin/status?date=2026-11-03"
```

应能看到 `synced_at` 不为空；飞书对应单元格也会更新。

> 自动上报默认关闭，只有手动打开并保存后才发送。发送内容只有姓名、日期、去电数、来电数、设备标识和 App 版本，不包含号码和通话记录明细。


## 5. 每月新表如何自动切换

服务端**不写死表格 token**，每次同步都按上报日期计算月份：

1. 取日期所在月份，例如 `2026-12`。
2. 在 `.env` 配置的知识库父节点（`FEISHU_WIKI_PARENT_NODE_TOKEN`）下列出所有子文档。
3. 匹配标题里的 `年 + 月`，例如 `2026年12月日报`。
4. 取该文档的 `obj_token`，再按人员名找 `谢志成` / `吴海娟` 工作表。
5. 在个人表里找 `日期` 列中对应的行，写 `外呼量`（没有则写 `电话量`）列。

因此：

- 11 月 25 日生成了 `2026年12月日报`，11 月 25–30 日的上报仍然写 11 月表。
- 12 月 1 日的上报自动切到 12 月表。
- 26 日以后才创建下月表也没关系，创建后下一轮重试会自动找到。

如果新文档**不在同一个父节点**，或者标题不含年月，有两种兜底：

```bash
# 手工登记某个月的表格 token
curl -X POST "https://call.example.com/api/v1/admin/register-doc" \
  -H "X-Admin-Token: 你的ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"month":"2026-12","spreadsheet_token":"新表格token","title":"2026年12月日报"}'
```

或者让生成月表的程序在创建后调用上面的接口；也可以维护一个 `feishu_targets.json` 并配置 `FEISHU_TARGETS_FILE`。

## 6. 失败重试与告警

- App 端：18:30 精确闹钟 + WorkManager 兜底 + 本地离线队列；失败自动重试。
- 服务端：写飞书失败按 30 秒、2 分钟、10 分钟、30 分钟、1 小时退避重试。
- 每天 21:00 会把当天记录重新写一遍，修正白天可能的遗漏。
- 配置 `FEISHU_ALERT_WEBHOOK`（飞书群机器人 webhook）后，文档找不到、人员工作表找不到、写入失败会发群消息。

服务端接口：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `POST` | `/api/v1/reports` | 手机上报，Bearer token |
| `POST` | `/api/v1/feishu/events` | 飞书机器人事件订阅回调（`im.message.receive_v1`） |
| `GET` | `/api/v1/ping` | 手机连通性测试 |
| `GET` | `/api/v1/admin/status?date=` | 查看某天入库/同步状态 |
| `POST` | `/api/v1/admin/sync?date=` | 立即重写某天 |
| `GET` | `/api/v1/admin/doc?date=` | 查看当天解析到的文档和工作表 |
| `POST` | `/api/v1/admin/register-doc` | 手工登记某月表格 |

管理接口都要带 `X-Admin-Token`。

## 7. 常见问题

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| 手机提示 `HTTP 401` | 上报令牌不一致或共享令牌被禁用 | 检查 App 令牌与 `.env` 的 `REPORT_TOKENS`；旧 `REPORT_TOKEN` 需未配置 `REPORT_TOKENS` 或显式允许共享 |
| 手机提示 `HTTP 403` | 姓名与令牌绑定不符 | 让姓名与 `REPORT_TOKENS` 中该令牌绑定的姓名完全一致 |
| 手机提示 `cleartext not permitted` | 正式版用了 `http://` | 换成 HTTPS；Debug 包才允许 HTTP |
| 服务端日志 `131006 permission denied` | 应用没有知识库/文档权限 | 把应用加入知识库成员，给可编辑权限 |
| `没有找到人员 xx 对应的工作表` | App 姓名和工作表名不一致 | 改成完全一致，或改工作表名 |
| `表头中没有找到 M 月 D 日对应的列` | 新表没有该日期行 | 检查个人表 B 列日期，必要时手工补行 |
| `wrong range=...` | 单单元格范围写法不对 | 代码已使用 `AG5:AG5`，不要改回 `AG5` |
| 18:30 没上报 | 小米省电/自启动限制，或未给精确闹钟 | 开自启动、无限制省电、允许精确闹钟 |
| 18:30 上报了但飞书没变 | 服务端写入失败 | 看 `docker compose logs -f api`，或查 `/admin/status` |
| 群里没有出现上报消息 | webhook 地址错，或自定义机器人安全设置不匹配 | 检查 webhook；关键词设为 `[callpulse]`，不要开签名校验 |
| 群里有消息但服务器没收到 | 事件订阅没配好，或自建机器人不在群里 | 检查请求地址、`FEISHU_VERIFICATION_TOKEN`、`im.message.receive_v1`，并把自建机器人拉进群 |
| 自建机器人收不到另一个机器人的消息 | 缺少接收机器人消息的权限 | 开通 `im:message.group_msg.include_bot:read`（或 `group_at_msg.include_bot`） |
| 事件回调返回 400 encrypted event | 开了 Encrypt Key | 在飞书事件订阅里清空 Encrypt Key，或后续改用长连接 |
| 真人发消息没反应 | 默认只接受机器人消息 | 临时把 `FEISHU_BOT_ALLOW_USER=true` 做测试，生产保持 false |

## 8. 安全注意

- 飞书 `app_secret`、知识库/父节点标识只放在服务器 `.env`，绝不能打进 APK 或提交到仓库。
- 不建议使用群机器人 webhook 上报数据：webhook 地址等同于“向群发消息”的凭证，且群消息无法证明发送者身份。需要保留时只放机器人、不要把 webhook 随 APK 分发。
- `server/.env`、`server/data/` 已加入 `.gitignore`；`.env` 权限建议 `chmod 600`。
- 手机与服务器/飞书之间必须 HTTPS；服务端默认拒绝 `http://` 上报（Debug 构建除外）。令牌用随机长字符串，按人/门店独立签发。
- 服务端默认开启请求体上限与基础限流、屏蔽内部异常回显、日志脱敏；管理接口建议配合 `ADMIN_IP_ALLOWLIST`，未配置 `ADMIN_TOKEN` 时自动关闭。
- 建议定期轮换 `REPORT_TOKENS` / `ADMIN_TOKEN` 与飞书凭证；设备丢失/员工离职时立即更换对应令牌。
- 服务端只保留上报聚合计数，不存储号码与通话明细；表格里已有的历史数据不会被清空，服务端只覆盖“人员 + 日期”对应的外呼量单元格。
