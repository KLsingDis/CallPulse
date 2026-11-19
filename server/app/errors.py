"""API error type and JSON error handler."""

from __future__ import annotations

from flask import jsonify


class ApiError(Exception):
    def __init__(self, code: str, message: str, status: int = 400):
        super().__init__(message)
        self.code = code
        self.message = message
        self.status = status

    def to_response(self):
        return (
            jsonify({"ok": False, "error": {"code": self.code, "message": self.message}}),
            self.status,
        )
