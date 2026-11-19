"""Shared helpers: time, JSON response envelope, id generation."""

from __future__ import annotations

import json
import uuid
from datetime import UTC, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from flask import jsonify


def tz_now(tz_name: str) -> datetime:
    return datetime.now(ZoneInfo(tz_name))


def now_iso(tz_name: str) -> str:
    return tz_now(tz_name).isoformat(timespec="seconds")


def iso_after(seconds: int, tz_name: str) -> str:
    return (tz_now(tz_name) + timedelta(seconds=seconds)).isoformat(timespec="seconds")


def today_str(tz_name: str) -> str:
    return tz_now(tz_name).strftime("%Y-%m-%d")


def parse_iso(value: str) -> datetime:
    """Parse an ISO8601 string; naive values are assumed to be +08:00."""
    text = value.strip().replace("Z", "+00:00")
    dt = datetime.fromisoformat(text)
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=UTC)
    return dt


def month_of(date_str: str) -> str:
    return date_str[:7]


def ok(data: Any = None, status: int = 200):
    return jsonify({"ok": True, "data": data}), status


def new_id(prefix: str) -> str:
    return f"{prefix}_{uuid.uuid4().hex[:12]}"


def dumps(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))
