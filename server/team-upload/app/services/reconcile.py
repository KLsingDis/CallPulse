"""Cursor reconciliation: rebuild next_row from the sheet tail."""

from __future__ import annotations

from ..db import execute, query_all
from ..utils import now_iso
from .sheets import last_data_row
from .tencent_docs import make_client


def reconcile_company(app, company: dict, client) -> list[dict]:
    targets: list[tuple[str, str]] = [
        (company["detail_sheet_title"], company["detail_sheet_id"])
    ]
    for row in query_all(
        "SELECT title, sheet_id FROM company_sheets WHERE company_id = ?",
        (company["id"],),
    ):
        targets.append((row["title"], row["sheet_id"]))

    info = {s["sheet_id"]: s for s in client.sheets_info(company["file_id"])}
    results = []
    for title, sheet_id in targets:
        last = last_data_row(
            client,
            company["file_id"],
            sheet_id,
            (info.get(sheet_id) or {}).get("row_count", 0),
        )
        next_row = last + 1
        execute(
            """
            INSERT INTO doc_cursor(company_id, sheet_title, next_row, updated_at)
            VALUES (?, ?, ?, ?)
            ON CONFLICT(company_id, sheet_title) DO UPDATE SET
                next_row = excluded.next_row,
                updated_at = excluded.updated_at
            """,
            (company["id"], title, next_row, now_iso(app.config["TZ"])),
        )
        results.append({"company": company["id"], "sheet": title, "nextRow": next_row})
    return results


def reconcile_all(app) -> dict:
    client = make_client(app.config)
    companies = query_all("SELECT * FROM companies WHERE enabled = 1")
    results = []
    for company in companies:
        results.extend(reconcile_company(app, company, client))
    return {"sheets": len(results), "details": results}
