from __future__ import annotations

import sqlite3
from contextlib import contextmanager
from datetime import date, datetime, timezone
from pathlib import Path
from typing import Any, Iterator

from .models import ReportIn, iso_now


SCHEMA = """
CREATE TABLE IF NOT EXISTS reports (
    person TEXT NOT NULL,
    date TEXT NOT NULL,
    outgoing INTEGER NOT NULL,
    incoming INTEGER NOT NULL DEFAULT 0,
    device_id TEXT NOT NULL DEFAULT '',
    app_version TEXT NOT NULL DEFAULT '',
    reported_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    synced_at TEXT,
    sync_attempts INTEGER NOT NULL DEFAULT 0,
    last_sync_attempt TEXT,
    sync_error TEXT,
    PRIMARY KEY (person, date)
);

CREATE INDEX IF NOT EXISTS idx_reports_pending
    ON reports (date, synced_at);

CREATE TABLE IF NOT EXISTS doc_registry (
    month TEXT PRIMARY KEY,
    spreadsheet_token TEXT NOT NULL,
    sheet_id TEXT NOT NULL DEFAULT '',
    title TEXT NOT NULL DEFAULT '',
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS meta (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS processed_messages (
    message_id TEXT PRIMARY KEY,
    received_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS audit_log (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    actor TEXT NOT NULL,
    action TEXT NOT NULL,
    detail TEXT NOT NULL,
    created_at TEXT NOT NULL
);
"""


def _normalize_time(value: datetime) -> datetime:
    if value.tzinfo is None:
        return value.replace(tzinfo=timezone.utc)
    return value.astimezone(timezone.utc)


class Database:
    def __init__(self, path: str):
        self.path = path
        if path != ":memory:":
            Path(path).parent.mkdir(parents=True, exist_ok=True)

    def connect(self) -> sqlite3.Connection:
        connection = sqlite3.connect(self.path, timeout=30)
        connection.row_factory = sqlite3.Row
        connection.execute("PRAGMA journal_mode=WAL")
        connection.execute("PRAGMA busy_timeout=30000")
        return connection

    @contextmanager
    def _session(self) -> Iterator[sqlite3.Connection]:
        connection = self.connect()
        try:
            yield connection
            connection.commit()
        except Exception:
            connection.rollback()
            raise
        finally:
            connection.close()

    def init(self) -> None:
        with self._session() as connection:
            connection.executescript(SCHEMA)

    # ── reports ──────────────────────────────────────────────────────────

    def upsert_report(self, report: ReportIn) -> bool:
        """Insert/update a report. Returns False when a stale replay is ignored."""
        now = iso_now()
        incoming_time = _normalize_time(
            report.reported_at or datetime.now(timezone.utc)
        )
        reported_at = incoming_time.isoformat(timespec="seconds")
        with self._session() as connection:
            existing = connection.execute(
                "SELECT reported_at FROM reports WHERE person = ? AND date = ?",
                (report.person, report.date.isoformat()),
            ).fetchone()
            if existing:
                try:
                    existing_time = _normalize_time(
                        datetime.fromisoformat(str(existing["reported_at"]))
                    )
                except ValueError:
                    existing_time = None
                if existing_time and incoming_time < existing_time:
                    return False
            connection.execute(
                """
                INSERT INTO reports (
                    person, date, outgoing, incoming, device_id, app_version,
                    reported_at, updated_at, synced_at, sync_attempts,
                    last_sync_attempt, sync_error
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, 0, NULL, NULL)
                ON CONFLICT(person, date) DO UPDATE SET
                    outgoing = excluded.outgoing,
                    incoming = excluded.incoming,
                    device_id = excluded.device_id,
                    app_version = excluded.app_version,
                    reported_at = excluded.reported_at,
                    updated_at = excluded.updated_at,
                    synced_at = CASE
                        WHEN reports.outgoing = excluded.outgoing
                         AND reports.incoming = excluded.incoming
                         AND reports.synced_at IS NOT NULL
                        THEN reports.synced_at
                        ELSE NULL
                    END,
                    sync_attempts = 0,
                    last_sync_attempt = NULL,
                    sync_error = NULL
                """,
                (
                    report.person,
                    report.date.isoformat(),
                    report.outgoing,
                    report.incoming,
                    report.device_id,
                    report.app_version,
                    reported_at,
                    now,
                ),
            )
        return True

    def reports_for_date(self, day: date) -> list[dict[str, Any]]:
        with self._session() as connection:
            rows = connection.execute(
                "SELECT * FROM reports WHERE date = ? ORDER BY person",
                (day.isoformat(),),
            ).fetchall()
        return [dict(row) for row in rows]

    def pending_for_date(self, day: date) -> list[dict[str, Any]]:
        with self._session() as connection:
            rows = connection.execute(
                """
                SELECT * FROM reports
                WHERE date = ? AND synced_at IS NULL
                ORDER BY person
                """,
                (day.isoformat(),),
            ).fetchall()
        return [dict(row) for row in rows]

    def pending_dates(self, lookback_days: int = 45) -> list[date]:
        with self._session() as connection:
            rows = connection.execute(
                """
                SELECT DISTINCT date FROM reports
                WHERE synced_at IS NULL AND date >= date('now', ?)
                ORDER BY date
                """,
                (f"-{int(lookback_days)} days",),
            ).fetchall()
        return [date.fromisoformat(row["date"]) for row in rows]

    def mark_synced(self, person: str, day: date) -> None:
        with self._session() as connection:
            connection.execute(
                """
                UPDATE reports
                SET synced_at = ?, sync_attempts = 0,
                    last_sync_attempt = ?, sync_error = NULL
                WHERE person = ? AND date = ?
                """,
                (iso_now(), iso_now(), person, day.isoformat()),
            )

    def mark_error(self, person: str, day: date, message: str) -> None:
        with self._session() as connection:
            connection.execute(
                """
                UPDATE reports
                SET sync_attempts = sync_attempts + 1,
                    last_sync_attempt = ?,
                    sync_error = ?
                WHERE person = ? AND date = ?
                """,
                (iso_now(), message[:1000], person, day.isoformat()),
            )

    def reset_synced(self, day: date) -> int:
        with self._session() as connection:
            cursor = connection.execute(
                """
                UPDATE reports
                SET synced_at = NULL, sync_attempts = 0,
                    last_sync_attempt = NULL, sync_error = NULL
                WHERE date = ?
                """,
                (day.isoformat(),),
            )
            return cursor.rowcount

    # ── document registry ────────────────────────────────────────────────

    def register_doc(
        self, month: str, spreadsheet_token: str, sheet_id: str = "", title: str = ""
    ) -> None:
        with self._session() as connection:
            connection.execute(
                """
                INSERT INTO doc_registry (month, spreadsheet_token, sheet_id, title, updated_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(month) DO UPDATE SET
                    spreadsheet_token = excluded.spreadsheet_token,
                    sheet_id = excluded.sheet_id,
                    title = excluded.title,
                    updated_at = excluded.updated_at
                """,
                (month, spreadsheet_token, sheet_id, title, iso_now()),
            )

    def registered_doc(self, month: str) -> dict[str, Any] | None:
        with self._session() as connection:
            row = connection.execute(
                "SELECT * FROM doc_registry WHERE month = ?", (month,)
            ).fetchone()
        return dict(row) if row else None

    # ── meta ─────────────────────────────────────────────────────────────

    def meta_get(self, key: str) -> str | None:
        with self._session() as connection:
            row = connection.execute(
                "SELECT value FROM meta WHERE key = ?", (key,)
            ).fetchone()
        return row["value"] if row else None

    def meta_set(self, key: str, value: str) -> None:
        with self._session() as connection:
            connection.execute(
                """
                INSERT INTO meta (key, value) VALUES (?, ?)
                ON CONFLICT(key) DO UPDATE SET value = excluded.value
                """,
                (key, value),
            )

    def mark_message_processed(self, message_id: str) -> bool:
        """Return True for a new message, False for a duplicate delivery."""
        if not message_id:
            return True
        with self._session() as connection:
            cursor = connection.execute(
                "INSERT OR IGNORE INTO processed_messages (message_id, received_at) VALUES (?, ?)",
                (message_id, iso_now()),
            )
            return cursor.rowcount > 0

    # ── audit log ────────────────────────────────────────────────────────

    def record_audit(self, actor: str, action: str, detail: str) -> None:
        with self._session() as connection:
            connection.execute(
                "INSERT INTO audit_log(actor, action, detail, created_at) VALUES (?, ?, ?, ?)",
                (actor[:64], action[:64], detail[:500], iso_now()),
            )

    def recent_audit(self, limit: int = 100) -> list[dict[str, Any]]:
        with self._session() as connection:
            rows = connection.execute(
                "SELECT * FROM audit_log ORDER BY id DESC LIMIT ?",
                (max(1, min(int(limit), 500)),),
            ).fetchall()
        return [dict(row) for row in rows]
