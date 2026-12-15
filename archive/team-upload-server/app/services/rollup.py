"""Daily summary (一人一天一行) + queueing helpers."""

from __future__ import annotations

from ..db import execute, query_all, query_one
from ..utils import dumps, now_iso, parse_iso
from .schema_defs import daily_row, detail_row
from .sheets import daily_sheet_title


def refresh_summary(
    app, employee: dict, company: dict, date: str, *, final: bool = False
) -> dict | None:
    """Recompute one employee-day summary from uploads, then queue a sheet write.

    Rules (see docs/team-upload/02 §4.3):
    - values are cumulative snapshots, so take the max of each counter;
    - last_captured_at is the latest snapshot time;
    - a later snapshot lower than an earlier one is flagged as 数据回退.
    """
    rows = query_all(
        "SELECT * FROM uploads WHERE employee_id = ? AND date = ? ORDER BY captured_at",
        (employee["id"], date),
    )
    if not rows:
        return None

    ordered = sorted(rows, key=lambda r: parse_iso(r["captured_at"]))
    latest = ordered[-1]
    outgoing = max(int(r["outgoing"]) for r in rows)
    incoming = max(int(r["incoming"]) for r in rows)
    duration = max(int(r["duration_sec"]) for r in rows)
    connected = max(int(r["connected"]) for r in rows)

    abnormal = None
    running = 0
    for row in ordered:
        if int(row["outgoing"]) < running:
            abnormal = "数据回退"
        running = max(running, int(row["outgoing"]))
    if final and len(rows) < 2 and not abnormal:
        abnormal = "仅1次"

    summary = {
        "employee_id": employee["id"],
        "date": date,
        "outgoing": outgoing,
        "incoming": incoming,
        "duration_sec": duration,
        "connected": connected,
        "last_captured_at": latest["captured_at"],
        "upload_count": len(rows),
        "abnormal": abnormal,
    }
    now = now_iso(app.config["TZ"])
    execute(
        """
        INSERT INTO daily_summary(
            employee_id, date, outgoing, incoming, duration_sec, connected,
            last_captured_at, upload_count, abnormal, updated_at
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT(employee_id, date) DO UPDATE SET
            outgoing = excluded.outgoing,
            incoming = excluded.incoming,
            duration_sec = excluded.duration_sec,
            connected = excluded.connected,
            last_captured_at = excluded.last_captured_at,
            upload_count = excluded.upload_count,
            abnormal = excluded.abnormal,
            updated_at = excluded.updated_at
        """,
        (
            employee["id"], date, outgoing, incoming, duration, connected,
            latest["captured_at"], len(rows), abnormal, now,
        ),
    )
    enqueue_daily(app, employee, company, summary)
    return summary


def enqueue_detail(app, employee: dict, company: dict, upload: dict) -> None:
    """Append-only audit row. Deduplicated by client_id."""
    execute(
        """
        INSERT OR IGNORE INTO write_queue(
            company_id, target, sheet_title, payload, dedupe_key,
            status, attempts, created_at, updated_at
        ) VALUES (?, 'detail', ?, ?, ?, 'pending', 0, ?, ?)
        """,
        (
            company["id"],
            company["detail_sheet_title"],
            dumps(detail_row(upload, employee, company)),
            f"detail:{upload['client_id']}",
            upload["created_at"],
            upload["created_at"],
        ),
    )


def enqueue_daily(app, employee: dict, company: dict, summary: dict) -> None:
    """One row per employee-day; re-queued on every snapshot (same row is updated)."""
    title = daily_sheet_title(company, summary["date"][:7])
    now = now_iso(app.config["TZ"])
    execute(
        """
        INSERT INTO write_queue(
            company_id, target, sheet_title, payload, dedupe_key,
            status, attempts, created_at, updated_at
        ) VALUES (?, 'daily', ?, ?, ?, 'pending', 0, ?, ?)
        ON CONFLICT(dedupe_key) DO UPDATE SET
            payload = excluded.payload,
            sheet_title = excluded.sheet_title,
            status = 'pending',
            attempts = 0,
            next_retry_at = NULL,
            last_error = NULL,
            updated_at = excluded.updated_at
        """,
        (
            company["id"],
            title,
            dumps(daily_row(summary, employee, company)),
            f"daily:{employee['id']}:{summary['date']}",
            now,
            now,
        ),
    )


def rollup_day(app, date: str) -> int:
    """Recompute every employee-day for a date; used by the 23:55 job."""
    pairs = query_all(
        """
        SELECT DISTINCT e.id AS employee_id
        FROM uploads u JOIN employees e ON e.id = u.employee_id
        WHERE u.date = ?
        """,
        (date,),
    )
    count = 0
    for pair in pairs:
        employee = query_one("SELECT * FROM employees WHERE id = ?", (pair["employee_id"],))
        company = query_one("SELECT * FROM companies WHERE id = ?", (employee["company_id"],))
        if refresh_summary(app, employee, company, date, final=True):
            count += 1
    return count
