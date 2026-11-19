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


class ReportIn(BaseModel):
    person: str = Field(..., min_length=1, max_length=64)
    date: date
    outgoing: int = Field(..., ge=0, le=100000)
    incoming: int = Field(0, ge=0, le=100000)
    device_id: str = Field("", max_length=128)
    app_version: str = Field("", max_length=32)
    reported_at: datetime | None = None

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
