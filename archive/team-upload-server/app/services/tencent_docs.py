"""Tencent Docs Open API client.

Facts encoded here (see docs/team-upload/02):
- OAuth: /oauth/v2/authorize, /oauth/v2/token (code + refresh)
- Headers: Access-Token, Client-Id, Open-Id
- Sheets: /openapi/sheetbook/v2/{fileID}/sheets-info
- Batch update: /openapi/spreadsheet/v3/files/{fileId}/batchUpdate
- Range read: /openapi/spreadsheet/v3/files/{fileId}/{sheetId}/{range}
- CellValue supports text / number / link / time / location / select (no formula)
"""

from __future__ import annotations

import json
import os
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any
from urllib.parse import quote, urlencode

import requests


class TencentDocsError(Exception):
    def __init__(self, message: str, code: Any = None):
        super().__init__(message)
        self.code = code


class TokenStore:
    """Stores access_token / refresh_token in a 0600 JSON file."""

    def __init__(self, path: str):
        self.path = Path(path)

    def load(self) -> dict | None:
        if not self.path.exists():
            return None
        try:
            return json.loads(self.path.read_text(encoding="utf-8"))
        except (OSError, ValueError) as exc:
            raise TencentDocsError(f"Token 文件损坏：{exc}") from exc

    def save(self, data: dict) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
        try:
            os.chmod(tmp, 0o600)
        except OSError:
            pass
        tmp.replace(self.path)

    def days_left(self) -> int | None:
        data = self.load()
        if not data or not data.get("expires_at"):
            return None
        try:
            expires = datetime.fromisoformat(data["expires_at"])
        except ValueError:
            return None
        return max(0, (expires - datetime.now(UTC)).days)


class TencentDocsClient:
    def __init__(
        self,
        base: str,
        client_id: str,
        client_secret: str,
        open_id: str,
        token_file: str,
        session: requests.Session | None = None,
        timeout: int = 20,
    ):
        self.base = base.rstrip("/")
        self.client_id = client_id
        self.client_secret = client_secret
        self.open_id = open_id
        self.store = TokenStore(token_file)
        self.session = session or requests.Session()
        self.timeout = timeout

    # ---------------- OAuth ----------------

    def authorize_url(self, redirect_uri: str, state: str = "callpulse") -> str:
        query = urlencode(
            {
                "client_id": self.client_id,
                "redirect_uri": redirect_uri,
                "new_login": "1",
                "response_type": "code",
                "scope": "all",
                "state": state,
            }
        )
        return f"{self.base}/oauth/v2/authorize?{query}"

    def exchange_code(self, code: str, redirect_uri: str) -> dict:
        data = self._oauth_get(
            {
                "client_id": self.client_id,
                "client_secret": self.client_secret,
                "redirect_uri": redirect_uri,
                "grant_type": "authorization_code",
                "code": code,
            }
        )
        return self._save_token(data)

    def refresh(self) -> dict:
        current = self.store.load()
        if not current or not current.get("refresh_token"):
            raise TencentDocsError("没有 Refresh Token，请重新运行 td_auth 授权")
        data = self._oauth_get(
            {
                "client_id": self.client_id,
                "client_secret": self.client_secret,
                "grant_type": "refresh_token",
                "refresh_token": current["refresh_token"],
            }
        )
        data.setdefault("refresh_token", current["refresh_token"])
        return self._save_token(data)

    def _oauth_get(self, params: dict) -> dict:
        resp = self.session.get(
            f"{self.base}/oauth/v2/token", params=params, timeout=self.timeout
        )
        if resp.status_code >= 400:
            raise TencentDocsError(f"OAuth 失败 HTTP {resp.status_code}: {resp.text[:200]}")
        try:
            data = resp.json()
        except ValueError as exc:
            raise TencentDocsError(f"OAuth 返回非 JSON：{resp.text[:200]}") from exc
        if "access_token" not in data:
            raise TencentDocsError(f"OAuth 返回异常：{data}")
        return data

    def _save_token(self, data: dict) -> dict:
        expires_in = int(data.get("expires_in") or 259200)
        token = {
            "access_token": data["access_token"],
            "refresh_token": data.get("refresh_token") or "",
            "open_id": data.get("user_id") or self.open_id,
            "expires_at": (
                datetime.now(UTC) + timedelta(seconds=expires_in)
            ).isoformat(timespec="seconds"),
        }
        self.store.save(token)
        if not self.open_id:
            self.open_id = token["open_id"]
        return token

    def userinfo(self) -> dict:
        token = self._ensure_token()
        data = self._request(
            "GET", "/oauth/v2/userinfo", params={"access_token": token["access_token"]}
        )
        return (data or {}).get("data") or {}

    # ---------------- Auth guard ----------------

    def _ensure_token(self) -> dict:
        token = self.store.load()
        if not token:
            raise TencentDocsError("尚未授权腾讯文档：请先运行 python -m app.tools.td_auth")
        open_id = self.open_id or token.get("open_id")
        if not open_id:
            raise TencentDocsError("缺少 Open-Id：请在 .env 中配置 TD_OPEN_ID")
        try:
            expires = datetime.fromisoformat(token["expires_at"])
        except (KeyError, ValueError):
            expires = datetime.now(UTC)
        if expires - datetime.now(UTC) < timedelta(days=1):
            token = self.refresh()
        return token

    def _headers(self) -> dict:
        token = self._ensure_token()
        return {
            "Access-Token": token["access_token"],
            "Client-Id": self.client_id,
            "Open-Id": self.open_id or token.get("open_id", ""),
            "Content-Type": "application/json",
            "Accept": "application/json",
        }

    def _request(self, method: str, path: str, **kwargs) -> dict:
        resp = self.session.request(
            method, f"{self.base}{path}", headers=self._headers(), timeout=self.timeout, **kwargs
        )
        if resp.status_code == 401:
            raise TencentDocsError("腾讯文档返回 401：Token 失效或未授权", 401)
        if resp.status_code == 429:
            raise TencentDocsError("腾讯文档限频（429），稍后重试", 429)
        if resp.status_code >= 400:
            raise TencentDocsError(f"HTTP {resp.status_code}: {resp.text[:300]}", resp.status_code)
        try:
            data = resp.json()
        except ValueError as exc:
            raise TencentDocsError(f"返回非 JSON：{resp.text[:200]}") from exc
        if isinstance(data, dict):
            ret = data.get("ret", data.get("code", 0))
            if ret not in (0, None):
                raise TencentDocsError(
                    str(data.get("msg") or data.get("message") or "未知错误"), ret
                )
        return data

    # ---------------- Sheets ----------------

    def sheets_info(self, file_id: str) -> list[dict]:
        data = self._request(
            "GET", f"/openapi/sheetbook/v2/{quote(file_id, safe='$')}/sheets-info"
        )
        sheets = ((data or {}).get("data") or {}).get("getSheet") or []
        return [
            {
                "sheet_id": s.get("sheetID") or s.get("sheetId"),
                "title": s.get("title"),
                "row_count": s.get("rowCount") or 0,      # 有内容的行数
                "row_total": s.get("rowTotal") or 0,      # 表格总行数
                "column_total": s.get("columnTotal") or s.get("columnCount") or 0,
            }
            for s in sheets
        ]

    def add_sheet(self, file_id: str, title: str, rows: int = 10000, cols: int = 15) -> str:
        body = {
            "requests": [
                {
                    "addSheetRequest": {
                        "title": title,
                        "rowCount": rows,
                        "columnCount": cols,
                    }
                }
            ]
        }
        data = self._request(
            "POST",
            f"/openapi/spreadsheet/v3/files/{quote(file_id, safe='$')}/batchUpdate",
            json=body,
        )
        responses = (data or {}).get("responses") or ((data or {}).get("data") or {}).get(
            "responses"
        ) or []
        if not responses:
            raise TencentDocsError(f"addSheet 未返回结果：{data}")
        props = (responses[0].get("addSheetResponse") or {}).get("properties") or {}
        sheet_id = props.get("sheetId") or props.get("sheetID")
        if not sheet_id:
            raise TencentDocsError(f"addSheet 未返回 sheetId：{responses[0]}")
        return sheet_id

    def write_rows(
        self, file_id: str, sheet_id: str, start_row: int, rows: list[list[dict]]
    ) -> None:
        self.update_ranges(file_id, [(sheet_id, start_row, rows)])

    def update_ranges(
        self,
        file_id: str,
        ops: list[tuple[str, int, list[list[dict]]]],
    ) -> None:
        """Update up to 5 ranges in one batchUpdate call.

        ops: [(sheet_id, start_row, rows)], rows are lists of {"type","value"} cells.
        """
        requests = []
        for sheet_id, start_row, rows in ops:
            if not rows:
                continue
            grid_rows = []
            for row in rows:
                values = []
                for item in row:
                    if item.get("type") == "number":
                        values.append({"cellValue": {"number": float(item["value"])}})
                    else:
                        values.append({"cellValue": {"text": str(item.get("value", ""))}})
                grid_rows.append({"values": values})
            requests.append(
                {
                    "updateRangeRequest": {
                        "sheetId": sheet_id,
                        "gridData": {
                            "startRow": int(start_row),
                            "startColumn": 0,
                            "rows": grid_rows,
                        },
                    }
                }
            )
        if not requests:
            return
        if len(requests) > 5:
            raise TencentDocsError("单次 batchUpdate 最多 5 个操作")
        self._request(
            "POST",
            f"/openapi/spreadsheet/v3/files/{quote(file_id, safe='$')}/batchUpdate",
            json={"requests": requests},
        )

    def read_range(self, file_id: str, sheet_id: str, a1_range: str) -> dict:
        data = self._request(
            "GET",
            f"/openapi/spreadsheet/v3/files/{quote(file_id, safe='$')}/{sheet_id}/"
            f"{quote(a1_range, safe=':')}",
        )
        return ((data or {}).get("data") or {}).get("gridData") or {}


def make_client(config) -> TencentDocsClient:
    return TencentDocsClient(
        base=config["TD_API_BASE"],
        client_id=config["TD_CLIENT_ID"],
        client_secret=config["TD_CLIENT_SECRET"],
        open_id=config["TD_OPEN_ID"],
        token_file=config["TOKEN_FILE"],
    )


def retry_after(attempts: int) -> int:
    """Seconds to wait after a failed write."""
    return [60, 300, 900, 3600, 21600][min(max(attempts - 1, 0), 4)]
