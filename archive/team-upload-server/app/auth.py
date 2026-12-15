"""Device-bound signed tokens (itsdangerous) and request guards."""

from __future__ import annotations

from functools import wraps

from flask import current_app, g, request
from itsdangerous import BadSignature, SignatureExpired, URLSafeTimedSerializer

from .db import query_one
from .errors import ApiError

SALT = "callpulse-auth"


def _serializer() -> URLSafeTimedSerializer:
    return URLSafeTimedSerializer(current_app.config["AUTH_SECRET"], salt=SALT)


def issue_token(employee_id: str, device_id: str) -> str:
    return _serializer().dumps({"eid": employee_id, "did": device_id})


def read_token(token: str) -> dict | None:
    try:
        return _serializer().loads(
            token, max_age=current_app.config["AUTH_TTL_DAYS"] * 86400
        )
    except (BadSignature, SignatureExpired):
        return None


def require_auth(fn):
    @wraps(fn)
    def wrapper(*args, **kwargs):
        header = request.headers.get("Authorization", "")
        if not header.startswith("Bearer "):
            raise ApiError("TOKEN_MISSING", "缺少 Authorization: Bearer <token>", 401)
        payload = read_token(header[7:].strip())
        if not payload:
            raise ApiError("TOKEN_INVALID", "登录已失效，请重新绑定", 401)

        employee = query_one("SELECT * FROM employees WHERE id = ?", (payload.get("eid"),))
        if not employee or employee["status"] != "active":
            raise ApiError("EMPLOYEE_DISABLED", "员工已停用或不存在", 401)
        if employee["device_id"] != payload.get("did"):
            raise ApiError("DEVICE_MISMATCH", "设备与账号不匹配，请重新绑定", 401)

        company = query_one(
            "SELECT * FROM companies WHERE id = ?", (employee["company_id"],)
        )
        if not company:
            raise ApiError("COMPANY_NOT_FOUND", "公司配置不存在", 409)

        g.employee = employee
        g.company = company
        return fn(*args, **kwargs)

    return wrapper
