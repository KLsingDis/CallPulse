"""Queue -> Tencent Docs batch writer."""

from __future__ import annotations

import json
import threading
from collections import OrderedDict

from ..db import execute, query_all, query_one
from ..utils import iso_after, now_iso
from .ratelimit import RateLimiter
from .sheets import ensure_cursor, ensure_daily_sheet
from .tencent_docs import TencentDocsError, make_client, retry_after

_lock = threading.Lock()
_client = None
_limiter = RateLimiter()


def get_client(app):
    global _client
    if _client is None:
        _client = make_client(app.config)
    return _client


def reset_client() -> None:
    """Test hook."""
    global _client
    _client = None


def flush_once(app, limit: int = 1000) -> dict:
    if not app.config.get("TD_CLIENT_ID") or not app.config.get("TD_CLIENT_SECRET"):
        return {"error": "TD_NOT_CONFIGURED", "queued": 0, "written": 0}
    if not _lock.acquire(blocking=False):
        return {"skipped": True, "queued": 0, "written": 0}

    try:
        client = get_client(app)
        now = now_iso(app.config["TZ"])
        rows = query_all(
            """
            SELECT * FROM write_queue
            WHERE status = 'pending'
              AND (next_retry_at IS NULL OR next_retry_at <= ?)
            ORDER BY id
            LIMIT ?
            """,
            (now, limit),
        )
        if not rows:
            return {"queued": 0, "written": 0, "failed": 0, "postponed": 0}

        groups: OrderedDict[tuple, list[dict]] = OrderedDict()
        for row in rows:
            key = (row["company_id"], row["sheet_title"], row["target"])
            groups.setdefault(key, []).append(row)

        stats = {"queued": len(rows), "written": 0, "failed": 0, "postponed": 0}
        batch_rows = int(app.config["WRITE_BATCH_ROWS"])

        for (company_id, title, target), items in groups.items():
            company = query_one("SELECT * FROM companies WHERE id = ?", (company_id,))
            if not company:
                _fail(app, items, "公司配置不存在", stats)
                continue
            try:
                if target == "daily":
                    month = title[-7:]
                    sheet = ensure_daily_sheet(app, company, month, client)
                    sheet_id = sheet["sheet_id"]
                else:
                    sheet_id = company["detail_sheet_id"]

                if not _limiter.allow(company["file_id"]):
                    _postpone(app, items, 60)
                    stats["postponed"] += len(items)
                    continue

                if target == "detail":
                    _write_detail(
                        app, client, company, sheet_id, title, items[:batch_rows], stats
                    )
                else:
                    _write_daily(
                        app, client, company, sheet_id, title, items[:batch_rows], stats
                    )
            except TencentDocsError as exc:
                _fail(app, items, str(exc), stats)
            except Exception as exc:  # noqa: BLE001 - keep the worker alive
                _fail(app, items, f"未预期错误：{exc}", stats)

        return stats
    finally:
        _lock.release()


def _write_detail(app, client, company, sheet_id, title, items, stats) -> None:
    cursor = ensure_cursor(app, company, title, sheet_id, client)
    payloads = [json.loads(item["payload"]) for item in items]
    client.write_rows(company["file_id"], sheet_id, cursor, payloads)
    execute(
        "UPDATE doc_cursor SET next_row = ?, updated_at = ? "
        "WHERE company_id = ? AND sheet_title = ?",
        (cursor + len(payloads), now_iso(app.config["TZ"]), company["id"], title),
    )
    _mark_done(app, items)
    stats["written"] += len(items)


def _write_daily(app, client, company, sheet_id, title, items, stats) -> None:
    cursor = ensure_cursor(app, company, title, sheet_id, client)
    ops: list[tuple[str, int, list[list[dict]]]] = []
    meta: list[tuple[dict, str, int]] = []

    for item in items:
        _, employee_id, date = item["dedupe_key"].split(":")
        mapped = query_one(
            "SELECT row_index FROM daily_row_map WHERE employee_id = ? AND date = ?",
            (employee_id, date),
        )
        if mapped:
            row_index = int(mapped["row_index"])
            kind = "update"
        else:
            row_index = cursor
            cursor += 1
            kind = "append"
        ops.append((sheet_id, row_index, [json.loads(item["payload"])]))
        meta.append((item, kind, row_index))

    for start in range(0, len(ops), 5):
        chunk = ops[start : start + 5]
        chunk_meta = meta[start : start + 5]
        if not _limiter.allow(company["file_id"]):
            _postpone(app, [m[0] for m in chunk_meta], 60)
            stats["postponed"] += len(chunk_meta)
            continue
        try:
            client.update_ranges(company["file_id"], chunk)
        except TencentDocsError as exc:
            _fail(app, [m[0] for m in chunk_meta], str(exc), stats)
            continue

        appended = []
        now = now_iso(app.config["TZ"])
        for item, kind, row_index in chunk_meta:
            if kind == "append":
                _, employee_id, date = item["dedupe_key"].split(":")
                execute(
                    """
                    INSERT INTO daily_row_map(
                        employee_id, date, company_id, sheet_title, row_index, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT(employee_id, date) DO UPDATE SET
                        row_index = excluded.row_index,
                        sheet_title = excluded.sheet_title,
                        updated_at = excluded.updated_at
                    """,
                    (employee_id, date, company["id"], title, row_index, now),
                )
                appended.append(row_index)
        _mark_done(app, [m[0] for m in chunk_meta])
        stats["written"] += len(chunk_meta)

        if appended:
            execute(
                "UPDATE doc_cursor SET next_row = ?, updated_at = ? "
                "WHERE company_id = ? AND sheet_title = ?",
                (max(appended) + 1, now, company["id"], title),
            )


def _mark_done(app, items) -> None:
    now = now_iso(app.config["TZ"])
    for item in items:
        execute(
            "UPDATE write_queue SET status = 'done', updated_at = ?, last_error = NULL "
            "WHERE id = ?",
            (now, item["id"]),
        )


def _postpone(app, items, seconds: int) -> None:
    retry_at = iso_after(seconds, app.config["TZ"])
    for item in items:
        execute(
            "UPDATE write_queue SET next_retry_at = ?, updated_at = ? WHERE id = ?",
            (retry_at, now_iso(app.config["TZ"]), item["id"]),
        )


def _fail(app, items, message: str, stats) -> None:
    max_attempts = int(app.config["WRITE_MAX_ATTEMPTS"])
    now = now_iso(app.config["TZ"])
    for item in items:
        attempts = int(item["attempts"]) + 1
        if attempts >= max_attempts:
            execute(
                "UPDATE write_queue SET status = 'failed', attempts = ?, last_error = ?, "
                "updated_at = ? WHERE id = ?",
                (attempts, message[:1000], now, item["id"]),
            )
            stats["failed"] += 1
        else:
            execute(
                "UPDATE write_queue SET attempts = ?, next_retry_at = ?, last_error = ?, "
                "updated_at = ? WHERE id = ?",
                (
                    attempts,
                    iso_after(retry_after(attempts), app.config["TZ"]),
                    message[:1000],
                    now,
                    item["id"],
                ),
            )
            stats["postponed"] += 1
