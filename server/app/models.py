from __future__ import annotations

import re
from datetime import date, datetime, timedelta, timezone
from zoneinfo import ZoneInfo

from pydantic import BaseModel, Field, field_validator


def local_today() -> date:
    try:
        return datetime.now(ZoneInfo("Asia/Shanghai")).date()
    except Exception:  # noqa: BLE001
        return datetime.now(timezone(timedelta(hours=8))).date()


def utc_now() -> datetime:
    return datetime.now(timezone.utc)


def iso_now() -> str:
    return utc_now().isoformat(timespec="seconds")


def mask_person(name: str) -> str:
    """Return a log-safe representation of a person name."""
    if not name:
        return "-"
    if len(name) == 1:
        return "*"
    return name[0] + "*" * (len(name) - 1)


def mask_device(value: str) -> str:
    if not value:
        return "-"
    if len(value) <= 6:
        return "*" * len(value)
    return value[:2] + "***" + value[-2:]


class ReportIn(BaseModel):
    person: str = Field(..., min_length=1, max_length=64)
    date: date
    outgoing: int = Field(..., ge=0, le=100000)
    incoming: int = Field(0, ge=0, le=100000)
    device_id: str = Field("", max_length=128)
    app_version: str = Field("", max_length=32)
    reported_at: datetime | None = None
    slot: str = Field("", max_length=16)
    window_start: str = Field("", max_length=8)
    window_end: str = Field("", max_length=8)

    @field_validator("slot")
    @classmethod
    def sane_slot(cls, value: str) -> str:
        value = value.strip()
        if value and value != "manual":
            if not re.fullmatch(r"\d{2}:\d{2}", value):
                raise ValueError("slot must be HH:mm or manual")
        return value

    @field_validator("window_start", "window_end")
    @classmethod
    def sane_window(cls, value: str) -> str:
        value = value.strip()
        if value and not re.fullmatch(r"\d{2}:\d{2}", value):
            raise ValueError("window must be HH:mm")
        return value

    @field_validator("person")
    @classmethod
    def clean_person(cls, value: str) -> str:
        value = re.sub(r"\s+", "", value.replace("\u3000", " "))
        if not value:
            raise ValueError("person must not be empty")
        return value

    @field_validator("date")
    @classmethod
    def sane_date(cls, value: date) -> date:
        today = local_today()
        if value > today:
            raise ValueError("date must not be in the future")
        if (today - value).days > 90:
            raise ValueError("date is too far in the past")
        return value


class RegisterDocIn(BaseModel):
    month: str = Field(..., pattern=r"^\d{4}-\d{2}$")
    spreadsheet_token: str = Field(..., min_length=8, max_length=128)
    sheet_id: str = Field("", max_length=64)
    title: str = Field("", max_length=128)
