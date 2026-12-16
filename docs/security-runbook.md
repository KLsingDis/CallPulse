# CallPulse 安全运行手册（P2 持续运营）

> 适用服务端：`server/`（FastAPI + SQLite + 飞书同步），由 Caddy 暴露 80/443。
> `server/team-upload/` 是未完成的实验骨架，**不得同时暴露到公网**；确定唯一主服务端后应下线或隔离未使用的服务。

## 1. 监控与告警

### 1.1 服务端安全事件

`server/app/security.py` 会输出统一告警日志，格式：

```text
security event=<kind> ip=<masked>
```

事件类型：

| kind | 含义 | 建议告警阈值 |
| --- | --- | --- |
| `auth_failed` | 上报令牌缺失/错误 | 单 IP 5 分钟 > 20 次 |
| `authz_denied` | 令牌绑定的姓名与请求 `person` 不一致 | 任意次数即关注（可能有人在猜同事姓名） |
| `rate_limited` | 触发限流 429 | 单 IP 5 分钟 > 30 次 |
| `payload_too_large` | 请求体超过上限 413 | 单 IP 5 分钟 > 5 次 |
| `stale_report` | 旧 `reported_at` 重放被忽略 | 持续出现时检查设备时钟或抓包重放 |
| `bot_rejected` | 调用了关闭/未验签的群机器人回调 | 任意次数即关注 |

同时可通过受保护的管理接口查看进程启动以来的计数：

```bash
curl -H "X-Admin-Token: $ADMIN_TOKEN" \
  "https://你的域名/api/v1/admin/security"
```

写入审计（不包含明文姓名/设备 ID）：

```bash
curl -H "X-Admin-Token: $ADMIN_TOKEN" \
  "https://你的域名/api/v1/admin/audit?limit=100"
```

推荐接入日志平台或云监控，对 `security event=...` 关键字建立告警；飞书写表失败仍由 `FEISHU_ALERT_WEBHOOK` 告警（同步失败、找不到工作表、写入失败）。日志中姓名、设备 ID、IP 均已脱敏，不要把 `X-Admin-Token` 或请求体打进访问日志。

### 1.2 日常检查项

- 每天查看 `/api/v1/admin/status` 是否有未同步 `pending`，以及同步失败日志。
- 每周查看 `/api/v1/admin/security` 与 `/api/v1/admin/audit` 是否有异常增长。
- 每月确认服务器 `.env` 权限为 `600`、数据库与备份文件权限收敛且无明文姓名进入日志。
- 每次发布后确认 Caddy/Nginx 安全头生效、`/healthz` 只返回 `{"ok": true}`、`/api/v1/admin/*` 从公网无 token 不可访问。
- 检查是否只有 `server/` 一个 API 暴露在公网；未使用的 `team-upload` 或旧进程应停止并关闭端口。

## 2. 密钥与凭证轮换

原则：**仓库、文档、APK 中不保存任何真实密钥；按人/设备独立令牌；先发新令牌再撤旧令牌。**

### 2.1 上报令牌 `REPORT_TOKENS`

1. 生成新随机令牌（每个员工/门店独立）：

   ```bash
   openssl rand -hex 32
   ```

2. 在手机 App 填新令牌并保存一次（旧令牌暂时保留在 `.env` 的可读旧值中直到确认切换完成）。
3. 更新服务器 `.env` 的 `REPORT_TOKENS`，重启 `api`：

   ```bash
   docker compose up -d --force-recreate api
   curl -H "X-Admin-Token: $ADMIN_TOKEN" "https://你的域名/api/v1/admin/status"
   ```

4. 确认新令牌上报成功（`/admin/audit` 出现对应记录）后，从 `REPORT_TOKENS` 删除旧令牌并再次重启。
5. 离职/丢设备：立即只撤销该员工的令牌；检查最近 `stale_report`/`auth_failed`/异常日期覆盖。

### 2.2 其他凭证

| 凭证 | 位置 | 轮换步骤 |
| --- | --- | --- |
| `ADMIN_TOKEN` | `server/.env` | 生成新随机串 → 更新 `.env` 并重启 → 更新运维脚本/密码管理器；建议同时配置 `ADMIN_IP_ALLOWLIST` |
| `FEISHU_APP_SECRET` | 飞书开放平台 + `.env` | 平台重置密钥 → 更新 `.env` 重启 → 观察同步恢复 |
| `FEISHU_ALERT_WEBHOOK` / 群机器人 webhook | 飞书群 + 手机设置/.env | 重建自定义机器人 → 替换 webhook；不要把 webhook 随 APK 分发 |
| 腾讯文档 Client Secret / 授权 token | `team-upload/.env`、`td_token.json` | 仅在其确需部署时轮换；文件权限 `600` |
| `AUTH_SECRET` / `SECRET_KEY` / `JWT_SECRET` | `team-upload/.env` | 轮换后所有设备令牌失效，需要重新绑定 |
| Android 签名 keystore | 离线安全备份 | 不入仓、不放 CI 明文；泄露则视为供应链事件，发布新签名证书并通知用户 |

### 2.3 泄露应急

1. **令牌泄露**：立即从 `REPORT_TOKENS` 移除/替换对应令牌并重启；检查审计日志中该人员的异常日期/数值/来源 IP；必要时临时加严 `RATE_LIMIT_PER_MINUTE`。
2. **ADMIN_TOKEN 泄露**：立即轮换并重启，检查 `/admin/audit` 与服务器日志；如已配置远程访问，追加 `ADMIN_IP_ALLOWLIST`。
3. **飞书/腾讯应用凭证泄露**：平台重置密钥、检查文档权限与最近写入记录、轮换 webhook/告警。
4. **服务器疑似被入侵**：断开公网入口 → 保留日志与磁盘快照 → 从干净备份恢复数据库 → 轮换全部凭证 → 复盘。
5. **APK 泄露/被反编译**：APK 不含服务端密钥；确认 Release 包无预置 URL/token/webhook，必要时轮换所有已分发令牌。

## 3. 备份与恢复演练

服务端 SQLite 数据在 `server/data/callpulse.db`（容器内 `/data/callpulse.db`）。不要直接复制运行中的 WAL 库，使用 SQLite 在线备份：

```bash
# 宿主机 /opt/callpulse 下执行
mkdir -p backups && chmod 700 backups
docker compose exec -T api python - <<'PY'
import sqlite3, time, os
src = sqlite3.connect('/data/callpulse.db')
dst = sqlite3.connect(f'/data/callpulse-backup-{int(time.time())}.db')
with dst:
    src.backup(dst)
dst.close()
src.close()
PY
docker compose cp api:/data/callpulse-backup-<timestamp>.db backups/
```

或停机后用 `sqlite3 data/callpulse.db ".backup 'backups/callpulse-$(date +%F).db'"`。备份文件权限设为 `600`，条件允许时放入加密存储/离线位置。

**季度恢复演练（必须实际执行并记录）：**

1. 将最新备份复制到测试目录，启动临时容器或用本地 Python `sqlite3` 打开验证 `PRAGMA integrity_check;`。
2. 用临时 `DATABASE_PATH` 指向恢复出的库启动服务，核对 `/api/v1/admin/status` 中若干日期记录与主库一致。
3. 触发一次 `POST /api/v1/admin/sync?date=YYYY-MM-DD` 验证恢复后的待同步数据可正常写入。
4. 演练完成后删除测试库与测试容器，记录演练日期、备份时间点、发现问题。

## 4. 依赖、容器与 SBOM

每次发布前/定期执行：

```bash
# 仓库 secret / 配置扫描（无依赖）
python scripts/security_scan.py --root .

# 生成 SBOM（Gradle + server requirements + team-upload requirements）
python scripts/generate_sbom.py --root . --output sbom.json

# Python 依赖漏洞审计
python -m pip install pip-audit
pip-audit -r server/requirements.txt

# 容器镜像漏洞（二选一，需安装对应工具）
trivy image --severity HIGH,CRITICAL <api-image>
docker scout cves <api-image>
```

- `.github/workflows/security-ci.yml` 会运行脚本单测、仓库扫描、SBOM、服务端安全回归测试与 `pip-audit`。
- `.github/workflows/android-ci.yml` 与 `.workflow/android-ci.yml` 也会在构建前跑仓库扫描与 SBOM。
- `scripts/release.ps1` 在构建前扫描仓库，构建后校验 Release 合并清单与 APK（禁止备份开启、明文 HTTP、调试开关、APK 内敏感标记/环境密钥），失败即拒绝发布。
- 依赖升级后重新生成 SBOM 并归档到 release 资产或内部制品库。

## 5. 安全回归与攻击模拟清单

本地/CI 运行：

```bash
# 服务端安全与功能回归（含攻击场景：401/403/413/429、重放、越权 admin、bot 回调）
cd server && python -m unittest discover -s tests -t . -v

# 仓库扫描脚本与 SBOM 生成脚本测试
python -m unittest discover -s scripts/tests -v

# Android 单测 / ktlint / lint / Debug 构建
./gradlew :app:testDebugUnitTest :app:ktlintCheck :app:lintDebug :app:assembleDebug
```

发布前人工/脚本抽查：

- `python scripts/security_scan.py --root . --manifest app/build/intermediates/merged_manifests/release/AndroidManifest.xml --apk app/build/outputs/apk/release/app-release.apk` 必须返回 `Security scan passed.`。
- 用无 token、错误 token、A 员工 token + B 员工姓名分别请求 `/api/v1/reports`，结果应为 401/401/403，且数据库无 B 员工记录。
- 用旧 `reported_at` 重放请求，结果应返回 `stale: true` 且不覆盖新值。
- 伪造 `/api/v1/feishu/events`（未验签/未开启/错误 token）应 403，审计无新增。
- 未配置 `REPORT_TOKENS` 启动服务应直接报错拒绝启动；`/api/v1/admin/*` 无 token 不可访问。
- 检查 Release APK 合并清单：`allowBackup=false`、`usesCleartextTraffic=false`、无 `debuggable=true`；adb backup 或云备份导出不包含 SharedPreferences/数据库。
- 手机设置页打开不会回显已保存的令牌明文；抓包只看到 HTTPS。
