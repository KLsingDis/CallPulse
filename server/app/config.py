"""Configuration loaded from environment variables."""

from __future__ import annotations

import os
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent.parent

try:  # optional: local .env support
    from dotenv import load_dotenv

    load_dotenv(BASE_DIR / ".env", override=False)
except ImportError:  # pragma: no cover
    pass


def _env(name: str, default: str | None = None) -> str | None:
    value = os.environ.get(name)
    if value is None or value == "":
        return default
    return value


def _bool(name: str, default: bool = False) -> bool:
    raw = (_env(name) or "").strip().lower()
    if not raw:
        return default
    return raw in ("1", "true", "yes", "on")


class Config:
    SECRET_KEY = _env("SECRET_KEY", "dev-secret-change-me")
    AUTH_SECRET = _env("JWT_SECRET", SECRET_KEY or "dev-auth-secret")
    AUTH_TTL_DAYS = int(_env("JWT_TTL_DAYS", "30") or 30)

    DB_PATH = str(Path(_env("DB_PATH", str(BASE_DIR / "data" / "callpulse.db"))))
    DATA_DIR = str(Path(DB_PATH).parent)
    LOG_DIR = _env("LOG_DIR", str(BASE_DIR / "logs"))
    TOKEN_FILE = _env("TD_TOKEN_FILE", str(Path(DB_PATH).parent / "td_token.json"))

    TD_CLIENT_ID = _env("TD_CLIENT_ID", "")
    TD_CLIENT_SECRET = _env("TD_CLIENT_SECRET", "")
    TD_OPEN_ID = _env("TD_OPEN_ID", "")
    TD_API_BASE = _env("TD_API_BASE", "https://docs.qq.com")
    TD_REDIRECT_URI = _env("TD_REDIRECT_URI", "")
    TD_RATE_PER_FILE_PER_MIN = int(_env("TD_RATE_PER_FILE_PER_MIN", "40"))
    TD_RATE_GLOBAL_PER_MIN = int(_env("TD_RATE_GLOBAL_PER_MIN", "200"))

    WRITE_BATCH_ROWS = int(_env("WRITE_BATCH_ROWS", "500"))
    WRITE_FLUSH_SECONDS = int(_env("WRITE_FLUSH_SECONDS", "30"))
    WRITE_MAX_ATTEMPTS = int(_env("WRITE_MAX_ATTEMPTS", "5"))

    UPLOAD_MAX_SKEW_HOURS = int(_env("UPLOAD_MAX_SKEW_HOURS", "72"))
    UPLOAD_MAX_BATCH = int(_env("UPLOAD_MAX_BATCH", "10"))
    DEFAULT_DEDUP_MINUTES = int(_env("DEFAULT_DEDUP_MINUTES", "5"))
    DEFAULT_FILTER_SHORT = _bool("DEFAULT_FILTER_SHORT", True)

    ENABLE_SCHEDULER = _bool("ENABLE_SCHEDULER", True)
    TZ = _env("TZ", "Asia/Shanghai")

    TESTING = False
