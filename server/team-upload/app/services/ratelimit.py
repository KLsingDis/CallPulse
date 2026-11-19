"""Tiny in-process rate limiter for Tencent Docs calls."""

from __future__ import annotations

import threading
import time
from collections import deque


class RateLimiter:
    def __init__(self, per_file_per_min: int = 40, global_per_min: int = 200):
        self.per_file = per_file_per_min
        self.global_limit = global_per_min
        self._events: deque[tuple[float, str]] = deque()
        self._lock = threading.Lock()

    def allow(self, file_id: str, now: float | None = None) -> bool:
        now = time.monotonic() if now is None else now
        cutoff = now - 60
        with self._lock:
            while self._events and self._events[0][0] < cutoff:
                self._events.popleft()
            if len(self._events) >= self.global_limit:
                return False
            per_file = sum(1 for _, fid in self._events if fid == file_id)
            if per_file >= self.per_file:
                return False
            self._events.append((now, file_id))
            return True
