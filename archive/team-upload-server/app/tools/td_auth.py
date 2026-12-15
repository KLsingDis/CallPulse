"""One-time Tencent Docs OAuth bootstrap.

Run on a machine with a browser (not necessarily the server):
  python -m app.tools.td_auth
Then copy data/td_token.json to the server (or run this on the server if it has a browser).
"""

from __future__ import annotations

from urllib.parse import parse_qs, urlparse

from app import create_app
from app.services.tencent_docs import TencentDocsError, make_client
from app.utils import now_iso


def _code_from_input(raw: str) -> str:
    raw = raw.strip()
    if raw.startswith("http"):
        query = parse_qs(urlparse(raw).query)
        if "code" in query:
            return query["code"][0]
        if "error" in query:
            raise SystemExit(f"授权失败：{query.get('error_description', query['error'])}")
    return raw


def main() -> None:
    app = create_app({"ENABLE_SCHEDULER": False})
    client = make_client(app.config)
    redirect_uri = app.config.get("TD_REDIRECT_URI") or (
        "https://callpulse.example.com/api/v1/oauth/callback"
    )

    if not client.client_id or not client.client_secret:
        raise SystemExit("请先在 .env 配置 TD_CLIENT_ID / TD_CLIENT_SECRET")

    print("1) 在浏览器打开下面的地址，登录腾讯文档并同意授权：\n")
    print(client.authorize_url(redirect_uri))
    print("\n2) 授权后会跳转到回调地址（可能打不开，复制地址栏整段 URL 即可）。")
    raw = input("3) 粘贴回调 URL 或 code：")
    code = _code_from_input(raw)

    try:
        token = client.exchange_code(code, redirect_uri)
    except TencentDocsError as exc:
        raise SystemExit(f"换取 Token 失败：{exc}") from exc

    info: dict = {}
    try:
        info = client.userinfo()
    except TencentDocsError as exc:
        print(f"（可选）获取用户信息失败，不影响写入：{exc}")

    print(f"\n授权成功，token 已写入 {app.config['TOKEN_FILE']}")
    print(f"Open-Id: {token.get('open_id') or info.get('openID')}")
    print(f"昵称: {info.get('nick', '-')}")
    print(f"过期时间: {token.get('expires_at')}")
    print(f"时间: {now_iso(app.config['TZ'])}")
    print("\n请把 Open-Id 写入 .env 的 TD_OPEN_ID，并备份 td_token.json。")


if __name__ == "__main__":
    main()
