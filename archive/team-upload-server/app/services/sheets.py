"""Sheet discovery / creation / cursor helpers."""

from __future__ import annotations

from typing import Any

from ..db import execute, query_all, query_one
from ..utils import now_iso, today_str
from .schema_defs import headers_row
from .tencent_docs import TencentDocsClient, make_client


def daily_sheet_title(company: dict, month: str) -> str:
    return f"{company['daily_prefix']}{month}"


def month_sheet_title(company: dict, month: str) -> str:
    return daily_sheet_title(company, month)


def _cell_nonempty(cell: dict[str, Any]) -> bool:
    value = cell.get("cellValue") or {}
    for key in ("text", "number", "link", "time", "location", "select"):
        item = value.get(key)
        if item not in (None, "", 0):
            return True
    return False


def last_data_row(
    client: TencentDocsClient, file_id: str, sheet_id: str, row_total: int
) -> int:
    """Return the last non-empty 0-based row index, or -1 when the sheet is empty."""
    total = max(int(row_total or 0), 200)
    start = max(total - 199, 1)
    grid = client.read_range(file_id, sheet_id, f"A{start}:O{total}")
    rows = grid.get("rows") or []
    base = int(grid.get("startRow", start - 1))
    last = -1
    for offset, row in enumerate(rows):
        if any(_cell_nonempty(c) for c in row.get("values") or []):
            last = base + offset
    return last


def ensure_cursor(
    app,
    company: dict,
    title: str,
    sheet_id: str,
    client: TencentDocsClient,
) -> int:
    row = query_one(
        "SELECT next_row FROM doc_cursor WHERE company_id = ? AND sheet_title = ?",
        (company["id"], title),
    )
    if row:
        return int(row["next_row"])

    info = next(
        (s for s in client.sheets_info(company["file_id"]) if s["sheet_id"] == sheet_id),
        None,
    )
    last = last_data_row(
        client, company["file_id"], sheet_id, (info or {}).get("row_count", 0)
    )
    next_row = last + 1
    execute(
        "INSERT INTO doc_cursor(company_id, sheet_title, next_row, updated_at) "
        "VALUES (?, ?, ?, ?)",
        (company["id"], title, next_row, now_iso(app.config["TZ"])),
    )
    return next_row


def ensure_daily_sheet(
    app, company: dict, month: str, client: TencentDocsClient
) -> dict:
    title = daily_sheet_title(company, month)
    existing = query_one(
        "SELECT title, sheet_id FROM company_sheets WHERE company_id = ? AND title = ?",
        (company["id"], title),
    )
    if existing:
        ensure_cursor(app, company, title, existing["sheet_id"], client)
        return {"title": title, "sheet_id": existing["sheet_id"]}

    sheet_id = ""
    for info in client.sheets_info(company["file_id"]):
        if info["title"] == title:
            sheet_id = info["sheet_id"]
            break
    if not sheet_id:
        sheet_id = client.add_sheet(
            company["file_id"], title, rows=10000, cols=12
        )
        client.write_rows(company["file_id"], sheet_id, 0, [headers_row("daily")])
        next_row = 1
    else:
        next_row = None  # ensure_cursor reads the tail

    execute(
        "INSERT INTO company_sheets(company_id, title, sheet_id, kind, created_at) "
        "VALUES (?, ?, ?, 'daily', ?)",
        (company["id"], title, sheet_id, now_iso(app.config["TZ"])),
    )
    if next_row is None:
        ensure_cursor(app, company, title, sheet_id, client)
    else:
        execute(
            "INSERT INTO doc_cursor(company_id, sheet_title, next_row, updated_at) "
            "VALUES (?, ?, ?, ?)",
            (company["id"], title, next_row, now_iso(app.config["TZ"])),
        )
    return {"title": title, "sheet_id": sheet_id}


def ensure_month_for_all(app, month: str | None = None) -> dict:
    """Create/verify `日汇总-YYYY-MM` for every enabled company."""
    client = make_client(app.config)
    target_month = month or today_str(app.config["TZ"])[:7]
    sheets = []
    for company in query_all("SELECT * FROM companies WHERE enabled = 1"):
        sheet = ensure_daily_sheet(app, company, target_month, client)
        sheets.append(
            {
                "company": company["id"],
                "sheet": sheet["title"],
                "sheetId": sheet["sheet_id"],
            }
        )
    return {"month": target_month, "sheets": sheets}
