# Archive（冻结资料，不要作为当前实现依据）

本目录保存历史方案、设计原型和未完成的服务端尝试，仅供追溯。

- `team-upload-server/`：未完成的 Flask + 腾讯文档团队上报服务端草图。
  - 当前不可运行：缺少 `app/config.py`、`app/db.py`，`app/__init__.py` 存在编码损坏。
  - **当前唯一服务端是 `server/`（FastAPI + 飞书）。**
- `team-upload-docs/`：团队上报方案的早期调研与设计文档，描述的能力大多未落地。
- `redesign/`：UI 重绘阶段的 HTML 原型与旧交接提示词。
  - 当前视觉规范以 `docs/DESIGN.md` 和 Android 资源为准。
  - 原型路径已过期，其中的旧工作目录路径不再有效。

不要在 `archive/` 中继续开发；也不要根据这里的 README 状态表判断功能是否已实现。
