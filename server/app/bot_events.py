from __future__ import annotations

import hashlib
import hmac
import json
import logging
from dataclasses import dataclass
from typing import Any, Mapping

from pydantic import ValidationError

from .config import Settings
from .models import ReportIn

logger = logging.getLogger("callpulse")


class BotEventIgnored(Exception):
    """A valid Feishu event that this service does not need to process."""


class BotEventInvalid(Exception):
    """A malformed or unauthenticated event."""


@dataclass(frozen=True)
class BotReport:
    report: ReportIn
    message_id: str


def _verify_token(supplied: str, settings: Settings) -> None:
    expected = settings.feishu_verification_token
    if not expected:
        raise BotEventInvalid("verification token is not configured")
    if not supplied or not hmac.compare_digest(str(supplied), expected):
        raise BotEventInvalid("verification token mismatch")


def verify_event_signature(
    headers: Mapping[str, str],
    body_bytes: bytes,
    settings: Settings,
) -> None:
    """Verify Feishu request signature when Encrypt Key is configured."""
    encrypt_key = settings.feishu_encrypt_key
    if not encrypt_key:
        return
    normalized = {key.lower(): value for key, value in headers.items()}
    timestamp = normalized.get("x-lark-request-timestamp", "")
    nonce = normalized.get("x-lark-request-nonce", "")
    signature = normalized.get("x-lark-signature", "")
    if not timestamp or not nonce or not signature:
        raise BotEventInvalid("missing event signature headers")
    content = (
        timestamp.encode("utf-8")
        + nonce.encode("utf-8")
        + encrypt_key.encode("utf-8")
        + body_bytes
    )
    expected = hashlib.sha256(content).hexdigest()
    if not hmac.compare_digest(signature, expected):
        raise BotEventInvalid("event signature mismatch")


def url_verification_challenge(body: dict[str, Any], settings: Settings) -> str | None:
    challenge = body.get("challenge")
    if challenge is None:
        return None
    token = body.get("token") or (body.get("header") or {}).get("token") or ""
    _verify_token(str(token), settings)
    if not settings.feishu_bot_chat_id:
        raise BotEventInvalid("bot chat id is not configured")
    return str(challenge)


def parse_bot_event(body: dict[str, Any], settings: Settings) -> BotReport:
    if body.get("encrypt"):
        raise BotEventInvalid(
            "收到了加密事件；请改用服务器 API 上报，或在飞书事件订阅里清空 Encrypt Key"
        )

    header = body.get("header") or {}
    token = header.get("token") or body.get("token") or ""
    _verify_token(str(token), settings)
    if not settings.feishu_bot_chat_id:
        raise BotEventInvalid("bot chat id is not configured")
    if not settings.feishu_bot_prefix.strip():
        raise BotEventInvalid("bot message prefix is not configured")

    event_type = header.get("event_type") or body.get("type") or ""
    if event_type != "im.message.receive_v1":
        raise BotEventIgnored(f"event type {event_type or 'unknown'}")

    event = body.get("event") or {}
    sender = event.get("sender") or {}
    sender_type = str(sender.get("sender_type") or "")
    if sender_type != "bot" and not settings.feishu_bot_allow_user:
        raise BotEventIgnored(f"sender type {sender_type or 'unknown'}")

    message = event.get("message") or {}
    chat_id = str(message.get("chat_id") or "")
    if not hmac.compare_digest(chat_id, settings.feishu_bot_chat_id):
        raise BotEventIgnored(f"chat {chat_id} is not the configured group")

    if str(message.get("message_type") or "") != "text":
        raise BotEventIgnored("not a text message")

    try:
        content = json.loads(str(message.get("content") or "{}"))
    except json.JSONDecodeError as exc:
        raise BotEventIgnored("message content is not JSON") from exc
    text = str(content.get("text") or "").strip()

    prefix = settings.feishu_bot_prefix.strip()
    if not text.startswith(prefix):
        raise BotEventIgnored("message prefix mismatch")
    payload_text = text[len(prefix) :].strip()
    if not payload_text:
        raise BotEventIgnored("empty payload")

    try:
        payload = json.loads(payload_text)
    except json.JSONDecodeError as exc:
        raise BotEventInvalid("payload is not JSON") from exc
    if not isinstance(payload, dict):
        raise BotEventInvalid("payload must be an object")

    try:
        report = ReportIn(**payload)
    except ValidationError as exc:
        raise BotEventInvalid(f"payload validation failed: {exc}") from exc

    return BotReport(
        report=report,
        message_id=str(message.get("message_id") or ""),
    )
