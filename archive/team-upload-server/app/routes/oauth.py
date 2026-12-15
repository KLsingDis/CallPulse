"""OAuth callback helper.

The redirect URI must be HTTPS and whitelisted in the Tencent Docs console.
This page only displays the `code` so the operator can paste it into
`python -m app.tools.td_auth`; it does not store or exchange anything.
"""

from __future__ import annotations

from html import escape

from flask import Blueprint, request

bp = Blueprint("oauth", __name__)


@bp.get("/oauth/callback")
def callback():
    code = request.args.get("code", "")
    error = request.args.get("error", "")
    description = request.args.get("error_description", "")

    if error:
        body = (
            "<h2>授权失败</h2>"
            f"<p>{escape(error)}</p><p>{escape(description)}</p>"
        )
    else:
        body = (
            "<h2>授权成功</h2>"
            "<p>复制下面这行 code，粘贴到 <code>python -m app.tools.td_auth</code>：</p>"
            f"<pre style='font-size:16px;padding:12px;background:#f5f5f5'>{escape(code)}</pre>"
            "<p>code 10 分钟内有效，且只能使用一次。</p>"
        )

    html = (
        "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>"
        "<meta name='robots' content='noindex'><title>CallPulse 授权</title></head>"
        f"<body style='font-family:system-ui;max-width:640px;margin:48px auto'>{body}</body></html>"
    )
    return html
