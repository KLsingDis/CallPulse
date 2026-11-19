from __future__ import annotations

import argparse
import asyncio
import json
from datetime import date, datetime

from .config import get_settings
from .db import Database
from .feishu import FeishuClient
from .layout import Grid, locate_cell
from .main import _build
from .resolver import DocResolver
from .sync import choose_sheet


def _parse_date(value: str) -> date:
    return datetime.strptime(value, "%Y-%m-%d").date()


async def _inspect(day: date, people: list[str]) -> int:
    settings = get_settings()
    db, client, resolver, _ = _build(settings)
    try:
        doc = await resolver.describe(day)
        print(json.dumps(doc, ensure_ascii=False, indent=2))
        sheets = await client.query_sheets(doc["spreadsheet_token"])

        targets = people or [
            str(sheet.get("title"))
            for sheet in sheets
            if not sheet.get("hidden")
        ]
        for person in targets:
            try:
                sheet = choose_sheet(sheets, person, settings.feishu_sheet_name)
                values = await client.read_values(
                    doc["spreadsheet_token"],
                    f"{sheet['sheet_id']}!{settings.feishu_grid_range}",
                )
                grid = Grid(values)
                position = locate_cell(
                    grid,
                    day,
                    person,
                    header_row=_optional_int(settings.feishu_header_row),
                    name_column=_optional_int(settings.feishu_name_column),
                    layout=settings.feishu_layout,
                    metric_headers=set(settings.metric_headers),
                )
                print(
                    f"[OK] {person}: 工作表={sheet.get('title')} "
                    f"单元格={position.a1()} 布局={position.layout} "
                    f"当前值={grid.cell(position.row, position.column)!r}"
                )
            except Exception as exc:  # noqa: BLE001
                print(f"[FAIL] {person}: {exc}")
        return 0
    finally:
        await client.close()


async def _discover(day: date) -> int:
    settings = get_settings()
    db, client, resolver, _ = _build(settings)
    try:
        print(json.dumps(await resolver.describe(day), ensure_ascii=False, indent=2))
        return 0
    except Exception as exc:  # noqa: BLE001
        print(f"[FAIL] {exc}")
        return 1
    finally:
        await client.close()


async def _sync(day: date | None, reset: bool) -> int:
    settings = get_settings()
    db, client, _, syncer = _build(settings)
    try:
        if day:
            if reset:
                count = db.reset_synced(day)
                print(f"已重置 {count} 条记录")
            outcome = await syncer.sync_date(day)
            print(json.dumps(outcome.as_dict(), ensure_ascii=False, indent=2))
            return 0 if outcome.failed == 0 else 1
        outcomes = await syncer.sync_pending()
        for outcome in outcomes:
            print(json.dumps(outcome.as_dict(), ensure_ascii=False, indent=2))
        return 0 if all(outcome.failed == 0 for outcome in outcomes) else 1
    finally:
        await client.close()


def _register(month: str, token: str, sheet_id: str, title: str) -> int:
    settings = get_settings()
    db = Database(settings.database_path)
    db.init()
    db.register_doc(month, token, sheet_id, title)
    print(f"已登记 {month} -> {token}")
    return 0


def _optional_int(value: str | None) -> int | None:
    text = str(value or "").strip()
    if not text or text.lower() == "auto":
        return None
    try:
        return int(text)
    except ValueError:
        return None


def main() -> int:
    parser = argparse.ArgumentParser(description="CallPulse 飞书同步工具")
    sub = parser.add_subparsers(dest="command", required=True)

    discover = sub.add_parser("discover", help="显示某天会写入哪个月度文档")
    discover.add_argument("--date", default=date.today().isoformat())

    inspect = sub.add_parser("inspect", help="检查人员工作表与目标单元格")
    inspect.add_argument("--date", default=date.today().isoformat())
    inspect.add_argument("--person", action="append", default=[])

    sync = sub.add_parser("sync", help="立即同步待写入记录")
    sync.add_argument("--date", default="")
    sync.add_argument("--reset", action="store_true", help="先重置该日记录再写入")

    register = sub.add_parser("register-doc", help="手工登记某月的表格 token")
    register.add_argument("--month", required=True, help="YYYY-MM")
    register.add_argument("--token", required=True)
    register.add_argument("--sheet-id", default="")
    register.add_argument("--title", default="")

    args = parser.parse_args()
    if args.command == "discover":
        return asyncio.run(_discover(_parse_date(args.date)))
    if args.command == "inspect":
        return asyncio.run(_inspect(_parse_date(args.date), args.person))
    if args.command == "sync":
        day = _parse_date(args.date) if args.date else None
        return asyncio.run(_sync(day, args.reset))
    if args.command == "register-doc":
        return _register(args.month, args.token, args.sheet_id, args.title)
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
