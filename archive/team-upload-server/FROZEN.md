# FROZEN: 这不是当前可运行的服务端

该目录原为 `server/team-upload/`，已冻结移入 `archive/`。

- 缺失核心模块：`app/config.py`、`app/db.py`
- `app/__init__.py` 有编码损坏，无法通过 Python 语法解析
- 测试无法收集；原 README 的 ✅ 状态不可信
- 当前唯一服务端为仓库根目录的 `server/`（FastAPI + 飞书）
