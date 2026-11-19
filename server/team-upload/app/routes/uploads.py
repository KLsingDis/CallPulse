"""Daily snapshot upload endpoint (idempotent)."""

from __future__ import annotations

import re
import sqlite3
from datetime import datetime, timedelta

from flask import Blueprint, current_app, g, request

from ..auth import require_auth
from ..db import execute, query_all, query_one
from ..errors import ApiError
from ..services.rollup import enqueue_detail, refresh_summary
from ..utils import now_iso, ok, parse_iso, today_str, tz_now

bp = Blueprint("uploads", __name__)

_DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
_SLOT_RE = re.compile(r"^(\d{2}:\d{2}|manual|补传)$")
_CLIENT_RE = re.compile(r"^[A-Za-z0-9_-]{8,64}$")


def _int(raw: dict, key: str, *, minimum: int = 0) -> int:
    value = raw.get(key)
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ApiError("FIELD_INVALID", f"{key} 必须是数字", 400)
    number = int(value)
    if number < minimum:
        raise ApiError("FIELD_INVALID", f"{key} 不能小于 {minimum}", 400)
    return number


def _validate(raw: dict) -> dict:
    if not isinstance(raw, dict):
        raise ApiError("UPLOAD_INVALID", "上报项必须是对象", 400)

    client_id = str(raw.get("clientId") or "").strip()
    if not _CLIENT_RE.match(client_id):
        raise ApiError("CLIENT_ID_INVALID", "clientId 无效", 400)

    date = str(raw.get("date") or "").strip()
    if not _DATE_RE.match(date):
        raise ApiError("DATE_INVALID", "date 需为 yyyy-MM-dd", 400)

    slot = str(raw.get("slot") or "").strip()
    if not _SLOT_RE.match(slot):
        raise ApiError("SLOT_INVALID", "slot 需为 HH:mm / manual / 补传", 400)
    if slot not in ("manual", "补传"):
        hour, minute = (int(part) for part in slot.split(":"))
        if not (0 <= hour <= 23 and 0 <= minute <= 59):
            raise ApiError("SLOT_INVALID", "slot 时间不合法", 400)

    try:
        datetime.strptime(date, "%Y-%m-%d")
    except ValueError as exc:
        raise ApiError("DATE_INVALID", "date 不是有效日期", 400) from exc

    try:
        captured = parse_iso(str(raw.get("capturedAt") or ""))
    except ValueError as exc:
        raise ApiError("CAPTURED_AT_INVALID", "capturedAt 不是合法时间", 400) from exc

    if captured.date().isoformat() != date:
        raise ApiError("DATE_MISMATCH", "date 与 capturedAt 不一致", 400)

    now = tz_now(current_app.config["TZ"])
    if captured > now + timedelta(hours=1):
        raise ApiError("CAPTURED_AT_FUTURE", "采集时间晚于当前时间", 400)
    max_age = timedelta(hours=current_app.config["UPLOAD_MAX_SKEW_HOURS"])
    if now - captured > max_age:
        raise ApiError("CAPTURED_AT_TOO_OLD", "采集时间过旧，无法补传", 400)

    outgoing = _int(raw, "outgoing")
    incoming = _int(raw, "incoming")
    duration = _int(raw, "durationSec")
    connected = _int(raw, "connected")
    if connected > outgoing + incoming:
        raise ApiError("CONNECTED_INVALID", "connected 不能大于呼出+呼入", 400)

    return {
        "client_id": client_id,
        "date": date,
        "slot": slot,
        "captured_at": captured.isoformat(),
        "outgoing": outgoing,
        "incoming": incoming,
        "duration_sec": duration,
        "connected": connected,
        "dedup_minutes": _int(raw, "dedupMinutes"),
        "filter_short": 1 if raw.get("filterShortNumber") else 0,
    }


@bp.post("/uploads")
@require_auth
def create_uploads():
    body = request.get_json(silent=True) or {}
    items = body.get("uploads")
    if not isinstance(items, list) or not items:
        raise ApiError("UPLOADS_REQUIRED", "uploads 不能为空", 400)
    if len(items) > int(current_app.config["UPLOAD_MAX_BATCH"]):
        raise ApiError("UPLOADS_TOO_MANY", "单次最多 10 条", 400)

    employee = g.employee
    company = g.company
    accepted: list[dict] = []
    rejected: list[dict] = []
    now = now_iso(current_app.config["TZ"])

    for raw in items:
        try:
            data = _validate(raw)
        except ApiError as exc:
            rejected.append(
                {
                    "clientId": (raw or {}).get("clientId") if isinstance(raw, dict) else None,
                    "code": exc.code,
                    "message": exc.message,
                }
            )
            continue

        existing = query_one(
            "SELECT * FROM uploads WHERE client_id = ?", (data["client_id"],)
        )
        if existing:
            accepted.append(
                {"clientId": data["client_id"], "status": "duplicate"}
            )
            continue

        same_slot = query_one(
            "SELECT * FROM uploads WHERE employee_id = ? AND date = ? AND slot = ?",
            (employee["id"], data["date"], data["slot"]),
        )
        if same_slot:
            if parse_iso(data["captured_at"]) <= parse_iso(same_slot["captured_at"]):
                accepted.append(
                    {"clientId": data["client_id"], "status": "duplicate"}
                )
                continue
            execute(
                """
                UPDATE uploads SET
                    captured_at = ?, outgoing = ?, incoming = ?, duration_sec = ?,
                    connected = ?, dedup_minutes = ?, filter_short = ?, status = 'queued'
                WHERE client_id = ?
                """,
                (
                    data["captured_at"], data["outgoing"], data["incoming"],
                    data["duration_sec"], data["connected"], data["dedup_minutes"],
                    data["filter_short"], same_slot["client_id"],
                ),
            )
            upload = query_one(
                "SELECT * FROM uploads WHERE client_id = ?", (same_slot["client_id"],)
            )
            status = "updated"
        else:
            try:
                execute(
                    """
                    INSERT INTO uploads(
                        client_id, employee_id, date, slot, captured_at,
                        outgoing, incoming, duration_sec, connected,
                        dedup_minutes, filter_short, status, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'queued', ?)
                    """,
                    (
                        data["client_id"], employee["id"], data["date"], data["slot"],
                        data["captured_at"], data["outgoing"], data["incoming"],
                        data["duration_sec"], data["connected"], data["dedup_minutes"],
                        data["filter_short"], now,
                    ),
                )
            except sqlite3.IntegrityError:
                accepted.append(
                    {"clientId": data["client_id"], "status": "duplicate"}
                )
                continue
            upload = query_one(
                "SELECT * FROM uploads WHERE client_id = ?", (data["client_id"],)
            )
            status = "queued"

        enqueue_detail(current_app, employee, company, upload)
        refresh_summary(current_app, employee, company, data["date"])
        accepted.append({"clientId": data["client_id"], "status": status})

    return ok(
        {
            "accepted": accepted,
            "rejected": rejected,
            "serverTime": now_iso(current_app.config["TZ"]),
        },
        202,
    )


@bp.get("/uploads")
@require_auth
def list_uploads():
    date = request.args.get("date") or today_str(current_app.config["TZ"])
    if not _DATE_RE.match(date):
        raise ApiError("DATE_INVALID", "date 需为 yyyy-MM-dd", 400)

    rows = query_all(
        """
        SELECT u.*, q.status AS write_status, q.last_error
        FROM uploads u
        LEFT JOIN write_queue q ON q.dedupe_key = 'detail:' || u.client_id
        WHERE u.employee_id = ? AND u.date = ?
        ORDER BY u.slot
        """,
        (g.employee["id"], date),
    )
    items = []
    for row in rows:
        write_status = row.get("write_status")
        if write_status == "done":
            status = "written"
        elif write_status == "failed":
            status = "failed"
        elif write_status:
            status = "queued"
        else:
            status = "accepted"
        items.append(
            {
                "clientId": row["client_id"],
                "date": row["date"],
                "slot": row["slot"],
                "status": status,
                "outgoing": row["outgoing"],
                "incoming": row["incoming"],
                "durationSec": row["duration_sec"],
                "connected": row["connected"],
                "capturedAt": row["captured_at"],
                "error": row.get("last_error"),
            }
        )
    return ok({"date": date, "items": items})
