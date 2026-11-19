"""SQLite helpers (WAL, one connection per request/app-context)."""

from __future__ import annotations

import sqlite3
from collections.abc import Iterable
from pathlib import Path
from typing import Any

from flask import current_app, g

SCHEMA_PATH = Path(__file__).resolve().parent.parent / "migrations" / "schema.sql"


def connect(path: str) -> sqlite3.Connection:
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(path, timeout=30)
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys = ON")
    conn.execute("PRAGMA journal_mode = WAL")
    conn.execute("PRAGMA busy_timeout = 30000")
    return conn


def get_db() -> sqlite3.Connection:
    if "db" not in g:
        g.db = connect(current_app.config["DB_PATH"])
    return g.db


def close_db(_exc: BaseException | None = None) -> None:
    conn = g.pop("db", None)
    if conn is not None:
        conn.close()


def query_all(sql: str, params: Iterable[Any] = ()) -> list[dict[str, Any]]:
    cur = get_db().execute(sql, tuple(params))
    return [dict(row) for row in cur.fetchall()]


def query_one(sql: str, params: Iterable[Any] = ()) -> dict[str, Any] | None:
    cur = get_db().execute(sql, tuple(params))
    row = cur.fetchone()
    return dict(row) if row else None


def execute(sql: str, params: Iterable[Any] = ()) -> sqlite3.Cursor:
    db = get_db()
    cur = db.execute(sql, tuple(params))
    db.commit()
    return cur


def executemany(sql: str, rows: Iterable[Iterable[Any]]) -> None:
    db = get_db()
    db.executemany(sql, rows)
    db.commit()


def init_db(app) -> None:
    """Apply the schema. Safe to run repeatedly (CREATE IF NOT EXISTS)."""
    Path(app.config["DB_PATH"]).parent.mkdir(parents=True, exist_ok=True)
    conn = connect(app.config["DB_PATH"])
    try:
        conn.executescript(SCHEMA_PATH.read_text(encoding="utf-8"))
        # 轻量迁移：给旧库补列（SQLite 不支持 ADD COLUMN IF NOT EXISTS）
        columns = {row[1] for row in conn.execute("PRAGMA table_info(companies)")}
        if "invite_code" not in columns:
            conn.execute("ALTER TABLE companies ADD COLUMN invite_code TEXT")
        conn.commit()
    finally:
        conn.close()


def init_app(app) -> None:
    app.teardown_appcontext(close_db)
