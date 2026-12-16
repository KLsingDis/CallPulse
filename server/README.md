# CallPulse 飞书同步服务

接收手机上报的每日去电数，按“人员 + 日期”写入飞书月度日报。

完整部署、飞书权限和手机配置见 [`../docs/feishu-automation.md`](../docs/feishu-automation.md)。

## 本地运行

```bash
python -m venv .venv
. .venv/bin/activate          # Windows: .venv\Scripts\activate
pip install -r requirements.txt
cp .env.example .env
# 编辑 .env：至少填写 REPORT_TOKENS 或 REPORT_TOKEN（未配置时服务拒绝启动）
uvicorn app.main:app --reload
```

安全加固后默认要求：`REPORT_TOKENS=令牌1:姓名1,令牌2:姓名2`（推荐，按人独立并校验姓名）；旧共享 `REPORT_TOKEN` 仅在未配置 `REPORT_TOKENS` 或显式 `ALLOW_SHARED_REPORT_TOKEN=true` 时生效。群机器人事件写入默认关闭（`FEISHU_BOT_INGEST_ENABLED=false`），数据请走带凭证的服务器 API。管理接口需 `ADMIN_TOKEN`，未配置时自动关闭。

飞书机器人事件订阅回调地址：`https://你的域名/api/v1/feishu/events`（仅临时启用群机器人写入时使用）。

## 检查表格

```bash
python -m app.cli discover --date 2026-11-03
python -m app.cli inspect --date 2026-11-03 --person 谢志成 --person 吴海娟
```

## 测试

```bash
python -m unittest discover -s tests -t . -v
```
