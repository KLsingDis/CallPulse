from __future__ import annotations

import asyncio
import logging
import time
from typing import Any
from urllib.parse import quote

import httpx

from .config import Settings

logger = logging.getLogger(__name__)

TOKEN_INVALID_CODES = {99991661, 99991663, 99991664, 99991668}


class FeishuError(RuntimeError):
    def __init__(self, message: str, *, code: int | None = None, status: int | None = None):
        super().__init__(message)
        self.code = code
        self.status = status


class FeishuClient:
    def __init__(self, settings: Settings):
        self.settings = settings
        self._client = httpx.AsyncClient(
            timeout=httpx.Timeout(settings.request_timeout_seconds),
            follow_redirects=True,
        )
        self._token: str | None = None
        self._token_expiry: float = 0
        self._token_lock = asyncio.Lock()

    async def close(self) -> None:
        await self._client.aclose()

    # ── authentication ──────────────────────────────────────────────────

    async def tenant_token(self) -> str:
        if self._token and time.time() < self._token_expiry - 120:
            return self._token
        async with self._token_lock:
            if self._token and time.time() < self._token_expiry - 120:
                return self._token
            if not self.settings.feishu_app_id or not self.settings.feishu_app_secret:
                raise FeishuError("FEISHU_APP_ID / FEISHU_APP_SECRET 未配置")
            response = await self._client.post(
                f"{self.settings.feishu_api_base}/auth/v3/tenant_access_token/internal",
                json={
                    "app_id": self.settings.feishu_app_id,
                    "app_secret": self.settings.feishu_app_secret,
                },
            )
            data = self._json(response)
            if data.get("code") != 0:
                raise FeishuError(
                    f"飞书认证失败：{data.get('msg')}",
                    code=data.get("code"),
                    status=response.status_code,
                )
            self._token = data["tenant_access_token"]
            self._token_expiry = time.time() + int(data.get("expire", 7200))
            return self._token

    def _json(self, response: httpx.Response) -> dict[str, Any]:
        try:
            return response.json()
        except Exception as exc:  # noqa: BLE001
            raise FeishuError(
                f"飞书返回了非 JSON 内容（HTTP {response.status_code}）：{response.text[:300]}",
                status=response.status_code,
            ) from exc

    async def _request(
        self,
        method: str,
        path: str,
        *,
        params: dict[str, Any] | None = None,
        json: dict[str, Any] | None = None,
        auth: bool = True,
        retry_auth: bool = True,
    ) -> dict[str, Any]:
        headers: dict[str, str] = {}
        if auth:
            headers["Authorization"] = f"Bearer {await self.tenant_token()}"
        response = await self._client.request(
            method,
            f"{self.settings.feishu_api_base}{path}",
            params=params,
            json=json,
            headers=headers,
        )
        data = self._json(response)
        code = data.get("code")
        if code != 0:
            if auth and retry_auth and code in TOKEN_INVALID_CODES:
                self._token = None
                self._token_expiry = 0
                return await self._request(
                    method,
                    path,
                    params=params,
                    json=json,
                    auth=auth,
                    retry_auth=False,
                )
            raise FeishuError(
                f"飞书接口失败 {method} {path}：{data.get('msg')} (code={code})",
                code=code,
                status=response.status_code,
            )
        return data

    # ── wiki ────────────────────────────────────────────────────────────

    async def get_node(self, token: str, obj_type: str = "wiki") -> dict[str, Any]:
        data = await self._request(
            "GET",
            "/wiki/v2/spaces/get_node",
            params={"token": token, "obj_type": obj_type},
        )
        return data.get("data", {}).get("node", {})

    async def list_nodes(
        self, space_id: str, parent_node_token: str = ""
    ) -> list[dict[str, Any]]:
        items: list[dict[str, Any]] = []
        page_token = ""
        for _ in range(50):
            params: dict[str, Any] = {"page_size": 50}
            if parent_node_token:
                params["parent_node_token"] = parent_node_token
            if page_token:
                params["page_token"] = page_token
            data = await self._request(
                "GET", f"/wiki/v2/spaces/{space_id}/nodes", params=params
            )
            payload = data.get("data", {})
            items.extend(payload.get("items") or [])
            if not payload.get("has_more"):
                break
            page_token = payload.get("page_token") or ""
            if not page_token:
                break
        return items

    async def resolve_spreadsheet_token(self, token: str) -> str:
        """Accept either a wiki node token or an actual spreadsheet token."""
        for obj_type in ("wiki", "sheet"):
            try:
                node = await self.get_node(token, obj_type)
            except FeishuError:
                continue
            if node.get("obj_type") == "sheet" and node.get("obj_token"):
                return str(node["obj_token"])
            if node.get("obj_token"):
                return str(node["obj_token"])
        return token

    # ── sheets ──────────────────────────────────────────────────────────

    async def query_sheets(self, spreadsheet_token: str) -> list[dict[str, Any]]:
        data = await self._request(
            "GET",
            f"/sheets/v3/spreadsheets/{spreadsheet_token}/sheets/query",
        )
        return data.get("data", {}).get("sheets") or []

    async def read_values(
        self, spreadsheet_token: str, range_: str
    ) -> list[list[Any]]:
        encoded = quote(range_, safe="!:")
        data = await self._request(
            "GET",
            f"/sheets/v2/spreadsheets/{spreadsheet_token}/values/{encoded}",
            params={"valueRenderOption": "ToString"},
        )
        value_range = data.get("data", {}).get("valueRange", {})
        return value_range.get("values") or []

    async def batch_update(
        self, spreadsheet_token: str, value_ranges: list[dict[str, Any]]
    ) -> dict[str, Any]:
        if not value_ranges:
            return {}
        data = await self._request(
            "POST",
            f"/sheets/v2/spreadsheets/{spreadsheet_token}/values_batch_update",
            json={"valueRanges": value_ranges},
        )
        return data.get("data", {})

    # ── alerts ──────────────────────────────────────────────────────────

    async def send_alert(self, text: str) -> None:
        webhook = self.settings.feishu_alert_webhook.strip()
        if not webhook:
            logger.warning("告警：%s", text)
            return
        try:
            await self._client.post(
                webhook,
                json={"msg_type": "text", "content": {"text": text[:3000]}},
            )
        except Exception as exc:  # noqa: BLE001
            logger.warning("飞书告警发送失败：%s", exc)
