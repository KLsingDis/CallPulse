from __future__ import annotations

import asyncio
import logging
import re
import time
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta, timezone
from typing import Any
from zoneinfo import ZoneInfo

from .config import Settings
from .db import Database
from .feishu import FeishuClient
from .layout import CellPosition, Grid, locate_cell
from .resolver import DocResolver

logger = logging.getLogger(__name__)

RETRY_DELAYS_SECONDS = (0, 30, 120, 600, 1800, 3600)


class SheetNotFound(RuntimeError):
    pass


def normalize_name(value: Any) -> str:
    return re.sub(r"\s+", "", str(value or "").replace("\u3000", " ")).casefold()


def parse_iso(value: str | None) -> datetime | None:
    if not value:
        return None
    try:
        parsed = datetime.fromisoformat(value)
    except ValueError:
        return None
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    return parsed


def should_retry(row: dict[str, Any], now: datetime) -> bool:
    attempts = int(row.get("sync_attempts") or 0)
    last = parse_iso(row.get("last_sync_attempt"))
    if last is None:
        return True
    delay = RETRY_DELAYS_SECONDS[min(attempts, len(RETRY_DELAYS_SECONDS) - 1)]
    return (now - last).total_seconds() >= delay


def choose_sheet(
    sheets: list[dict[str, Any]], person: str, fixed_name: str = ""
) -> dict[str, Any]:
    visible = [sheet for sheet in sheets if not sheet.get("hidden")]
    if not visible:
        raise SheetNotFound("文档中没有可见的工作表")

    target = normalize_name(fixed_name or person)
    exact = [
        sheet for sheet in visible if normalize_name(sheet.get("title")) == target
    ]
    if exact:
        return exact[0]

    partial = [
        sheet
        for sheet in visible
        if target and target in normalize_name(sheet.get("title"))
    ]
    if len(partial) == 1:
        return partial[0]

    if len(visible) == 1:
        return visible[0]

    titles = "、".join(str(sheet.get("title")) for sheet in visible)
    raise SheetNotFound(
        f"文档中没有找到人员 {person} 对应的工作表（现有：{titles}）"
    )


@dataclass
class SyncOutcome:
    date: date
    synced: int = 0
    failed: int = 0
    skipped: int = 0
    errors: list[str] = field(default_factory=list)

    def as_dict(self) -> dict[str, Any]:
        return {
            "date": self.date.isoformat(),
            "synced": self.synced,
            "failed": self.failed,
            "skipped": self.skipped,
            "errors": self.errors,
        }


class Alerter:
    def __init__(self, client: FeishuClient, settings: Settings):
        self.client = client
        self.settings = settings
        self._last_sent: dict[str, float] = {}

    async def send(self, key: str, text: str) -> None:
        now = time.monotonic()
        last = self._last_sent.get(key, 0)
        if now - last < self.settings.feishu_alert_min_interval_seconds:
            return
        self._last_sent[key] = now
        await self.client.send_alert(text)


class FeishuSyncer:
    def __init__(
        self,
        settings: Settings,
        db: Database,
        client: FeishuClient,
        resolver: DocResolver,
        alerter: Alerter,
    ):
        self.settings = settings
        self.db = db
        self.client = client
        self.resolver = resolver
        self.alerter = alerter
        self._lock = asyncio.Lock()

    async def sync_date(self, day: date) -> SyncOutcome:
        async with self._lock:
            return await self._sync_date(day)

    async def _sync_date(self, day: date) -> SyncOutcome:
        outcome = SyncOutcome(date=day)
        pending = self.db.pending_for_date(day)
        if not pending:
            return outcome

        now = datetime.now(timezone.utc)
        retryable = [row for row in pending if should_retry(row, now)]
        outcome.skipped = len(pending) - len(retryable)
        if not retryable:
            return outcome

        try:
            doc = await self.resolver.resolve(day)
            sheets = await self.client.query_sheets(doc.spreadsheet_token)
        except Exception as exc:  # noqa: BLE001
            message = f"{day.isoformat()} 解析飞书文档失败：{exc}"
            logger.exception(message)
            for row in retryable:
                self.db.mark_error(row["person"], day, message)
            outcome.failed = len(retryable)
            outcome.errors.append(message)
            await self.alerter.send(f"doc:{day.isoformat()}", message)
            return outcome

        grids: dict[str, Grid] = {}
        writes: list[tuple[dict[str, Any], dict[str, Any], CellPosition]] = []

        for row in retryable:
            person = str(row["person"])
            try:
                sheet = choose_sheet(sheets, person, self.settings.feishu_sheet_name)
                sheet_id = str(sheet["sheet_id"])
                if sheet_id not in grids:
                    values = await self.client.read_values(
                        doc.spreadsheet_token,
                        f"{sheet_id}!{self.settings.feishu_grid_range}",
                    )
                    grids[sheet_id] = Grid(values)
                position = locate_cell(
                    grids[sheet_id],
                    day,
                    person,
                    header_row=self._optional_int(self.settings.feishu_header_row),
                    name_column=self._optional_int(self.settings.feishu_name_column),
                    layout=self.settings.feishu_layout,
                    metric_headers=set(self.settings.metric_headers),
                )
                writes.append((row, sheet, position))
            except Exception as exc:  # noqa: BLE001
                message = f"{day.isoformat()} {person} 定位写入单元格失败：{exc}"
                logger.warning(message)
                self.db.mark_error(person, day, message)
                outcome.failed += 1
                outcome.errors.append(message)
                await self.alerter.send(
                    f"person:{person}:{day.isoformat()}", message
                )

        if not writes:
            return outcome

        value_ranges = [
            {
                "range": f"{sheet['sheet_id']}!{position.a1()}:{position.a1()}",
                "values": [[int(row["outgoing"])]],
            }
            for row, sheet, position in writes
        ]

        try:
            await self.client.batch_update(doc.spreadsheet_token, value_ranges)
        except Exception as exc:  # noqa: BLE001
            message = f"{day.isoformat()} 写入飞书失败：{exc}"
            logger.exception(message)
            for row, _, _ in writes:
                self.db.mark_error(row["person"], day, message)
            outcome.failed += len(writes)
            outcome.errors.append(message)
            await self.alerter.send(f"write:{day.isoformat()}", message)
            return outcome

        for row, sheet, position in writes:
            self.db.mark_synced(
                row["person"],
                day,
            )
            outcome.synced += 1
            logger.info(
                "已写入 %s %s %s!%s = %s",
                day.isoformat(),
                row["person"],
                sheet.get("title"),
                position.a1(),
                row["outgoing"],
            )
        return outcome

    async def sync_pending(self, limit: int = 20) -> list[SyncOutcome]:
        outcomes: list[SyncOutcome] = []
        for day in self.db.pending_dates()[:limit]:
            outcomes.append(await self.sync_date(day))
        return outcomes

    async def reconcile_if_needed(self) -> int:
        try:
            tz = ZoneInfo(self.settings.timezone)
        except Exception:  # noqa: BLE001
            # Windows / slim containers may not ship the IANA database.
            tz = timezone(timedelta(hours=8))
        now = datetime.now(tz)
        if (now.hour, now.minute) < (
            self.settings.reconcile_hour,
            self.settings.reconcile_minute,
        ):
            return 0
        today = now.date().isoformat()
        if self.db.meta_get("last_reconcile_date") == today:
            return 0
        count = self.db.reset_synced(now.date())
        self.db.meta_set("last_reconcile_date", today)
        if count:
            logger.info("每日复核：已将 %s 的 %s 条记录重新排队", today, count)
        return count

    @staticmethod
    def _optional_int(value: str | None) -> int | None:
        if value is None:
            return None
        text = str(value).strip()
        if not text or text.lower() == "auto":
            return None
        try:
            return int(text)
        except ValueError:
            return None
