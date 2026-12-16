from __future__ import annotations

import json
import logging
import threading
import time
from collections.abc import Callable
from typing import Any

logger = logging.getLogger("callpulse.security")


def mask_ip(value: str) -> str:
    """Keep logs privacy-friendly while still allowing abuse correlation."""
    if not value:
        return "-"
    if ":" in value:
        return value.split(":")[0] + ":*"
    parts = value.split(".")
    if len(parts) == 4:
        return ".".join(parts[:3] + ["*"])
    return "*" * min(len(value), 8)


class SecurityMetrics:
    """In-process security event counters exposed on the protected admin API."""

    def __init__(self) -> None:
        self._counts: dict[str, int] = {}
        self._lock = threading.Lock()

    def record(self, kind: str, ip: str = "") -> None:
        with self._lock:
            self._counts[kind] = self._counts.get(kind, 0) + 1
        if kind in {
            "rate_limited",
            "payload_too_large",
            "auth_failed",
            "authz_denied",
            "stale_report",
            "bot_rejected",
        }:
            logger.warning("security event=%s ip=%s", kind, mask_ip(ip))

    def snapshot(self) -> dict[str, int]:
        with self._lock:
            return dict(sorted(self._counts.items()))


class RateLimiter:
    """Small in-process token bucket keyed by client identity.

    A single-process uvicorn deployment (the default in docker-compose) is
    covered by this limiter; at the reverse proxy / cloud firewall layer more
    coarse-grained limits should still be enabled.
    """

    def __init__(
        self,
        per_minute: int = 60,
        burst: int = 20,
        clock: Callable[[], float] | None = None,
    ) -> None:
        self.per_minute = max(1, per_minute)
        self.capacity = max(1, burst)
        self._refill_per_second = self.per_minute / 60.0
        self._clock = clock or time.monotonic
        self._buckets: dict[str, tuple[float, float]] = {}
        self._lock = threading.Lock()

    def allow(self, key: str) -> bool:
        now = self._clock()
        with self._lock:
            tokens, last = self._buckets.get(key, (float(self.capacity), now))
            tokens = min(
                float(self.capacity), tokens + (now - last) * self._refill_per_second
            )
            if tokens < 1.0:
                self._buckets[key] = (tokens, now)
                return False
            self._buckets[key] = (tokens - 1.0, now)
            return True

    def retry_after_seconds(self, key: str) -> int:
        with self._lock:
            tokens, _ = self._buckets.get(key, (0.0, self._clock()))
        missing = max(0.0, 1.0 - tokens)
        if self._refill_per_second <= 0:
            return 60
        return max(1, int(missing / self._refill_per_second) + 1)


def _json_response(
    status: int,
    payload: dict[str, Any],
    headers: list[tuple[bytes, bytes]] | None = None,
) -> tuple[int, list[tuple[bytes, bytes]], bytes]:
    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    response_headers = [
        (b"content-type", b"application/json; charset=utf-8"),
        (b"content-length", str(len(body)).encode("ascii")),
    ]
    if headers:
        response_headers.extend(headers)
    return status, response_headers, body


class RequestGuardMiddleware:
    """ASGI middleware enforcing request body size and rate limits."""

    def __init__(
        self,
        app,
        *,
        max_body_bytes: int = 16384,
        limiter: RateLimiter | None = None,
        metrics: SecurityMetrics | None = None,
        exempt_paths: set[str] | None = None,
    ) -> None:
        self.app = app
        self.max_body_bytes = max(0, max_body_bytes)
        self.limiter = limiter
        self.metrics = metrics
        self.exempt_paths = exempt_paths or {"/healthz"}

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        path = scope.get("path") or ""
        method = scope.get("method") or "GET"
        if method == "GET" and path in self.exempt_paths:
            await self.app(scope, receive, send)
            return

        client = scope.get("client")
        client_ip = client[0] if client else "unknown"
        for raw_name, raw_value in scope.get("headers") or []:
            if raw_name.lower() != b"x-forwarded-for":
                continue
            forwarded = raw_value.decode("latin-1").split(",")[0].strip()
            if forwarded and (
                client_ip in {"127.0.0.1", "::1"}
                or client_ip.startswith("172.")
                or client_ip.startswith("10.")
                or client_ip.startswith("192.168.")
            ):
                client_ip = forwarded
            break

        if self.limiter is not None:
            bucket = "write" if method in {"POST", "PUT", "PATCH", "DELETE"} else "read"
            key = f"{bucket}:{client_ip}"
            if not self.limiter.allow(key):
                if self.metrics is not None:
                    self.metrics.record("rate_limited", client_ip)
                retry_after = str(self.limiter.retry_after_seconds(key))
                status, headers, body = _json_response(
                    429,
                    {"ok": False, "error": "rate limit exceeded"},
                    [(b"retry-after", retry_after.encode("ascii"))],
                )
                await send(
                    {
                        "type": "http.response.start",
                        "status": status,
                        "headers": headers,
                    }
                )
                await send({"type": "http.response.body", "body": body})
                return

        if not self.max_body_bytes:
            await self.app(scope, receive, send)
            return

        # Buffer the request body up to the configured limit. The API only
        # accepts small JSON documents, so this also protects against chunked
        # transfer-encoding bypasses.
        chunks: list[bytes] = []
        received = 0
        while True:
            message = await receive()
            message_type = message.get("type")
            if message_type == "http.disconnect":
                await self.app(scope, receive, send)
                return
            if message_type != "http.request":
                continue
            chunk = message.get("body") or b""
            received += len(chunk)
            if received > self.max_body_bytes:
                if self.metrics is not None:
                    self.metrics.record("payload_too_large", client_ip)
                status, headers, body = _json_response(
                    413, {"ok": False, "error": "request body too large"}
                )
                await send(
                    {
                        "type": "http.response.start",
                        "status": status,
                        "headers": headers,
                    }
                )
                await send({"type": "http.response.body", "body": body})
                return
            chunks.append(chunk)
            if not message.get("more_body", False):
                break

        buffered = b"".join(chunks)
        body_sent = False

        async def replay_receive():
            nonlocal body_sent
            if not body_sent:
                body_sent = True
                return {"type": "http.request", "body": buffered, "more_body": False}
            return {"type": "http.disconnect"}

        await self.app(scope, replay_receive, send)
