# CallPulse 飞书同步服务

接收手机上报的每日去电数，按“人员 + 日期”写入飞书月度日报。

完整部署、飞书权限和手机配置见 [`../docs/feishu-automation.md`](../docs/feishu-automation.md)。

## 本地运行

```bash
python -m venv .venv
. .venv/bin/activate          # Windows: .venv\Scripts\activate
pip install -r requirements.txt
cp .env.example .env
uvicorn app.main:app --reload
```

飞书机器人事件订阅回调地址：`https://你的域名/api/v1/feishu/events`。

## 检查表格

```bash
python -m app.cli discover --date 2026-11-03
python -m app.cli inspect --date 2026-11-03 --person 谢志成 --person 吴海娟
```

## 测试

```bash
python -m unittest discover -s tests -t . -v
```
