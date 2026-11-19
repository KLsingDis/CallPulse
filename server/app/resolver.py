from __future__ import annotations

import json
import logging
import re
import time
from dataclasses import dataclass
from datetime import date
from pathlib import Path
from typing import Any

from .config import Settings
from .db import Database
from .feishu import FeishuClient, FeishuError

logger = logging.getLogger(__name__)


class DocNotFound(RuntimeError):
    pass


@dataclass(frozen=True)
class DocRef:
    month: str
    spreadsheet_token: str
    title: str
    source: str


def month_key(day: date) -> str:
    return f"{day.year:04d}-{day.month:02d}"


def extract_year_month(title: str, pattern: str) -> tuple[int, int] | None:
    try:
        match = re.search(pattern, title)
    except re.error:
        match = None
    if match:
        groups = match.groupdict()
        try:
            return int(groups["year"]), int(groups["month"])
        except (KeyError, TypeError, ValueError):
            pass

    # Fallbacks for common monthly document names.
    patterns = [
        r"(?<!\d)(?P<year>\d{4})\s*[-/.]\s*(?P<month>\d{1,2})(?!\d)",
        r"(?P<year>\d{4})\s*年\s*(?P<month>\d{1,2})\s*月",
        r"(?P<year>\d{4})(?P<month>\d{2})(?!\d)",
    ]
    for fallback in patterns:
        match = re.search(fallback, title)
        if not match:
            continue
        try:
            return int(match.group("year")), int(match.group("month"))
        except (TypeError, ValueError):
            continue
    return None


def read_targets_file(path: str) -> dict[str, dict[str, Any]]:
    if not path:
        return {}
    file = Path(path)
    if not file.is_file():
        return {}
    try:
        payload = json.loads(file.read_text(encoding="utf-8-sig"))
    except Exception as exc:  # noqa: BLE001
        logger.warning("月度登记表读取失败 %s: %s", path, exc)
        return {}

    targets = payload.get("targets") if isinstance(payload, dict) else None
    if isinstance(targets, dict):
        return {
            str(month): value
            for month, value in targets.items()
            if isinstance(value, dict)
        }
    if isinstance(payload, dict):
        return {
            str(month): {"spreadsheet_token": value}
            for month, value in payload.items()
            if isinstance(value, str)
        }
    return {}


class DocResolver:
    def __init__(self, settings: Settings, client: FeishuClient, db: Database):
        self.settings = settings
        self.client = client
        self.db = db
        self._cache: dict[str, tuple[DocRef, float]] = {}
        self._space_id = settings.feishu_wiki_space_id
        self._parent = settings.feishu_wiki_parent_node_token

    async def resolve(self, day: date) -> DocRef:
        month = month_key(day)
        cached = self._cache.get(month)
        if cached and cached[1] > time.time():
            return cached[0]

        doc = await self._resolve_uncached(day)
        self._cache[month] = (doc, time.time() + 300)
        return doc

    async def _resolve_uncached(self, day: date) -> DocRef:
        month = month_key(day)
        year, month_number = day.year, day.month

        if self.settings.feishu_spreadsheet_token:
            token = await self.client.resolve_spreadsheet_token(
                self.settings.feishu_spreadsheet_token
            )
            return DocRef(month, token, "配置指定的表格", "config")

        registered = self.db.registered_doc(month)
        if registered:
            token = await self.client.resolve_spreadsheet_token(
                str(registered["spreadsheet_token"])
            )
            return DocRef(
                month, token, str(registered.get("title") or ""), "registry-db"
            )

        targets = read_targets_file(self.settings.feishu_targets_file)
        if month in targets:
            token = str(targets[month].get("spreadsheet_token") or "").strip()
            if token:
                resolved = await self.client.resolve_spreadsheet_token(token)
                return DocRef(
                    month,
                    resolved,
                    str(targets[month].get("comment") or ""),
                    "registry-file",
                )

        return await self._discover_from_wiki(day, year, month_number)

    async def _discover_from_wiki(
        self, day: date, year: int, month_number: int
    ) -> DocRef:
        space_id, parent = await self._wiki_location()
        nodes = await self.client.list_nodes(space_id, parent)
        if not nodes and parent:
            nodes = await self.client.list_nodes(space_id, "")

        candidates: list[tuple[int, dict[str, Any]]] = []
        titles: list[str] = []
        for node in nodes:
            if node.get("obj_type") != "sheet":
                continue
            title = str(node.get("title") or "")
            titles.append(title)
            parsed = extract_year_month(title, self.settings.feishu_doc_title_regex)
            if parsed == (year, month_number):
                try:
                    created = int(node.get("node_create_time") or 0)
                except (TypeError, ValueError):
                    created = 0
                candidates.append((created, node))

        if not candidates:
            sample = "、".join(sorted(titles)[-12:]) or "无"
            raise DocNotFound(
                f"没有找到 {year}年{month_number}月的飞书日报文档。"
                f"已检查知识库节点：{sample}。"
                "请确认新文档与旧文档在同一父节点下，且标题包含年月。"
            )

        _, node = max(candidates, key=lambda item: item[0])
        token = str(node.get("obj_token") or "")
        if not token:
            raise DocNotFound(f"文档 {node.get('title')} 缺少 obj_token")
        return DocRef(
            month_key(day),
            token,
            str(node.get("title") or ""),
            "wiki",
        )

    async def _wiki_location(self) -> tuple[str, str]:
        if self._space_id:
            return self._space_id, self._parent

        bootstrap = self.settings.feishu_wiki_node_token.strip()
        if not bootstrap:
            raise DocNotFound(
                "未配置 FEISHU_WIKI_SPACE_ID，且没有 FEISHU_WIKI_NODE_TOKEN 可供自动发现"
            )
        node = await self.client.get_node(bootstrap, "wiki")
        self._space_id = str(node.get("space_id") or "")
        self._parent = str(node.get("parent_node_token") or "")
        if not self._space_id:
            raise DocNotFound("无法从 FEISHU_WIKI_NODE_TOKEN 解析知识库 space_id")
        return self._space_id, self._parent

    async def describe(self, day: date) -> dict[str, Any]:
        """Return resolution details for CLI/debug."""
        doc = await self.resolve(day)
        sheets = await self.client.query_sheets(doc.spreadsheet_token)
        return {
            "month": doc.month,
            "spreadsheet_token": doc.spreadsheet_token,
            "title": doc.title,
            "source": doc.source,
            "sheets": [
                {
                    "sheet_id": sheet.get("sheet_id"),
                    "title": sheet.get("title"),
                    "hidden": sheet.get("hidden", False),
                }
                for sheet in sheets
            ],
        }


async def discover_doc(settings: Settings, db: Database, client: FeishuClient, day: date) -> dict[str, Any]:
    try:
        resolver = DocResolver(settings, client, db)
        return await resolver.describe(day)
    except FeishuError as exc:
        return {"error": str(exc)}
