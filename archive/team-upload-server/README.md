# CallPulse Server

团队上报的服务端骨架：App 上报聚合数据 → 服务端排队 → 批量写入腾讯文档在线表格。

- 栈：Python 3.11+ / Flask / SQLite(WAL) / APScheduler
- 部署：Ubuntu + gunicorn + Nginx（见 `../docs/team-upload/06-服务端部署方案.md`）
- 设计依据：`../docs/team-upload/02-腾讯文档接入方案.md`

## 已实现 / 未实现

| 能力 | 状态 |
| --- | --- |
| 设备注册、员工绑定、签名 token | ✅ |
| 配置下发（时段、目标、口径） | ✅ |
| 上报接口（校验、幂等、补传） | ✅ |
| 日汇总（末次快照 / 数据回退标记） | ✅ |
| 写队列（批量、限频、重试、游标） | ✅ |
| 腾讯文档 OAuth（授权码 + refresh） | ✅ |
| `日汇总-YYYY-MM` 自动建表 + 表头 | ✅ |
| 日终汇总、月度建表、对账、Token 刷新定时任务 | ✅ |
| 腾讯文档真实写入联调 | ⏳ 需要 Client ID/Secret 后验证 |
| 管理端页面 / 批量导入员工 | ⏳ 先用 CLI + SQL |
| `daily_row_map` 重建 | ⏳ 见 TODO |
| 多实例部署 | ❌ 仅支持单进程（调度器在进程内） |

## 快速开始（本地）

```bash
cd server
python -m venv .venv
# Windows: .venv\Scripts\activate
# Linux/macOS: source .venv/bin/activate
pip install -r requirements-dev.txt

cp deploy/env.example .env      # 填入 TD_CLIENT_ID / TD_CLIENT_SECRET
python -m app.tools.init_db
python -m app.tools.seed_company \
  --id A --name "A公司" \
  --file-id "300000000\$AAAA" \
  --detail-sheet-id "BB08J2" \
  --doc-url "https://docs.qq.com/sheet/XXXX" \
  --slots "12:00,17:50" \
  --invite-code "a-8f3c"

python -m app.tools.td_auth     # 浏览器授权，粘贴回调 URL
python run.py                   # http://127.0.0.1:8010
```

> Windows 上如果 `zoneinfo` 找不到时区，`tzdata` 已在依赖里，装好即可。
> `$` 在 PowerShell 里需要转义或用单引号。

## 目录

```
server/
├── app/
│   ├── __init__.py        # create_app()
│   ├── config.py          # 环境变量
│   ├── db.py              # sqlite3 + WAL
│   ├── auth.py            # 签名 token + 请求守卫
│   ├── jobs.py            # APScheduler
│   ├── routes/            # device / config / uploads / health / oauth
│   ├── services/          # 腾讯文档客户端、写入器、汇总、对账
│   └── tools/             # 初始化、授权、建表、补跑
├── migrations/schema.sql
├── tests/
├── deploy/                # systemd / nginx / env 模板
└── run.py
```

## API

统一响应：

```json
{ "ok": true, "data": { } }
{ "ok": false, "error": { "code": "TOKEN_INVALID", "message": "登录已失效，请重新绑定" } }
```

| 方法 | 路径 | 鉴权 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/v1/device/register` | 无 | 公司码 + 姓名 + 设备 ID |
| GET | `/api/v1/config` | Bearer | 下发配置 |
| POST | `/api/v1/uploads` | Bearer | 上报，最多 10 条 |
| GET | `/api/v1/uploads?date=` | Bearer | 当日状态 |
| GET | `/api/v1/health` | 无 | 监控 |
| GET | `/api/v1/oauth/callback` | 无 | 显示授权 code |

### 注册

```bash
curl -s http://127.0.0.1:8010/api/v1/device/register \
  -H 'Content-Type: application/json' \
  -d '{"companyCode":"A","name":"张三","employeeNo":"A001","deviceId":"device-0001"}'
```

若公司配置了邀请码（`seed_company --invite-code`），需额外传 `"inviteCode":"a-8f3c"`。

### 上报

```bash
curl -s http://127.0.0.1:8010/api/v1/uploads \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{
    "uploads": [{
      "clientId": "7d1f2c9e-4b1a",
      "date": "2026-11-18",
      "slot": "12:00",
      "capturedAt": "2026-11-18T12:00:03+08:00",
      "outgoing": 36, "incoming": 8,
      "durationSec": 5421, "connected": 30,
      "dedupMinutes": 5, "filterShortNumber": true
    }]
  }'
```

幂等规则：

- `clientId` 重复 → `duplicate`，不重复写表；
- 同一员工、同一天、同一时段再次上报 → 取 `capturedAt` 较新的一条，覆盖旧值；
- 日汇总永远取当日各计数的最大值，`数据回退` 会写入异常列。

### 健康检查

```bash
curl -s http://127.0.0.1:8010/api/v1/health
```

## 写入流程

```
POST /uploads
  → uploads 表（幂等）
  → daily_summary 重算
  → write_queue：detail:<clientId> + daily:<emp>:<date>
  → 每 30s：按 (company, sheet, target) 分组
  → 腾讯文档 batchUpdate（≤500 行/次，≤5 操作/次）
  → doc_cursor.next_row / daily_row_map 更新
```

表结构（每公司一个文档）：

```
明细                     ← 每次上报一行（审计）
日汇总-YYYY-MM           ← 一人一天一行（看板数据源）
看板-日 / 看板-周 / 看板-月  ← 人工建公式，服务端不写
人员 / 配置               ← 人工维护
```

**服务端不写公式、不建图表**：腾讯文档 `CellValue` 没有公式类型，看板公式请在模板里配置一次。

## 常用命令

```bash
# 手动补跑当月日汇总表
python -m app.tools.create_month_sheet --month 2026-11

# 手动刷队列（调试）
python -m app.tools.flush

# 行号对账（人工插行后）
python -m app.tools.reconcile
```

## 测试

```bash
pip install -r requirements-dev.txt
pytest -q
```

测试使用内存替身 `FakeTencent`，不访问腾讯文档；覆盖注册、鉴权、幂等、校验、写入追加/更新、失败重试。

## 部署

```bash
# Ubuntu 22.04/24.04
sudo apt install -y python3-venv nginx certbot python3-certbot-nginx
# 把本目录内容放到 /opt/callpulse（app/、migrations/、run.py、deploy/）
python3 -m venv /opt/callpulse/venv
/opt/callpulse/venv/bin/pip install -r /opt/callpulse/requirements.txt

cp deploy/env.example /opt/callpulse/.env   # 编辑后 chmod 600
/opt/callpulse/venv/bin/python -m app.tools.init_db
/opt/callpulse/venv/bin/python -m app.tools.td_auth

sudo cp deploy/callpulse.service /etc/systemd/system/
sudo cp deploy/callpulse.nginx /etc/nginx/sites-available/callpulse
sudo ln -s /etc/nginx/sites-available/callpulse /etc/nginx/sites-enabled/
sudo nginx -t && sudo systemctl reload nginx
sudo certbot --nginx -d callpulse.example.com

sudo systemctl enable --now callpulse
```

**必须单进程**：`gunicorn -w 1`。APScheduler 与写队列都在进程内，多 worker 会重复写表。

## 已知限制 / TODO

1. `update_ranges` 一次最多 5 个操作；若第 3 个失败，前 2 个已写入，失败项重试后可能产生重复明细行。明细有「记录ID」可追溯，后续可加「写入前查重」。
2. `daily_row_map` 目前只增不重建；表格被人工清空后需要加修复脚本。
3. 限频是进程内令牌桶，重启即清零；多实例需要 Redis。
4. `td_auth` 的回调页只显示 code，不存储；生产建议加 state 校验。
5. 员工批量导入、公司停用、设备解绑还没有 API（先用 SQL）。
