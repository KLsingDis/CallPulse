"""Health endpoint for monitoring / uptime checks."""

from __future__ import annotations

from flask import Blueprint, current_app

from ..db import get_db, query_one
from ..services.tencent_docs import TokenStore
from ..utils import ok

bp = Blueprint("health", __name__)


@bp.get("/health")
def health():
    db_status = "ok"
    queue = {"pending": 0, "failed": 0}
    last_write = None
    try:
        get_db().execute("SELECT 1").fetchone()
        rows = get_db().execute(
            "SELECT status, COUNT(*) AS n FROM write_queue GROUP BY status"
        ).fetchall()
        for row in rows:
            if row["status"] in queue:
                queue[row["status"]] = row["n"]
        last = query_one("SELECT MAX(updated_at) AS ts FROM doc_cursor")
        last_write = (last or {}).get("ts")
    except Exception:  # noqa: BLE001 - health must not raise
        db_status = "error"

    token_days = None
    try:
        token_days = TokenStore(current_app.config["TOKEN_FILE"]).days_left()
    except Exception:  # noqa: BLE001
        token_days = None

    configured = bool(
        current_app.config["TD_CLIENT_ID"] and current_app.config["TD_CLIENT_SECRET"]
    )
    return ok(
        {
            "db": db_status,
            "queue": queue,
            "lastWriteAt": last_write,
            "tokenDaysLeft": token_days,
            "tencentConfigured": configured,
            "scheduler": bool(
                current_app.extensions.get("scheduler")
                and current_app.extensions["scheduler"].running
            ),
        }
    )
